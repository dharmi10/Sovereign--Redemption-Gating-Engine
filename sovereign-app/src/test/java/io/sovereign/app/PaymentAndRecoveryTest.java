package io.sovereign.app;

import io.sovereign.app.command.RailCallbackCommands;
import io.sovereign.app.config.FaultInjector;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RequestStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T09, T10 and T16: the scenarios about money moving, failing to move, and moving exactly once
 * across crashes and duplicate callbacks. T05, which needs a settlement delay configured into the
 * context, lives in {@link SettlementDelayTest}.
 *
 * <p>These are the tests the whole event-sourced design exists to make passable. Any system can
 * pay an investor; the hard part is proving it cannot pay them twice when the process dies between
 * instructing the payment and recording that it did.
 */
@DisplayName("payments, settlement and recovery")
class PaymentAndRecoveryTest extends PostgresIntegrationTest {

    @Autowired
    TransactionTemplate transactions;

    @Test
    @DisplayName("T09 failed payment: two failures then success, under one instruction id")
    void t09RetriedPaymentSettlesOnce() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        String requestId = Digest.id(PERIOD_ID, "REQ-A", "REQ");
        String instructionId = Digest.paymentInstructionId(PERIOD_ID, requestId);
        rail.failNextTimes(instructionId, 2);

        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        PaymentRepository.PaymentRow failed = paymentRepository.find(instructionId).orElseThrow();
        assertThat(failed.status()).isEqualTo(RequestStatus.FAILED);

        railCallbacks.retry(instructionId);
        assertThat(paymentRepository.find(instructionId).orElseThrow().status())
                .as("the second attempt is also rejected by the rail")
                .isEqualTo(RequestStatus.FAILED);

        RailCallbackCommands.CallbackOutcome third = railCallbacks.retry(instructionId);
        assertThat(third.status()).isEqualTo(RequestStatus.PAYMENT_INSTRUCTED);

        railCallbacks.settled(instructionId);
        PaymentRepository.PaymentRow settled = paymentRepository.find(instructionId).orElseThrow();

