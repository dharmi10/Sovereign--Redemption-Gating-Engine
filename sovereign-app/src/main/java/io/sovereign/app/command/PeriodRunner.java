package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.config.EngineVersion;
import io.sovereign.app.config.FaultInjector;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.DealingPeriodRow;
import io.sovereign.app.projection.FundRepository;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.app.rail.PaymentRail;
import io.sovereign.app.recon.ReconciliationService;
import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.funding.FundingTrade;
import io.sovereign.domain.period.BusinessDays;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.period.SubscriptionIssuance;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.state.TradeState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Runs or resumes one dealing period.
 *
 * <p>The whole design of this class is the answer to "how do you know a crash cannot pay twice?".
 * {@code run} holds no progress in memory: on every invocation it reads the period's state from the
 * projection and executes the one step that state calls for. Each step commits atomically, and
 * every id a step generates — payment instruction, funding trade — is a deterministic hash of the
 * period and the request. So a step re-executed after a crash produces byte-identical events,
 * which the event store's idempotency keys collapse to the rows that are already there.
 *
 * <p>The settlement date is an input, not a clock read, for the same reason the engine takes the
 * dealing date as an input: a period that reads the wall clock cannot be replayed.
 */
@Service
public class PeriodRunner {

    private static final Logger log = LoggerFactory.getLogger(PeriodRunner.class);

    private final EventStore events;
    private final PeriodRepository periods;
    private final RequestRepository requests;
    private final FundRepository funds;
    private final PaymentRepository payments;
    private final PaymentRail rail;
    private final ReconciliationService reconciliation;
    private final PeriodInputsAssembler inputs;
    private final Optional<FaultInjector> faults;
    private final int tradeSettlementDays;

    public PeriodRunner(EventStore events, PeriodRepository periods, RequestRepository requests,
                        FundRepository funds, PaymentRepository payments,
                        PaymentRail rail, ReconciliationService reconciliation,
                        PeriodInputsAssembler inputs, Optional<FaultInjector> faults,
                        org.springframework.core.env.Environment environment) {
        this.events = events;
        this.periods = periods;
        this.requests = requests;
        this.funds = funds;
        this.payments = payments;
        this.rail = rail;
        this.reconciliation = reconciliation;
        this.inputs = inputs;
        this.faults = faults;
        this.tradeSettlementDays = Integer.parseInt(
                environment.getProperty("sovereign.trade-settlement-days", "0"));
    }

    /**
     * Executes every step the period is ready for, stopping at the first one that is waiting on
     * something external.
     *
     * @param asOf the business date to evaluate settlement against
     */
    @Transactional
    public RunOutcome run(String periodId, LocalDate asOf) {
        DealingPeriodRow period = periods.find(periodId)
                .orElseThrow(() -> new SovereignException(SovereignProblem.PERIOD_NOT_FOUND, periodId));

        PeriodState before = period.state();
        List<String> steps = new ArrayList<>();

        if (before == PeriodState.OPEN) {
            throw new SovereignException(SovereignProblem.PERIOD_NOT_CUT_OFF,
                    "period " + periodId + " is still open; call cutoff first");
        }
        if (before == PeriodState.CUT_OFF) {
            throw new SovereignException(SovereignProblem.NAV_NOT_STRUCK,
                    "period " + periodId + " has no struck NAV; call nav first");
        }
        if (before == PeriodState.CLOSED) {
            return reRunClosedPeriod(period);
        }

        PeriodState state = before;
        String stoppedBecause = "nothing left to do";

        if (state == PeriodState.PRICED) {
            allocate(period);
            steps.add("allocate");
            state = PeriodState.ALLOCATED;
        }

        if (state == PeriodState.ALLOCATED) {
            startFunding(period, asOf);
            steps.add("startFunding");
            state = PeriodState.FUNDING;
        }

        if (state == PeriodState.FUNDING) {
            settleDueTrades(period, asOf);
            steps.add("settleTrades");
            if (!periods.allTradesSettled(periodId)) {
                periods.updateState(periodId, PeriodState.FUNDING);
                stoppedBecause = "waiting for funding trades to settle";
                return new RunOutcome(periodId, before, PeriodState.FUNDING, steps, stoppedBecause, false);
            }
            instructPayments(period);
            steps.add("instructPayments");
            state = PeriodState.SETTLING;
            periods.updateState(periodId, state);
        }

        if (state == PeriodState.SETTLING) {
            if (!payments.allSettled(periodId)) {
                stoppedBecause = "waiting for payments to settle";
                return new RunOutcome(periodId, before, PeriodState.SETTLING, steps, stoppedBecause, false);
            }
            steps.add("reconcile");
            List<String> failedChecks = closePeriod(period);
            if (!failedChecks.isEmpty()) {
                return new RunOutcome(periodId, before, PeriodState.SETTLING, steps,
                        "reconciliation failed: " + String.join(", ", failedChecks),
                        false, failedChecks);
            }
            steps.add("close");
            state = PeriodState.CLOSED;
        }

        return new RunOutcome(periodId, before, state, steps, stoppedBecause, steps.isEmpty());
    }

