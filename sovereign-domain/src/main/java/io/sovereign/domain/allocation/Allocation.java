package io.sovereign.domain.allocation;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.request.RequestTier;

/**
 * One request's share of capacity, and what became of the rest of it.
 *
 * @param requestId          the request this allocation answers
 * @param investorId         who is redeeming
 * @param requestedUnits     what was asked for
 * @param allocatedUnits     what was filled; cancelled on the register at the dealing date
 * @param payout             {@code floor(allocatedUnits x navPerUnit)}; becomes a fund liability
 * @param remainderUnits     {@code requestedUnits - allocatedUnits}
 * @param disposition        what happened to the remainder
 * @param tier               the tier this request was allocated in
 * @param compulsoryCandidate true when pro-ration left this investor below the minimum holding
 * @param levy               anti-dilution levy withheld from the payout; zero unless the policy
 *                           charges one, in which case the investor is paid {@link #netPayout()}
 */
public record Allocation(
        String requestId,
        String investorId,
        Units requestedUnits,
        Units allocatedUnits,
        Money payout,
        Units remainderUnits,
        RemainderDisposition disposition,
        RequestTier tier,
        boolean compulsoryCandidate,
        Money levy) implements Comparable<Allocation> {

    public Allocation {
        if (allocatedUnits.isGreaterThan(requestedUnits)) {
            throw new IllegalArgumentException(
                    "allocated " + allocatedUnits + " exceeds requested " + requestedUnits
                            + " for request " + requestId);
        }
        if (levy.isGreaterThan(payout)) {
            throw new IllegalArgumentException(
                    "levy " + levy + " exceeds the payout " + payout + " it is withheld from"
                            + " for request " + requestId);
        }
    }

    /**
     * An allocation with no levy, which is every allocation the engine builds before funding has
     * happened. The payout stays gross wherever the conservation identity of §7 is checked, since
     * it is the value of the units cancelled; only the amount instructed to the rail is net.
     */
    public static Allocation of(
            String requestId,
            String investorId,
            Units requestedUnits,
            Units allocatedUnits,
            Money payout,
            Units remainderUnits,
            RemainderDisposition disposition,
            RequestTier tier,
            boolean compulsoryCandidate) {

        return new Allocation(requestId, investorId, requestedUnits, allocatedUnits, payout,
                remainderUnits, disposition, tier, compulsoryCandidate, Money.ZERO);
    }

    /** What the investor is actually paid: the payout less any anti-dilution levy. */
    public Money netPayout() {
        return payout.minus(levy);
    }

    public boolean isUnfilled() {
        return allocatedUnits.isZero();
    }

    public boolean isFullyFilled() {
        return remainderUnits.isZero();
    }

    public Allocation asCompulsoryCandidate() {
        return new Allocation(requestId, investorId, requestedUnits, allocatedUnits, payout,
                remainderUnits, disposition, tier, true, levy);
    }

    /** A copy carrying the levy, applied after funding has revealed what the haircut cost. */
    public Allocation withLevy(Money newLevy) {
        return new Allocation(requestId, investorId, requestedUnits, allocatedUnits, payout,
                remainderUnits, disposition, tier, compulsoryCandidate, newLevy);
    }

    /** Allocations are reported in request-id order, never in intake or hash order. */
    @Override
    public int compareTo(Allocation other) {
        return requestId.compareTo(other.requestId);
    }
}