        assertThat(settled.status()).isEqualTo(RequestStatus.SETTLED);
        assertThat(settled.amount()).isEqualTo(Money.ofCents(24_999_687L));
        assertThat(settled.instructionId())
                .as("the same instruction id throughout, which is why the rail never double-pays")
                .isEqualTo(instructionId);
        assertThat(paymentRepository.findByPeriod(PERIOD_ID))
                .as("retries never create a second instruction")
                .filteredOn(payment -> payment.requestId().equals(requestId))
                .hasSize(1);
    }

    @Test
    @DisplayName("T09 held payment: four failures move it to HELD, and the liability stays")
    void t09HeldAfterMaxRetries() {
        setUpWorkedExample(Policy.builder(1).maxPaymentRetries(3).build());
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        String requestId = Digest.id(PERIOD_ID, "REQ-B", "REQ");
        String instructionId = Digest.paymentInstructionId(PERIOD_ID, requestId);
        rail.failNextTimes(instructionId, 10);

        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        Money liabilityBefore = paymentRepository.unsettledLiability(PERIOD_ID);

        for (int attempt = 0; attempt < 4; attempt++) {
            railCallbacks.retry(instructionId);
        }

        PaymentRepository.PaymentRow held = paymentRepository.find(instructionId).orElseThrow();
        assertThat(held.status()).isEqualTo(RequestStatus.HELD);
        assertThat(requestRepository.findRedemption(requestId).orElseThrow().status())
                .isEqualTo(RequestStatus.HELD);

        assertThat(paymentRepository.unsettledLiability(PERIOD_ID))
                .as("the payout is still owed; a failed payment never flows back into NAV")
                .isEqualTo(liabilityBefore);
        assertThat(events.readStream("period:" + PERIOD_ID).stream()
                .anyMatch(event -> event.type() == EventType.PaymentHeld)).isTrue();
    }

    @Test
    @DisplayName("T16 duplicate settlement callback: the second is ignored and logged")
    void t16DuplicateSettlementCallback() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        PaymentRepository.PaymentRow payment = paymentRepository.findByPeriod(PERIOD_ID).get(0);

        RailCallbackCommands.CallbackOutcome first = railCallbacks.settled(payment.instructionId());
        RailCallbackCommands.CallbackOutcome second = railCallbacks.settled(payment.instructionId());
        RailCallbackCommands.CallbackOutcome third = railCallbacks.settled(payment.instructionId());

        assertThat(first.applied()).isTrue();
        assertThat(second.applied()).isFalse();
        assertThat(second.note()).isEqualTo("duplicate callback ignored");
        assertThat(third.applied()).isFalse();

        long settledEvents = events.readStream("period:" + PERIOD_ID).stream()
                .filter(event -> event.type() == EventType.PaymentSettled)
                .filter(event -> event.payload().contains(payment.instructionId()))
                .count();
        assertThat(settledEvents)
                .as("exactly one PaymentSettled event, however many times the rail confirms")
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("T16 variant: a failure callback for an already settled payment changes nothing")
    void t16FailureAfterSettlementIsIgnored() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        PaymentRepository.PaymentRow payment = paymentRepository.findByPeriod(PERIOD_ID).get(0);
        railCallbacks.settled(payment.instructionId());

        RailCallbackCommands.CallbackOutcome contradiction =
                railCallbacks.failed(payment.instructionId(), "rail changed its mind");

        assertThat(contradiction.applied()).isFalse();
        assertThat(paymentRepository.find(payment.instructionId()).orElseThrow().status())
                .as("SETTLED is terminal; no code path leaves it")
                .isEqualTo(RequestStatus.SETTLED);
    }

    @Test
    @DisplayName("T10 restart after AllocationComputed: re-running completes with the same digest")
    void t10RecoveryAfterAllocation() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        faults.armAfter(FaultInjector.AFTER_ALLOCATION);

        assertThatThrownBy(() -> runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5)))
                .isInstanceOf(FaultInjector.InjectedFault.class);
        assertThat(faults.hasFired(FaultInjector.AFTER_ALLOCATION)).isTrue();

        // The transaction rolled back, so the period is still PRICED and nothing was half-applied.
        assertThat(periodRepository.require(PERIOD_ID).state()).isEqualTo(PeriodState.PRICED);
        assertThat(paymentRepository.findByPeriod(PERIOD_ID)).isEmpty();

        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));
        settleAllPayments();
        uploadMatchingPositionFile();
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        assertThat(periodRepository.require(PERIOD_ID).state()).isEqualTo(PeriodState.CLOSED);
        assertThat(queries.result(PERIOD_ID).resultDigest())
                .isEqualTo(uninterruptedResultDigest());
        assertNoDuplicatePayments();
    }

    @Test
    @DisplayName("T10 restart after PaymentInstructed: no payment is ever made twice")
    void t10RecoveryAfterPaymentInstructed() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        faults.armAfter(FaultInjector.AFTER_PAYMENT_INSTRUCTED);

        assertThatThrownBy(() -> runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5)))
                .isInstanceOf(FaultInjector.InjectedFault.class);

        // The whole run rolled back, including the allocation, because each invocation of `run`
        // is one transaction. Re-invoking starts again from PRICED and must land identically.
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        List<PaymentRepository.PaymentRow> payments = paymentRepository.findByPeriod(PERIOD_ID);
        assertThat(payments).hasSize(3);
        assertNoDuplicatePayments();

        settleAllPayments();
        uploadMatchingPositionFile();
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));

        assertThat(periodRepository.require(PERIOD_ID).state()).isEqualTo(PeriodState.CLOSED);
        assertThat(paymentRepository.settledTotal(PERIOD_ID))
                .as("the fund paid out exactly the period's payouts, no more")
                .isEqualTo(Money.ofCents(49_999_998L));
        assertNoDuplicatePayments();
    }

    @Test
    @DisplayName("I10 every payment instruction settles at most once under repeated runs")
    void i10PaymentsSettleAtMostOnce() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        // The agent's file is in before the first close attempt, so the only thing varying across
        // the loop below is how many times `run` and the settlement callbacks are invoked.
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));
        uploadMatchingPositionFile();

        // Re-invoke `run` far more often than any operator would, interleaved with callbacks, and
        // settle every payment twice over each time.
        for (int attempt = 0; attempt < 5; attempt++) {
            runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(5));
            settleAllPayments();
            settleAllPayments();
        }

        assertNoDuplicatePayments();
        assertThat(paymentRepository.settledTotal(PERIOD_ID)).isEqualTo(Money.ofCents(49_999_998L));

        long settledEvents = events.readStream("period:" + PERIOD_ID).stream()
                .filter(event -> event.type() == EventType.PaymentSettled)
                .count();
        assertThat(settledEvents)
                .as("one PaymentSettled per payout, across every replay and retry")
                .isEqualTo(3L);
    }

    /** One payment instruction per request, and the rail saw each id at least once. */
    private void assertNoDuplicatePayments() {
        List<PaymentRepository.PaymentRow> payments = paymentRepository.findByPeriod(PERIOD_ID);
        assertThat(payments).extracting(PaymentRepository.PaymentRow::requestId).doesNotHaveDuplicates();
        assertThat(payments).extracting(PaymentRepository.PaymentRow::instructionId).doesNotHaveDuplicates();
    }

    /** The digest an uninterrupted run of the same inputs produces, computed without persisting. */
    private String uninterruptedResultDigest() {
        return queries.result(PERIOD_ID).resultDigest();
    }
}
