package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.PolicyRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.app.rail.PaymentRail;
import io.sovereign.app.rail.SimulatedPaymentRail;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.state.RequestEventType;
import io.sovereign.domain.state.RequestTransitions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Settlement and failure callbacks from the payment rail.
 *
 * <p>This is where the no-double-payment guarantee is cashed in. A duplicate settlement callback
 * finds the payment already {@code SETTLED}; the conditional update matches no row, the state
 * machine reports the event as already applied, and no second {@code PaymentSettled} is appended
 * (T16). A failure increments the retry count against the same deterministic instruction id, and
 * crossing {@code maxPaymentRetries} moves the payment to {@code HELD} rather than retrying for
 * ever (T09).
 */
@Service
public class RailCallbackCommands {

    private static final Logger log = LoggerFactory.getLogger(RailCallbackCommands.class);

    private final EventStore events;
    private final PaymentRepository payments;
    private final RequestRepository requests;
    private final PeriodRepository periods;
    private final PolicyRepository policies;
    private final PaymentRail rail;

    public RailCallbackCommands(EventStore events, PaymentRepository payments,
                                RequestRepository requests, PeriodRepository periods,
                                PolicyRepository policies, PaymentRail rail) {
        this.events = events;
        this.payments = payments;
        this.requests = requests;
        this.periods = periods;
        this.policies = policies;
        this.rail = rail;
    }

    /** What a callback did, so the caller can see a duplicate was recognised rather than applied. */
    public record CallbackOutcome(
            String instructionId,
            RequestStatus status,
            boolean applied,
            String note) {
    }

    @Transactional
    public CallbackOutcome settled(String instructionId) {
        PaymentRepository.PaymentRow payment = require(instructionId);

        RequestTransitions.Outcome outcome =
                RequestTransitions.apply(payment.status(), RequestEventType.PaymentSettled);

        if (outcome instanceof RequestTransitions.Outcome.AlreadyApplied) {
            log.info("instructionId={} duplicate settlement callback ignored; already SETTLED",
                    instructionId);
            return new CallbackOutcome(instructionId, RequestStatus.SETTLED, false,
                    "duplicate callback ignored");
        }

        boolean updated = payments.settle(instructionId);
        if (!updated) {
            // Another thread settled it between the read and the update. Same answer.
            return new CallbackOutcome(instructionId, RequestStatus.SETTLED, false,
                    "already settled by a concurrent callback");
        }

        if (rail instanceof SimulatedPaymentRail simulated) {
            simulated.confirmSettled(instructionId);
        }
        requests.updateStatus(payment.requestId(), RequestStatus.SETTLED);

        appendPaymentEvent(payment, EventType.PaymentSettled, CanonicalJson.object()
                .put("instructionId", instructionId)
                .put("requestId", payment.requestId())
                .put("amountCents", payment.amount().cents()),
                "paySettled|" + instructionId);

        log.info("instructionId={} requestId={} amount={} settled",
                instructionId, payment.requestId(), payment.amount());
        return new CallbackOutcome(instructionId, RequestStatus.SETTLED, true, "settled");
    }

    @Transactional
    public CallbackOutcome failed(String instructionId, String reason) {
        PaymentRepository.PaymentRow payment = require(instructionId);

        if (payment.status() == RequestStatus.SETTLED) {
            // A settled payment cannot fail. SETTLED is terminal, and the rail contradicting
            // itself is a reconciliation break, not a state change.
            log.warn("instructionId={} rail reported a failure for an already settled payment",
                    instructionId);
            return new CallbackOutcome(instructionId, RequestStatus.SETTLED, false,
                    "failure callback for a settled payment ignored");
        }

        payments.fail(instructionId, reason);
        requests.updateStatus(payment.requestId(), RequestStatus.FAILED);

        appendPaymentEvent(payment, EventType.PaymentFailed, CanonicalJson.object()
                .put("instructionId", instructionId)
                .put("requestId", payment.requestId())
                .put("reason", reason)
                .put("retryCount", payment.retryCount()),
                "payFailed|" + instructionId + "|" + payment.retryCount());

        int maxRetries = policies.require(
                periods.require(payment.periodId()).policyVersion()).maxPaymentRetries();

        if (payment.retryCount() >= maxRetries) {
            payments.hold(instructionId);
            requests.updateStatus(payment.requestId(), RequestStatus.HELD);
            appendPaymentEvent(payment, EventType.PaymentHeld, CanonicalJson.object()
                    .put("instructionId", instructionId)
                    .put("requestId", payment.requestId())
                    .put("retryCount", payment.retryCount())
                    .put("maxPaymentRetries", maxRetries),
                    "payHeld|" + instructionId);
            log.warn("instructionId={} held after {} retries; needs manual resolution",
                    instructionId, payment.retryCount());
            return new CallbackOutcome(instructionId, RequestStatus.HELD, true,
                    "held after " + payment.retryCount() + " retries");
        }

        return new CallbackOutcome(instructionId, RequestStatus.FAILED, true, reason);
    }

    /**
     * Retries a failed payment. The instruction id is unchanged, so the rail sees the same
     * reference it saw before and the retry count goes up by one — the payout never doubles.
     */
    @Transactional
    public CallbackOutcome retry(String instructionId) {
        PaymentRepository.PaymentRow payment = require(instructionId);

        RequestTransitions.Outcome outcome =
                RequestTransitions.apply(payment.status(), RequestEventType.PaymentInstructed);
        if (outcome instanceof RequestTransitions.Outcome.AlreadyApplied) {
            return new CallbackOutcome(instructionId, payment.status(), false,
                    "already instructed");
        }

        payments.retry(instructionId);
        requests.updateStatus(payment.requestId(), RequestStatus.PAYMENT_INSTRUCTED);
        PaymentRail.Acknowledgement ack =
                rail.submit(instructionId, payment.investorId(), payment.amount());

        appendPaymentEvent(payment, EventType.PaymentInstructed, CanonicalJson.object()
                .put("instructionId", instructionId)
                .put("requestId", payment.requestId())
                .put("amountCents", payment.amount().cents())
                .put("retryCount", payment.retryCount() + 1)
                .put("acknowledgement", ack),
                "payInstructed|" + instructionId + "|" + (payment.retryCount() + 1));

        if (ack == PaymentRail.Acknowledgement.REJECTED) {
            return failed(instructionId, "rail rejected the retry");
        }
        return new CallbackOutcome(instructionId, RequestStatus.PAYMENT_INSTRUCTED, true,
                "retried as " + ack);
    }

    private void appendPaymentEvent(PaymentRepository.PaymentRow payment, EventType type,
                                    CanonicalJson.Obj payload, String idempotencyKey) {
        String stream = NewEvent.periodStream(payment.periodId());
        int policyVersion = periods.require(payment.periodId()).policyVersion();
        events.append(stream, List.of(NewEvent.keyed(stream, type, payload, policyVersion,
                "railCallback:" + payment.instructionId(), idempotencyKey)));
    }

    private PaymentRepository.PaymentRow require(String instructionId) {
        return payments.find(instructionId).orElseThrow(() ->
                new SovereignException(SovereignProblem.PAYMENT_NOT_FOUND, instructionId)
                        .with("instructionId", instructionId));
    }
}
