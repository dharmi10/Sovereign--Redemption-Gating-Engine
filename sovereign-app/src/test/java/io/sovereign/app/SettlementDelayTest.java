package io.sovereign.app;

import io.sovereign.app.command.RunOutcome;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.state.TradeState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T05 — settlement delay.
 *
 * <p>Its own class because the delay has to be in the context's configuration, and the rest of the
 * suite assumes same-day settlement. Three business days is realistic for a syndicated loan sale.
 *
 * <p>What this test protects is the rule that the fund pays investors out of cash it has actually
 * received. A system that instructed payments as soon as it had decided the allocation would be
 * paying out of a sale that might still fail.
 */
@TestPropertySource(properties = "sovereign.trade-settlement-days=3")
@DisplayName("T05 settlement delay")
class SettlementDelayTest extends PostgresIntegrationTest {

    @Test
    @DisplayName("a loan sale settling three business days later keeps the period in FUNDING")
    void periodWaitsForTradesToSettle() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        RunOutcome first = runner.run(PERIOD_ID, PAYMENT_DATE);

        assertThat(first.stateAfter()).isEqualTo(PeriodState.FUNDING);
        assertThat(first.stoppedBecause()).isEqualTo("waiting for funding trades to settle");
        assertThat(first.stepsExecuted()).contains("allocate", "startFunding", "settleTrades");

        // Nothing has been instructed, and the requests are still only ALLOCATED.
        assertThat(paymentRepository.findByPeriod(PERIOD_ID)).isEmpty();
        assertThat(requestRepository.findByStatus(PERIOD_ID, RequestStatus.ALLOCATED)).hasSize(3);
        assertThat(periodRepository.findTrades(PERIOD_ID))
                .isNotEmpty()
                .allSatisfy(trade -> assertThat(trade.state()).isEqualTo(TradeState.EXECUTED));
        assertThat(periodRepository.allTradesSettled(PERIOD_ID)).isFalse();

        // Re-running on the same date changes nothing: the cash still has not arrived.
        RunOutcome stillWaiting = runner.run(PERIOD_ID, PAYMENT_DATE);
        assertThat(stillWaiting.stateAfter()).isEqualTo(PeriodState.FUNDING);
        assertThat(paymentRepository.findByPeriod(PERIOD_ID)).isEmpty();

        // Once the sales settle, the payouts go out — once.
        RunOutcome afterSettlement = runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(6));

        assertThat(afterSettlement.stateAfter()).isEqualTo(PeriodState.SETTLING);
        assertThat(periodRepository.allTradesSettled(PERIOD_ID)).isTrue();
        assertThat(paymentRepository.findByPeriod(PERIOD_ID)).hasSize(3);
        assertThat(paymentRepository.unsettledLiability(PERIOD_ID))
                .isEqualTo(Money.ofCents(49_999_998L));

        settleAllPayments();
        uploadMatchingPositionFile();
        runner.run(PERIOD_ID, PAYMENT_DATE.plusDays(6));

        assertThat(periodRepository.require(PERIOD_ID).state()).isEqualTo(PeriodState.CLOSED);
        assertThat(paymentRepository.settledTotal(PERIOD_ID)).isEqualTo(Money.ofCents(49_999_998L));
    }
}