    // --- step 1: allocation ----------------------------------------------------------------

    private void allocate(DealingPeriodRow period) {
        PeriodInputs inputs = rebuildInputs(period);
        PeriodResult result = DealingPeriodEngine.run(inputs);

        List<NewEvent> batch = new ArrayList<>();
        String stream = NewEvent.periodStream(period.periodId());
        String causation = "run:" + period.periodId() + ":allocate";

        batch.add(NewEvent.of(stream, EventType.PeriodAllocated, CanonicalJson.object()
                        .put("periodId", period.periodId())
                        .put("capacityCents", result.capacity().amount().cents())
                        .put("capacityUnitsMicro", result.capacity().units().microUnits())
                        .put("gateState", result.gate().state())
                        .put("gateSignal", result.gate().signal())
                        .put("allocatedUnitsMicro", result.allocation().allocatedUnits().microUnits())
                        .put("totalPayoutCents", result.allocation().totalPayout().cents())
                        .put("levyChargedCents", result.allocation().levyCharged().cents())
                        .put("roundingResidualCents", result.allocation().roundingResidual().cents())
                        .put("inputDigest", result.inputDigest())
                        .put("resultDigest", result.resultDigest()),
                period.policyVersion(), causation));

        for (Allocation allocation : result.allocation().allocations()) {
            batch.add(NewEvent.keyed(NewEvent.requestStream(allocation.requestId()),
                    EventType.AllocationComputed, CanonicalJson.object()
                            .put("requestId", allocation.requestId())
                            .put("periodId", period.periodId())
                            .put("investorId", allocation.investorId())
                            .put("allocatedUnitsMicro", allocation.allocatedUnits().microUnits())
                            .put("payoutCents", allocation.payout().cents())
                            .put("levyCents", allocation.levy().cents())
                            .put("remainderUnitsMicro", allocation.remainderUnits().microUnits())
                            .put("disposition", allocation.disposition())
                            .put("compulsoryCandidate", allocation.compulsoryCandidate()),
                    period.policyVersion(), causation,
                    "alloc|" + period.periodId() + "|" + allocation.requestId()));
        }

        // Events for one period span several streams, so each is appended to its own stream with
        // its own deterministic key; the period stream carries the version expectation.
        events.append(stream, batch.stream().filter(event -> event.streamId().equals(stream)).toList());
        batch.stream()
                .filter(event -> !event.streamId().equals(stream))
                .forEach(event -> events.append(event.streamId(), List.of(event)));

        for (Allocation allocation : result.allocation().allocations()) {
            RequestStatus status = allocation.isUnfilled() ? RequestStatus.UNFILLED : RequestStatus.ALLOCATED;
            requests.saveAllocation(allocation, status);
            if (allocation.compulsoryCandidate()) {
                flagCompulsory(period, allocation);
            }
            if (allocation.disposition() == RemainderDisposition.CARRIED_FORWARD
                    && allocation.remainderUnits().isPositive()) {
                carryForward(period, allocation);
            }
        }

        for (SubscriptionIssuance issuance : result.subscriptions()) {
            requests.recordIssuance(issuance.requestId(), issuance.unitsIssued(), "UNITS_ISSUED");
        }

        funds.save(result.closingFund());
        periods.lockNav(period.periodId());
        periods.updateState(period.periodId(), PeriodState.ALLOCATED);
        periods.saveResult(result, EngineVersion.value(),
                events.sequenceRange(stream).map(range -> range[0]).orElse(0L),
                events.sequenceRange(stream).map(range -> range[1]).orElse(0L));

        log.info("period={} step=allocate gate={} capacity={} allocated={} payout={} resultDigest={}",
                period.periodId(), result.gate().state(), result.capacity().amount(),
                result.allocation().allocatedUnits(), result.allocation().totalPayout(),
                result.resultDigest());

        faults.ifPresent(injector -> injector.checkpoint(FaultInjector.AFTER_ALLOCATION));
    }

    private void flagCompulsory(DealingPeriodRow period, Allocation allocation) {
        events.append(NewEvent.requestStream(allocation.requestId()), List.of(
                NewEvent.keyed(NewEvent.requestStream(allocation.requestId()),
                        EventType.CompulsoryRedemptionFlagged, CanonicalJson.object()
                                .put("investorId", allocation.investorId())
                                .put("periodId", period.periodId()),
                        period.policyVersion(), "run:" + period.periodId(),
                        "compulsory|" + period.periodId() + "|" + allocation.investorId())));
    }

