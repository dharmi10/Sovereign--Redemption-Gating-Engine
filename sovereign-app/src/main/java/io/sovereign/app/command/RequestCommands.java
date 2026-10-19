package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.DealingPeriodRow;
import io.sovereign.app.projection.FundRepository;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.PolicyRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.IntakeDecision;
import io.sovereign.domain.request.RedemptionIntake;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RejectReason;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.request.SubscriptionRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Submitting redemptions and subscriptions, and the intake validation of §5 step 1.
 *
 * <p>Validation runs against the live fund plus the units already reserved by other pending
 * requests in this period, which is how two requests that are each individually valid but together
 * exceed one holding get the second rejected rather than both accepted (T13).
 */
@Service
public class RequestCommands {

    private static final Logger log = LoggerFactory.getLogger(RequestCommands.class);

    private final EventStore events;
    private final PeriodRepository periods;
    private final RequestRepository requests;
    private final FundRepository funds;
    private final PolicyRepository policies;

    public RequestCommands(EventStore events, PeriodRepository periods, RequestRepository requests,
                           FundRepository funds, PolicyRepository policies) {
        this.events = events;
        this.periods = periods;
        this.requests = requests;
        this.funds = funds;
        this.policies = policies;
    }

    /** What happened to a submitted redemption, and which period it landed in. */
    public record RedemptionOutcome(
            String requestId,
            String periodId,
            RequestStatus status,
            Optional<RejectReason> rejectReason,
            Units requestedUnits,
            boolean rolledToNextPeriod) {
    }

    /**
     * Submits a redemption against a period.
     *
     * @param receivedAt when the request arrived; compared with the cutoff, so a request one
     *                   second late rolls to the next period rather than being dealt at this
     *                   period's NAV (T14)
     */
    @Transactional
    public RedemptionOutcome submitRedemption(String periodId, String clientRequestId,
                                              String investorId, Units units, Instant receivedAt) {
        DealingPeriodRow period = requirePeriod(periodId);

        Optional<RequestRepository.RedemptionRow> existing =
                requests.findByClientRequestId(periodId, clientRequestId);
        if (existing.isPresent()) {
            // The same client request id in the same period is the same request, not a new one.
            RequestRepository.RedemptionRow row = existing.get();
            return new RedemptionOutcome(row.requestId(), periodId, row.status(),
                    row.rejectReason(), row.requestedUnits(), false);
        }

        boolean afterCutoff = receivedAt.isAfter(period.cutoffAt())
                || period.state().isAtLeast(PeriodState.CUT_OFF);
        if (afterCutoff) {
            return rollToNextPeriod(period, clientRequestId, investorId, units, receivedAt);
        }

        return accept(period, clientRequestId, investorId, units, receivedAt, RequestTier.NEW, false);
    }

    /**
     * A late request is not an error. It belongs to the next period and is dealt at that period's
     * NAV, which is the whole point of forward pricing: nobody gets to pick which NAV they deal at.
     */
    private RedemptionOutcome rollToNextPeriod(DealingPeriodRow period, String clientRequestId,
                                               String investorId, Units units, Instant receivedAt) {
        Optional<DealingPeriodRow> next = periods.findByFund(period.fundId()).stream()
                .filter(candidate -> candidate.dealingDate().isAfter(period.dealingDate()))
                .filter(candidate -> candidate.state() == PeriodState.OPEN)
                .findFirst();

        if (next.isEmpty()) {
            // No later period is open yet, so the request is refused with the stable code rather
            // than silently held somewhere a client cannot see it.
            String requestId = requestId(period.periodId(), clientRequestId);
            RedemptionRequest request = new RedemptionRequest(requestId, clientRequestId, investorId,
                    units, requests.nextSequence(period.periodId()), RequestTier.NEW, false);
            requests.insertRedemption(period.periodId(), request, receivedAt,
                    RequestStatus.REJECTED, RejectReason.AFTER_CUTOFF);
            appendRejected(period, request, RejectReason.AFTER_CUTOFF);
            return new RedemptionOutcome(requestId, period.periodId(), RequestStatus.REJECTED,
                    Optional.of(RejectReason.AFTER_CUTOFF), units, false);
        }

        log.info("period={} clientRequestId={} rolled to period={} because it arrived after cutoff",
                period.periodId(), clientRequestId, next.get().periodId());
        RedemptionOutcome outcome = accept(next.get(), clientRequestId, investorId, units,
                receivedAt, RequestTier.NEW, false);
        return new RedemptionOutcome(outcome.requestId(), next.get().periodId(), outcome.status(),
                outcome.rejectReason(), units, true);
    }

