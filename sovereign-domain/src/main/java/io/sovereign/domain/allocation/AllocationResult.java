package io.sovereign.domain.allocation;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;

import java.math.BigInteger;
import java.util.List;

/**
 * Everything one pass of allocation produced.
 *
 * <p>The three residual fields are the heart of the conservation invariant (I4). Flooring each
 * payout to the cent discards a sub-cent amount per investor; those discards are summed, the whole
 * cents of the sum are booked to the fund rounding account, and what remains — strictly less than
 * one cent for the whole period — stays in NAV as arithmetic dust. Nothing is lost, and the
 * identity in {@link #conservationHolds()} is exact rather than approximate.
 *
 * @param allocations       one per request, in request-id order
 * @param demandUnits       total units requested
 * @param allocatedUnits    total units filled
 * @param totalPayout       sum of the floored per-investor payouts
 * @param roundingResidual  whole cents booked to the fund rounding account
 * @param subCentDust       what is left over, as a numerator over {@link Units#VALUE_DIVISOR}
 * @param fillFraction      {@code capacity / demand}, floored, for reporting and statements
 */
public record AllocationResult(
        List<Allocation> allocations,
        Units demandUnits,
        Units allocatedUnits,
        Money totalPayout,
        Money roundingResidual,
        BigInteger subCentDust,
        Rate fillFraction) {

    public AllocationResult {
        allocations = List.copyOf(allocations);
    }

    public boolean fullyFilled() {
        return allocatedUnits.microUnits() == demandUnits.microUnits();
    }

    public List<Allocation> filled() {
        return allocations.stream().filter(allocation -> !allocation.isUnfilled()).toList();
    }

    public List<Allocation> carriedForward() {
        return allocations.stream()
                .filter(allocation -> allocation.disposition() == RemainderDisposition.CARRIED_FORWARD)
                .toList();
    }

    public List<String> compulsoryCandidates() {
        return allocations.stream()
                .filter(Allocation::compulsoryCandidate)
                .map(Allocation::investorId)
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * {@code sum(payouts) x divisor + residual x divisor + dust = sum(allocatedUnits x navPerUnit)}.
     * Checked by I4 and by the payout conservation check at period close.
     */
    public boolean conservationHolds(io.sovereign.domain.money.NavPerUnit navPerUnit) {
        BigInteger divisor = BigInteger.valueOf(Units.VALUE_DIVISOR);
        BigInteger accounted = BigInteger.valueOf(totalPayout.cents()).add(BigInteger.valueOf(roundingResidual.cents()))
                .multiply(divisor)
                .add(subCentDust);
        BigInteger exact = BigInteger.ZERO;
        for (Allocation allocation : allocations) {
            exact = exact.add(allocation.allocatedUnits().exactValueNumerator(navPerUnit));
        }
        return accounted.equals(exact);
    }
}