    private void carryForward(DealingPeriodRow period, Allocation allocation) {
        events.append(NewEvent.requestStream(allocation.requestId()), List.of(
                NewEvent.keyed(NewEvent.requestStream(allocation.requestId()),
                        EventType.RemainderCarriedForward, CanonicalJson.object()
                                .put("investorId", allocation.investorId())
                                .put("periodId", period.periodId())
                                .put("unitsMicro", allocation.remainderUnits().microUnits()),
                        period.policyVersion(), "run:" + period.periodId(),
                        "carry|" + period.periodId() + "|" + allocation.requestId())));
    }

    // --- step 2: funding -------------------------------------------------------------------

    private void startFunding(DealingPeriodRow period, LocalDate asOf) {
        PeriodResult result = DealingPeriodEngine.run(rebuildInputs(period));
        String stream = NewEvent.periodStream(period.periodId());
        String causation = "run:" + period.periodId() + ":fund";

        events.append(stream, List.of(NewEvent.of(stream, EventType.FundingStarted,
                CanonicalJson.object()
                        .put("periodId", period.periodId())
                        .put("neededCents", result.allocation().totalPayout().cents())
                        .put("tradeCount", result.funding().trades().size()),
                period.policyVersion(), causation)));

        LocalDate settlementDate = BusinessDays.add(period.paymentDate(), tradeSettlementDays);

        for (FundingTrade trade : result.funding().trades()) {
            periods.saveTrade(period.periodId(), trade, TradeState.PROPOSED, settlementDate);
            events.append(stream, List.of(NewEvent.keyed(stream, EventType.FundingTradeProposed,
                    tradePayload(trade).put("settlementDate", settlementDate.toString()),
                    period.policyVersion(), causation, "tradeProposed|" + trade.tradeId())));

            periods.updateTradeState(trade.tradeId(), TradeState.EXECUTED);
            events.append(stream, List.of(NewEvent.keyed(stream, EventType.FundingTradeExecuted,
                    tradePayload(trade), period.policyVersion(), causation,
                    "tradeExecuted|" + trade.tradeId())));
        }

        periods.updateState(period.periodId(), PeriodState.FUNDING);
        log.info("period={} step=startFunding trades={} settlementDate={} haircutCost={}",
                period.periodId(), result.funding().trades().size(), settlementDate,
                result.funding().haircutCost());

        faults.ifPresent(injector -> injector.checkpoint(FaultInjector.AFTER_FUNDING_PROPOSED));
    }

    /**
     * Settles every trade whose settlement date has arrived. A trade that has not settled keeps the
     * period in {@code FUNDING}: the fund pays investors out of cash it has received, never out of a
     * sale it merely expects to settle (T05).
     */
    private void settleDueTrades(DealingPeriodRow period, LocalDate asOf) {
        String stream = NewEvent.periodStream(period.periodId());
        for (PeriodRepository.TradeRow trade : periods.findTrades(period.periodId())) {
            if (trade.state() == TradeState.SETTLED || trade.settlementDate().isAfter(asOf)) {
                continue;
            }
            periods.updateTradeState(trade.tradeId(), TradeState.SETTLED);
            events.append(stream, List.of(NewEvent.keyed(stream, EventType.FundingTradeSettled,
                    tradePayload(trade.toTrade()).put("settledOn", asOf.toString()),
                    period.policyVersion(), "run:" + period.periodId() + ":settleTrades",
                    "tradeSettled|" + trade.tradeId())));
        }
    }

    private static CanonicalJson.Obj tradePayload(FundingTrade trade) {
        return CanonicalJson.object()
                .put("tradeId", trade.tradeId())
                .put("assetClass", trade.assetClass())
                .put("marketValueSoldCents", trade.marketValueSold().cents())
                .put("haircutRaw", trade.haircut().raw())
                .put("proceedsCents", trade.proceeds().cents());
    }

    // --- step 3: payments ------------------------------------------------------------------

