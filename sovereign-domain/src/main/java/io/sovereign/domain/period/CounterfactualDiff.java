package io.sovereign.domain.period;

import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.gate.GateState;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;

import java.util.List;

/**
 * The same period's inputs under two policy versions, compared.
 *
 * <p>This answers the question a fund board actually asks: what if the cap had been 7%? Because the
 * core is event-sourced and the engine is a pure function, the answer costs one extra run against
 * the recorded inputs, and every number in it comes from the engine rather than from an estimate.
 *
 * @param periodId      the period both runs were made on
 * @param baseVersion   the policy version the period actually ran under
 * @param otherVersion  the policy version being asked about
 * @param perInvestor   one row per request, in request-id order
 * @param period        the period-level differences
 */
public record CounterfactualDiff(
        String periodId,
        int baseVersion,
        int otherVersion,
        List<InvestorDiff> perInvestor,
        PeriodDiff period) {

    public CounterfactualDiff {
        perInvestor = List.copyOf(perInvestor);
    }

    /**
     * One request under both policies. Deltas are signed, so a negative payout delta means the
     * counterfactual policy would have paid this investor less.
     */
    public record InvestorDiff(
            String requestId,
            String investorId,
            Units requestedUnits,
            Units baseAllocatedUnits,
            Units otherAllocatedUnits,
            long allocatedUnitsDelta,
            Money basePayout,
            Money otherPayout,
            long payoutDeltaCents,
            Money baseLevy,
            Money otherLevy,
            long levyDeltaCents,
            RemainderDisposition baseDisposition,
            RemainderDisposition otherDisposition) implements Comparable<InvestorDiff> {

        @Override
        public int compareTo(InvestorDiff other) {
            return requestId.compareTo(other.requestId);
        }
    }

    /** What changed about the period as a whole. */
    public record PeriodDiff(
            Money baseCapacity,
            Money otherCapacity,
            long capacityDeltaCents,
            GateState baseGateState,
            GateState otherGateState,
            Rate baseFillFraction,
            Rate otherFillFraction,
            Money baseHaircutCost,
            Money otherHaircutCost,
            long haircutCostDeltaCents,
            Money baseLevyCharged,
            Money otherLevyCharged,
            long levyChargedDeltaCents,
            Rate baseCoverageRatio,
            Rate otherCoverageRatio,
            int baseTradeCount,
            int otherTradeCount) {
    }
}
