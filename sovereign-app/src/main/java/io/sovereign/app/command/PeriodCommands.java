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
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.state.PeriodTransitions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Opening a period, closing its request window and striking its NAV.
 */
@Service
public class PeriodCommands {

    private static final Logger log = LoggerFactory.getLogger(PeriodCommands.class);

    private final EventStore events;
    private final PeriodRepository periods;
    private final PolicyRepository policies;
    private final FundRepository funds;
    private final FundSnapshotCodec snapshots;

    public PeriodCommands(EventStore events, PeriodRepository periods, PolicyRepository policies,
                          FundRepository funds, FundSnapshotCodec snapshots) {
        this.events = events;
        this.periods = periods;
        this.policies = policies;
        this.funds = funds;
        this.snapshots = snapshots;
    }

    @Transactional
    public DealingPeriodRow open(String periodId, String fundId, LocalDate dealingDate,
                                 Instant cutoffAt, LocalDate paymentDate, int policyVersion) {
        if (periods.find(periodId).isPresent()) {
            throw new SovereignException(SovereignProblem.PERIOD_ALREADY_EXISTS, periodId)
                    .with("periodId", periodId);
        }
        if (!policies.exists(policyVersion)) {
            throw new SovereignException(SovereignProblem.POLICY_NOT_FOUND,
                    "policy version " + policyVersion + " has not been published")
                    .with("policyVersion", policyVersion);
        }
        funds.find(fundId).orElseThrow(() ->
                new SovereignException(SovereignProblem.FUND_NOT_FOUND, fundId).with("fundId", fundId));

        periods.open(periodId, fundId, dealingDate, cutoffAt, paymentDate, policyVersion);

        String stream = NewEvent.periodStream(periodId);
        events.append(stream, List.of(NewEvent.of(stream, EventType.PeriodOpened,
                CanonicalJson.object()
                        .put("periodId", periodId)
                        .put("fundId", fundId)
                        .put("dealingDate", dealingDate.toString())
                        .put("cutoffAt", cutoffAt.toString())
                        .put("paymentDate", paymentDate.toString())
                        .put("policyVersion", policyVersion),
                policyVersion, "openPeriod:" + periodId)));

        log.info("period={} opened dealingDate={} policyVersion={}", periodId, dealingDate, policyVersion);
        return periods.require(periodId);
    }

    /** Closes the request window. Requests received after this belong to the next period (T14). */
    @Transactional
    public DealingPeriodRow cutoff(String periodId) {
        DealingPeriodRow period = require(periodId);
        if (period.state().isAtLeast(PeriodState.CUT_OFF)) {
            return period;
        }

        PeriodState next = PeriodTransitions.apply(period.state(), PeriodTransitions.Event.PeriodCutOff);
        periods.updateState(periodId, next);

        String stream = NewEvent.periodStream(periodId);
        events.append(stream, List.of(NewEvent.of(stream, EventType.PeriodCutOff,
                CanonicalJson.object().put("periodId", periodId),
                period.policyVersion(), "cutoff:" + periodId)));

        log.info("period={} cutoff", periodId);
        return periods.require(periodId);
    }

    /**
     * Records the administrator's NAV, or corrects it. §5 step 3: a correction is accepted only
     * before allocation; after allocation it is refused with {@code NAV_LOCKED} (T06).
     *
     * <p>The event carries a snapshot of the fund as it stands now. That snapshot is the opening
     * fund of this period for every later replay, which is why it is written here, at the strike,
     * rather than derived afterwards.
     */
    @Transactional
    public DealingPeriodRow strikeNav(String periodId, Money strikeNav, NavPerUnit navPerUnit) {
        DealingPeriodRow period = require(periodId);

        if (period.state().isBefore(PeriodState.CUT_OFF)) {
            throw new SovereignException(SovereignProblem.PERIOD_NOT_CUT_OFF,
                    "period " + periodId + " must be cut off before a NAV is struck")
                    .with("periodId", periodId);
        }
        if (period.navLocked() || PeriodTransitions.navIsLocked(period.state())) {
            throw new SovereignException(SovereignProblem.NAV_LOCKED,
                    "period " + periodId + " has already allocated; its NAV cannot be corrected")
                    .with("periodId", periodId)
                    .with("state", period.state().name());
        }

        Fund fund = funds.require(period.fundId());
        periods.strikeNav(periodId, strikeNav, navPerUnit);
        if (period.state() == PeriodState.CUT_OFF) {
            periods.updateState(periodId, PeriodState.PRICED);
        }

        String stream = NewEvent.periodStream(periodId);
        // A correction is a second NavStruck event, not an edit of the first: the event store is
        // append-only, and the later event is the one the assembler reads.
        int correctionCount = (int) events.readStream(stream).stream()
                .filter(event -> event.type() == EventType.NavStruck)
                .count();

        // The snapshot is nested under openingFund so the codec reads it back unambiguously,
        // whichever other fields the event grows later.
        events.append(stream, List.of(NewEvent.keyed(stream, EventType.NavStruck,
                CanonicalJson.object()
                        .put("periodId", periodId)
                        .put("strikeNavCents", strikeNav.cents())
                        .put("navPerUnitMicro", navPerUnit.raw())
                        .put("correction", correctionCount)
                        .put("openingFund", snapshots.write(fund)),
                period.policyVersion(), "nav:" + periodId + ":" + correctionCount,
                "nav|" + periodId + "|" + correctionCount)));

        log.info("period={} navStruck strikeNav={} navPerUnit={} correction={}",
                periodId, strikeNav, navPerUnit, correctionCount);
        return periods.require(periodId);
    }

    public DealingPeriodRow require(String periodId) {
        return periods.find(periodId).orElseThrow(() ->
                new SovereignException(SovereignProblem.PERIOD_NOT_FOUND, periodId)
                        .with("periodId", periodId));
    }

    public List<DealingPeriodRow> forFund(String fundId) {
        return periods.findByFund(fundId);
    }

}