    private RedemptionOutcome accept(DealingPeriodRow period, String clientRequestId, String investorId,
                                     Units units, Instant receivedAt, RequestTier tier, boolean fullExit) {
        Fund fund = funds.require(period.fundId());
        Policy policy = policies.require(period.policyVersion());
        NavPerUnit indicativeNav = period.navPerUnit().orElseGet(fund::navPerUnit);

        String requestId = requestId(period.periodId(), clientRequestId);
        RedemptionRequest request = new RedemptionRequest(requestId, clientRequestId, investorId, units,
                requests.nextSequence(period.periodId()), tier, fullExit);

        // Reservations already in the database are replayed into the intake so that the check sees
        // every pending request, not just the ones submitted in this process.
        RedemptionIntake intake = new RedemptionIntake(fund, policy, indicativeNav);
        Units alreadyReserved = requests.reservedUnits(period.periodId(), investorId);
        if (alreadyReserved.isPositive()) {
            intake.submit(new RedemptionRequest("reservation:" + investorId, "reservation:" + investorId,
                    investorId, alreadyReserved, 0L, RequestTier.NEW, false));
        }

        IntakeDecision decision = intake.submit(request);

        String stream = NewEvent.requestStream(requestId);
        events.append(stream, List.of(NewEvent.of(stream, EventType.RedemptionRequested,
                CanonicalJson.object()
                        .put("requestId", requestId)
                        .put("clientRequestId", clientRequestId)
                        .put("periodId", period.periodId())
                        .put("investorId", investorId)
                        .put("requestedUnitsMicro", units.microUnits())
                        .put("tier", tier),
                period.policyVersion(), "submitRedemption:" + requestId)));

        return switch (decision) {
            case IntakeDecision.Accepted accepted -> {
                RedemptionRequest stored = accepted.request();
                requests.insertRedemption(period.periodId(), stored, receivedAt,
                        RequestStatus.ACCEPTED, null);
                events.append(stream, List.of(NewEvent.of(stream, EventType.RequestAccepted,
                        CanonicalJson.object()
                                .put("requestId", requestId)
                                .put("reservedUnitsMicro", units.microUnits())
                                .put("fullExit", stored.fullExit()),
                        period.policyVersion(), "submitRedemption:" + requestId)));
                log.info("period={} requestId={} investorId={} units={} accepted",
                        period.periodId(), requestId, investorId, units);
                yield new RedemptionOutcome(requestId, period.periodId(), RequestStatus.ACCEPTED,
                        Optional.empty(), units, false);
            }
            case IntakeDecision.Rejected rejected -> {
                requests.insertRedemption(period.periodId(), request, receivedAt,
                        RequestStatus.REJECTED, rejected.reason());
                appendRejected(period, request, rejected.reason());
                log.info("period={} requestId={} investorId={} units={} rejected reason={}",
                        period.periodId(), requestId, investorId, units, rejected.reason());
                yield new RedemptionOutcome(requestId, period.periodId(), RequestStatus.REJECTED,
                        Optional.of(rejected.reason()), units, false);
            }
        };
    }

    private void appendRejected(DealingPeriodRow period, RedemptionRequest request, RejectReason reason) {
        String stream = NewEvent.requestStream(request.requestId());
        events.append(stream, List.of(NewEvent.of(stream, EventType.RequestRejected,
                CanonicalJson.object()
                        .put("requestId", request.requestId())
                        .put("periodId", period.periodId())
                        .put("reason", reason),
                period.policyVersion(), "submitRedemption:" + request.requestId())));
    }

    /** Submits a subscription. Cash is assumed received at the dealing date unless cancelled. */
    @Transactional
    public SubscriptionRequest submitSubscription(String periodId, String clientRequestId,
                                                  String investorId, Money cash) {
        DealingPeriodRow period = requirePeriod(periodId);

        Optional<RequestRepository.SubscriptionRow> existing =
                requests.findSubscriptionByClientRequestId(periodId, clientRequestId);
        if (existing.isPresent()) {
            return existing.get().toRequest();
        }

        String requestId = requestId(periodId, clientRequestId);
        SubscriptionRequest request = new SubscriptionRequest(requestId, clientRequestId, investorId,
                cash, requests.nextSequence(periodId));
        requests.insertSubscription(periodId, request, "CASH_RECEIVED");

        String stream = NewEvent.requestStream(requestId);
        events.append(stream, List.of(
                NewEvent.of(stream, EventType.SubscriptionRequested, CanonicalJson.object()
                                .put("requestId", requestId)
                                .put("clientRequestId", clientRequestId)
                                .put("periodId", periodId)
                                .put("investorId", investorId)
                                .put("cashCents", cash.cents()),
                        period.policyVersion(), "submitSubscription:" + requestId),
                NewEvent.keyed(stream, EventType.SubscriptionCashReceived, CanonicalJson.object()
                                .put("requestId", requestId)
                                .put("cashCents", cash.cents()),
                        period.policyVersion(), "submitSubscription:" + requestId,
                        "subCash|" + requestId)));

        log.info("period={} requestId={} investorId={} cash={} subscription accepted",
                periodId, requestId, investorId, cash);
        return request;
    }

    public List<RequestRepository.RedemptionRow> redemptionsOf(String periodId) {
        return requests.findByPeriod(periodId);
    }

    public RequestRepository.RedemptionRow requireRedemption(String requestId) {
        return requests.findRedemption(requestId).orElseThrow(() ->
                new SovereignException(SovereignProblem.REQUEST_NOT_FOUND, requestId)
                        .with("requestId", requestId));
    }

    private DealingPeriodRow requirePeriod(String periodId) {
        return periods.find(periodId).orElseThrow(() ->
                new SovereignException(SovereignProblem.PERIOD_NOT_FOUND, periodId)
                        .with("periodId", periodId));
    }

    /** Deterministic, so a retry of the same client request id addresses the same request. */
    private static String requestId(String periodId, String clientRequestId) {
        return io.sovereign.domain.digest.Digest.id(periodId, clientRequestId, "REQ");
    }
}