    private void instructPayments(DealingPeriodRow period) {
        String stream = NewEvent.periodStream(period.periodId());
        String causation = "run:" + period.periodId() + ":instructPayments";

        events.append(stream, List.of(NewEvent.of(stream, EventType.PeriodFunded,
                CanonicalJson.object().put("periodId", period.periodId()),
                period.policyVersion(), causation)));

        List<RequestRepository.RedemptionRow> allocated =
                requests.findByStatus(period.periodId(), RequestStatus.ALLOCATED);

        for (RequestRepository.RedemptionRow request : allocated) {
            requests.updateStatus(request.requestId(), RequestStatus.FUNDED);

            // Net of any anti-dilution levy: the levy was withheld, so it is not instructed and
            // never reaches the rail. The gross payout stays on the request row for conservation.
            io.sovereign.domain.money.Money amount = request.netPayout();
            if (!amount.isPositive()) {
                continue;
            }

            String instructionId = Digest.paymentInstructionId(period.periodId(), request.requestId());
            payments.instruct(instructionId, period.periodId(), request.requestId(),
                    request.investorId(), amount);

            PaymentRail.Acknowledgement ack = rail.submit(instructionId, request.investorId(), amount);
            if (ack == PaymentRail.Acknowledgement.REJECTED) {
                payments.fail(instructionId, "rail rejected the instruction");
                requests.updateStatus(request.requestId(), RequestStatus.FAILED);
                events.append(stream, List.of(NewEvent.keyed(stream, EventType.PaymentFailed,
                        CanonicalJson.object()
                                .put("instructionId", instructionId)
                                .put("requestId", request.requestId())
                                .put("reason", "rail rejected the instruction"),
                        period.policyVersion(), causation, "payFailed|" + instructionId + "|0")));
                continue;
            }

            requests.updateStatus(request.requestId(), RequestStatus.PAYMENT_INSTRUCTED);
            events.append(stream, List.of(NewEvent.keyed(stream, EventType.PaymentInstructed,
                    CanonicalJson.object()
                            .put("instructionId", instructionId)
                            .put("requestId", request.requestId())
                            .put("investorId", request.investorId())
                            .put("amountCents", amount.cents())
                            .put("acknowledgement", ack),
                    period.policyVersion(), causation, "payInstructed|" + instructionId)));

            log.info("period={} requestId={} instructionId={} amount={} ack={}",
                    period.periodId(), request.requestId(), instructionId, amount, ack);
        }

        faults.ifPresent(injector -> injector.checkpoint(FaultInjector.AFTER_PAYMENT_INSTRUCTED));
    }

    // --- step 4: close ---------------------------------------------------------------------

    /**
     * Runs the §7 checks and closes the period, or reports why it could not.
     *
     * <p>Deliberately returns rather than throwing on a failed check. Throwing would roll this
     * transaction back, and the checks and breaks written moments earlier would roll back with it
     * — leaving an operator with a refused close and no record of why. Returning lets the
     * evidence commit; the HTTP layer turns the outcome into {@code RECONCILIATION_FAILED}
     * outside the transaction boundary.
     *
     * @return the names of the checks that failed, empty when the period closed
     */
    private List<String> closePeriod(DealingPeriodRow period) {
        List<CheckResult> checks = reconciliation.runAll(period.periodId());
        List<String> failed = checks.stream()
                .filter(check -> !check.passed())
                .map(CheckResult::name)
                .toList();

        if (!failed.isEmpty()) {
            log.warn("period={} cannot close; checks failed: {}", period.periodId(), failed);
            return failed;
        }

        String stream = NewEvent.periodStream(period.periodId());
        events.append(stream, List.of(NewEvent.of(stream, EventType.PeriodClosed,
                CanonicalJson.object()
                        .put("periodId", period.periodId())
                        .put("checksPassed", checks.size()),
                period.policyVersion(), "run:" + period.periodId() + ":close")));

        periods.markClosed(period.periodId());
        log.info("period={} step=close checksPassed={}", period.periodId(), checks.size());

        faults.ifPresent(injector -> injector.checkpoint(FaultInjector.AFTER_RECONCILIATION));
        return List.of();
    }

    // --- re-running a closed period --------------------------------------------------------

    /**
     * T11. A closed period whose recorded inputs still hash to the same value is a no-op returning
     * the stored result; one whose inputs have changed is refused, because silently re-deciding a
     * closed period is how a fund pays an investor twice.
     */
    private RunOutcome reRunClosedPeriod(DealingPeriodRow period) {
        PeriodRepository.StoredDigests stored = periods.findDigests(period.periodId())
                .orElseThrow(() -> new SovereignException(SovereignProblem.PERIOD_NOT_FOUND,
                        "period " + period.periodId() + " is closed but has no stored result"));

        String currentInputDigest = io.sovereign.domain.digest.PeriodDigests
                .inputDigest(rebuildInputs(period));

        if (!currentInputDigest.equals(stored.inputDigest())) {
            throw new SovereignException(SovereignProblem.PERIOD_CLOSED_INPUTS_CHANGED,
                    "period " + period.periodId() + " is closed and its inputs have changed")
                    .with("storedInputDigest", stored.inputDigest())
                    .with("currentInputDigest", currentInputDigest);
        }
        return RunOutcome.noOp(period.periodId(), PeriodState.CLOSED,
                "already closed with unchanged inputs");
    }

    // --- rebuilding the engine's inputs ----------------------------------------------------

    /** Delegates to the shared assembler, so orchestration and reconciliation see one truth. */
    public PeriodInputs rebuildInputs(DealingPeriodRow period) {
        return inputs.assemble(period);
    }
}
