package io.sovereign.domain.statement;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.Policy;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds a per-investor statement from a period result. Pure derivation: a statement adds no
 * information, it only selects and explains.
 */
public final class Statements {

    private Statements() {
    }

    public static AllocationStatement forInvestor(PeriodResult result, String investorId, Policy policy) {
        List<Allocation> lines = result.allocationsFor(investorId);

        Units requested = lines.stream().map(Allocation::requestedUnits).reduce(Units.ZERO, Units::plus);
        Units allocated = lines.stream().map(Allocation::allocatedUnits).reduce(Units.ZERO, Units::plus);
        Money payout = lines.stream().map(Allocation::payout).reduce(Money.ZERO, Money::plus);
        Money levy = lines.stream().map(Allocation::levy).reduce(Money.ZERO, Money::plus);
        Units remainder = lines.stream().map(Allocation::remainderUnits).reduce(Units.ZERO, Units::plus);

        RemainderDisposition disposition = lines.stream()
                .map(Allocation::disposition)
                .filter(value -> value != RemainderDisposition.NONE)
                .findFirst()
                .orElse(RemainderDisposition.NONE);

        boolean compulsory = lines.stream().anyMatch(Allocation::compulsoryCandidate);
        Units closingHolding = result.closingFund().holdingOf(investorId);

        List<String> notes = new ArrayList<>();
        if (result.gate().gatesNextPeriod()) {
            notes.add("The fund has reported that next period's redemptions may be limited by available "
                    + "liquidity; the gate is under board review.");
        }

        return new AllocationStatement(
                result.periodId(),
                investorId,
                result.navPerUnit(),
                requested,
                allocated,
                payout,
                levy,
                payout.minus(levy),
                remainder,
                disposition,
                result.allocation().demandUnits(),
                result.capacity().units(),
                policy.redemptionCap(),
                result.allocation().fillFraction(),
                result.gate().state(),
                closingHolding,
                closingHolding.valueFloor(result.navPerUnit()),
                compulsory,
                notes);
    }

    /** Statements for every investor who had a request this period, in investor-id order. */
    public static List<AllocationStatement> forPeriod(PeriodResult result, Policy policy) {
        return result.allocation().allocations().stream()
                .map(Allocation::investorId)
                .distinct()
                .sorted()
                .map(investorId -> forInvestor(result, investorId, policy))
                .toList();
    }
}
