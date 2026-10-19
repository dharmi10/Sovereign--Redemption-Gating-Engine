package io.sovereign.domain.request;

import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.Policy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Validates redemption requests in the order of §5 step 1, reserving units as it accepts them so
 * that two pending requests cannot between them exceed one holding (T13).
 *
 * <p>Intake is stateful across a period, so a single instance is used for one period's window and
 * then discarded. It is deliberately not thread-safe: the command handler serialises writes to a
 * period through the event store's optimistic concurrency check.
 */
public final class RedemptionIntake {

    private final Fund fund;
    private final Policy policy;
    private final NavPerUnit minimumHoldingNav;
    private final Map<String, Units> reserved = new HashMap<>();

    /**
     * @param minimumHoldingNav the NAV per unit the minimum holding is measured at. Before the NAV
     *                          is struck this is the last known NAV per unit; §5 measures the
     *                          minimum "at the struck NAV", and intake happens before the strike,
     *                          so the check at intake necessarily uses the indicative NAV and is
     *                          re-applied after pro-ration against the struck one.
     */
    public RedemptionIntake(Fund fund, Policy policy, NavPerUnit minimumHoldingNav) {
        this.fund = fund;
        this.policy = policy;
        this.minimumHoldingNav = minimumHoldingNav;
    }

    /** Validates one request and, if accepted, reserves its units against the holding. */
    public IntakeDecision submit(RedemptionRequest request) {
        if (!fund.hasInvestor(request.investorId())) {
            return IntakeDecision.reject(request, RejectReason.UNKNOWN_INVESTOR);
        }

        Units holding = fund.holdingOf(request.investorId());
        Units alreadyReserved = reserved.getOrDefault(request.investorId(), Units.ZERO);
        Units available = holding.minusOrZero(alreadyReserved);

        if (request.requestedUnits().isGreaterThan(available)) {
            return IntakeDecision.reject(request, RejectReason.INSUFFICIENT_UNITS);
        }

        Units remainingAfter = available.minus(request.requestedUnits());
        // Reservations are cumulative, so a zero remainder means this request, together with any
        // already pending, redeems the whole holding: a full exit, which the minimum never blocks.
        boolean fullExit = remainingAfter.isZero();
        if (!fullExit && leavesLessThanMinimum(remainingAfter)) {
            return IntakeDecision.reject(request, RejectReason.MIN_HOLDING);
        }

        reserved.put(request.investorId(), alreadyReserved.plus(request.requestedUnits()));
        return IntakeDecision.accept(fullExit ? request.asFullExit() : request);
    }

    /** Submits a whole book in one call, preserving the order in which requests arrived. */
    public List<IntakeDecision> submitAll(List<RedemptionRequest> requests) {
        List<IntakeDecision> decisions = new ArrayList<>(requests.size());
        for (RedemptionRequest request : requests) {
            decisions.add(submit(request));
        }
        return List.copyOf(decisions);
    }

    /** Units reserved so far for one investor, which a later request must respect. */
    public Units reservedFor(String investorId) {
        return reserved.getOrDefault(investorId, Units.ZERO);
    }

    /**
     * A remaining holding of exactly zero is a full exit and always allowed; anything strictly
     * between zero and the minimum is refused with {@code MIN_HOLDING}.
     */
    private boolean leavesLessThanMinimum(Units remaining) {
        if (remaining.isZero()) {
            return false;
        }
        Money remainingValue = remaining.valueFloor(minimumHoldingNav);
        return remainingValue.isLessThan(policy.minimumHolding());
    }
}
