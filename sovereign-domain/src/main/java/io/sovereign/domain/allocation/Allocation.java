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
        boolean compulsoryCandidate) implements Comparable<Allocation> {

    public Allocation {
        if (allocatedUnits.isGreaterThan(requestedUnits)) {
            throw new IllegalArgumentException(
                    "allocated " + allocatedUnits + " exceeds requested " + requestedUnits
                            + " for request " + requestId);
        }
    }

    public boolean isUnfilled() {
        return allocatedUnits.isZero();
    }

    public boolean isFullyFilled() {
        return remainderUnits.isZero();
    }

    public Allocation asCompulsoryCandidate() {
        return new Allocation(requestId, investorId, requestedUnits, allocatedUnits, payout,
                remainderUnits, disposition, tier, true);
    }

    /** Allocations are reported in request-id order, never in intake or hash order. */
    @Override
    public int compareTo(Allocation other) {
        return requestId.compareTo(other.requestId);
    }
}
