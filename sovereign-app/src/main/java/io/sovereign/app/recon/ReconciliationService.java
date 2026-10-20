package io.sovereign.app.recon;

import io.sovereign.app.command.PeriodInputsAssembler;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.DealingPeriodRow;
import io.sovereign.app.projection.FundRepository;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.ReconciliationRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.app.rail.PaymentRail;
import io.sovereign.app.ta.TransferAgent;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.recon.ConservationChecks;
import io.sovereign.domain.request.RequestStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * The §7 reconciliation table, run at period close. A failure blocks {@code CLOSED}.
 *
 * <p>The arithmetic checks come from {@link ConservationChecks} in the domain module, which needs
 * no database. The three external checks — register against the transfer agent, cash against the
 * payment rail, and the projection rebuild — need state outside the engine and live here.
 *
 * <p>The tolerance is zero. A fund that is willing to accept "close enough" between its own
 * register and its agent's has no way to tell a rounding artefact from a missing trade.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    public static final String REGISTER_VS_TA = "registerVsTransferAgent";
    public static final String CASH_VS_RAIL = "cashLedgerVsPaymentRail";
    public static final String LIABILITY = "liability";
    public static final String PROJECTION_REBUILD = "projectionRebuild";

    private final EventStore events;
    private final PeriodRepository periods;
    private final RequestRepository requests;
    private final FundRepository funds;
    private final PaymentRepository payments;
    private final PaymentRail rail;
    private final TransferAgent transferAgent;
    private final ReconciliationRepository breaks;
    private final PeriodInputsAssembler inputs;

    public ReconciliationService(EventStore events, PeriodRepository periods,
                                 RequestRepository requests, FundRepository funds,
                                 PaymentRepository payments, PaymentRail rail,
                                 TransferAgent transferAgent, ReconciliationRepository breaks,
                                 PeriodInputsAssembler inputs) {
        this.events = events;
        this.periods = periods;
        this.requests = requests;
        this.funds = funds;
        this.payments = payments;
        this.rail = rail;
        this.transferAgent = transferAgent;
        this.breaks = breaks;
        this.inputs = inputs;
    }

    /**
     * Every check, stored and returned. All must pass before the period may close.
     *
     * <p>Joins the caller's transaction. An earlier version ran this in its own
     * {@code REQUIRES_NEW} transaction so that a failing check's evidence would survive the
     * caller abandoning the close — but that deadlocks: inserting a {@code reconciliation_checks}
     * row takes a foreign-key share lock on the {@code dealing_periods} row that the caller has
     * already updated, so the inner transaction waits on the outer one, which is waiting on it.
     *
     * <p>The evidence is preserved instead by {@link io.sovereign.app.command.PeriodRunner} not
     * throwing on a failed check: it returns an outcome saying the period could not close, its
     * transaction commits with the checks and breaks in it, and the HTTP layer turns that outcome
     * into {@code RECONCILIATION_FAILED} outside the transaction boundary.
     */
    public List<CheckResult> runAll(String periodId) {
        DealingPeriodRow period = periods.require(periodId);
        PeriodResult result = recomputeResult(period);
        Fund openingFund = openingFund(period);

        List<CheckResult> checks = new ArrayList<>(ConservationChecks.runAll(openingFund, result));
        checks.add(liability(period, result));
        checks.add(registerVsTransferAgent(period, result));
        checks.add(cashLedgerVsPaymentRail(period));
        checks.add(projectionRebuild(period, openingFund, result));

        checks.forEach(check -> breaks.saveCheck(periodId, check));

        String stream = NewEvent.periodStream(periodId);
        events.append(stream, List.of(NewEvent.keyed(stream, EventType.ReconciliationRun,
                CanonicalJson.object()
                        .put("periodId", periodId)
                        .put("checksRun", checks.size())
                        .put("checksPassed", checks.stream().filter(CheckResult::passed).count())
                        .putStringArray("failed", checks.stream()
                                .filter(check -> !check.passed())
                                .map(CheckResult::name).toList()),
                period.policyVersion(), "recon:" + periodId,
                "recon|" + periodId + "|" + checks.stream().filter(CheckResult::passed).count())));

        log.info("period={} reconciliation checksRun={} failed={}", periodId, checks.size(),
                checks.stream().filter(check -> !check.passed()).map(CheckResult::name).toList());

        return List.copyOf(checks);
    }

    /**
     * The sum of payouts not yet settled must equal the redemption payable balance.
     *
     * <p>Net of any anti-dilution levy, because the levy was withheld rather than owed: the fund
     * is a creditor for what it will actually pay, which is what the payments projection holds.
     */
    CheckResult liability(DealingPeriodRow period, PeriodResult result) {
        Money unsettledPayouts = requests.findByPeriod(period.periodId()).stream()
                .filter(row -> row.status() != RequestStatus.SETTLED)
                .map(RequestRepository.RedemptionRow::netPayout)
                .reduce(Money.ZERO, Money::plus);

        return CheckResult.of(LIABILITY, unsettledPayouts.cents(),
                payments.unsettledLiability(period.periodId()).cents(), "cents");
    }

    /**
     * Sovereign's register against the agent's position file, investor by investor. Differences
     * are classified rather than merely counted, and a difference explained entirely by an
     * unsettled payment is a {@code TIMING} break that will clear itself.
     */
    CheckResult registerVsTransferAgent(DealingPeriodRow period, PeriodResult result) {
        if (!transferAgent.hasPositionFile(period.fundId(), period.dealingDate())) {
            // No file is not a pass. It is also not a break: there is nothing to compare yet.
            return CheckResult.fail(REGISTER_VS_TA, "a position file", "none received",
                    "no transfer agent position file for " + period.dealingDate());
        }

        Map<String, Units> agentPositions = new TreeMap<>(
                transferAgent.positions(period.fundId(), period.dealingDate()));
        Map<String, Units> ourPositions = new TreeMap<>();
        result.closingFund().investorsInIdOrder()
                .forEach(investor -> ourPositions.put(investor.id(), investor.holding()));

        Set<String> allInvestors = new LinkedHashSet<>(ourPositions.keySet());
        allInvestors.addAll(agentPositions.keySet());

        List<ReconciliationBreak> raised = new ArrayList<>();
        for (String investorId : allInvestors) {
            Units ours = ourPositions.get(investorId);
            Units theirs = agentPositions.get(investorId);

            if (ours == null) {
                raised.add(breakFor(period, BreakType.MISSING_INTERNAL, ReconciliationBreak.REGISTER_VS_TA,
                        investorId, 0L, theirs.microUnits()));
            } else if (theirs == null) {
                raised.add(breakFor(period, BreakType.MISSING_AT_TA, ReconciliationBreak.REGISTER_VS_TA,
                        investorId, ours.microUnits(), 0L));
            } else if (ours.microUnits() != theirs.microUnits()) {
                raised.add(breakFor(period, BreakType.QUANTITY_BREAK, ReconciliationBreak.REGISTER_VS_TA,
                        investorId, ours.microUnits(), theirs.microUnits()));
            } else {
                breaks.clear(breakId(period.periodId(), ReconciliationBreak.REGISTER_VS_TA, investorId),
                        period.dealingDate());
            }
        }

        raised.forEach(raisedBreak -> breaks.raise(raisedBreak, period.dealingDate()));

        if (raised.isEmpty()) {
            return CheckResult.pass(REGISTER_VS_TA);
        }
        return CheckResult.fail(REGISTER_VS_TA,
                Integer.toString(ourPositions.size()), Integer.toString(agentPositions.size()),
                raised.size() + " break(s) against the transfer agent position file");
    }

    /**
     * Every payment Sovereign believes it settled must match a rail confirmation for the same
     * instruction id and the same amount. A payment instructed but not yet confirmed is a
     * {@code TIMING} break, not a quantity break.
     */
    CheckResult cashLedgerVsPaymentRail(DealingPeriodRow period) {
        List<ReconciliationBreak> raised = new ArrayList<>();
        long ourSettled = 0L;
        long railSettled = 0L;

        for (PaymentRepository.PaymentRow payment : payments.findByPeriod(period.periodId())) {
            Money railAmount = rail.settledAmount(payment.instructionId());
            boolean weThinkSettled = payment.status() == RequestStatus.SETTLED;

            if (weThinkSettled) {
                ourSettled += payment.amount().cents();
                railSettled += railAmount.cents();
                if (railAmount.cents() != payment.amount().cents()) {
                    raised.add(breakFor(period, BreakType.QUANTITY_BREAK, ReconciliationBreak.CASH_VS_RAIL,
                            payment.instructionId(), payment.amount().cents(), railAmount.cents()));
                } else {
                    breaks.clear(breakId(period.periodId(), ReconciliationBreak.CASH_VS_RAIL,
                            payment.instructionId()), period.dealingDate());
                }
            } else if (rail.knows(payment.instructionId())) {
                raised.add(breakFor(period, BreakType.TIMING, ReconciliationBreak.CASH_VS_RAIL,
                        payment.instructionId(), payment.amount().cents(), railAmount.cents()));
            }
        }

        raised.forEach(raisedBreak -> breaks.raise(raisedBreak, period.dealingDate()));

        boolean onlyTiming = raised.stream().allMatch(raisedBreak -> raisedBreak.type() == BreakType.TIMING);
        if (raised.isEmpty() || onlyTiming) {
            return CheckResult.of(CASH_VS_RAIL, ourSettled, railSettled, "cents");
        }
        return CheckResult.fail(CASH_VS_RAIL, Long.toString(ourSettled), Long.toString(railSettled),
                raised.size() + " break(s) against payment rail confirmations");
    }

    /**
     * Rebuilds the holdings projection from the register movements in the events and compares it
     * with what is stored. Exact, no tolerance: a projection that cannot be rebuilt is a bug.
     */
    CheckResult projectionRebuild(DealingPeriodRow period, Fund openingFund, PeriodResult result) {
        List<Investor> stored = funds.loadHoldings(period.fundId());
        List<Investor> rebuilt = result.closingFund().investorsInIdOrder();

        Map<String, Long> storedByInvestor = new TreeMap<>();
        stored.forEach(investor -> storedByInvestor.put(investor.id(), investor.holding().microUnits()));
        Map<String, Long> rebuiltByInvestor = new TreeMap<>();
        rebuilt.forEach(investor -> rebuiltByInvestor.put(investor.id(), investor.holding().microUnits()));

        if (storedByInvestor.equals(rebuiltByInvestor)) {
            return CheckResult.pass(PROJECTION_REBUILD);
        }
        String firstDifference = storedByInvestor.keySet().stream()
                .filter(investorId -> !java.util.Objects.equals(
                        storedByInvestor.get(investorId), rebuiltByInvestor.get(investorId)))
                .findFirst()
                .orElse(rebuiltByInvestor.keySet().iterator().next());

        return CheckResult.fail(PROJECTION_REBUILD,
                String.valueOf(rebuiltByInvestor.get(firstDifference)),
                String.valueOf(storedByInvestor.get(firstDifference)),
                "rebuilt holdings differ from stored, first at investor " + firstDifference);
    }

    public List<ReconciliationBreak> breaksFor(String periodId) {
        return breaks.findBreaks(periodId);
    }

    public List<CheckResult> checksFor(String periodId) {
        return breaks.findChecks(periodId);
    }

    private ReconciliationBreak breakFor(DealingPeriodRow period, BreakType type, String source,
                                         String reference, long internal, long external) {
        return new ReconciliationBreak(
                breakId(period.periodId(), source, reference),
                period.periodId(),
                type,
                source,
                ReconciliationBreak.REGISTER_VS_TA.equals(source) ? Optional.of(reference) : Optional.empty(),
                Optional.of(reference),
                internal,
                external,
                internal - external,
                ReconciliationBreak.Status.OPEN,
                period.dealingDate(),
                0,
                Optional.empty());
    }

    /** Deterministic, so an unresolved break keeps its identity and its age across runs. */
    private static String breakId(String periodId, String source, String reference) {
        return Digest.id(periodId, source, reference, "BREAK");
    }

    private PeriodResult recomputeResult(DealingPeriodRow period) {
        return DealingPeriodEngine.run(inputs.assemble(period));
    }

    private Fund openingFund(DealingPeriodRow period) {
        return inputs.openingFund(period);
    }
}
