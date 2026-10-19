package io.sovereign.domain.request;

import io.sovereign.domain.money.Units;

/**
 * A request to sell units back to the fund. Always expressed in units, never in cash, because
 * under forward pricing the NAV the request will deal at is not known when it is submitted.
 *
 * @param requestId       the engine's id for this request, derived from the client request id
 * @param clientRequestId the caller's idempotency key; the same key must return the same result
 * @param investorId      who is redeeming
 * @param requestedUnits  how many units, at submission
 * @param receivedSequence intake order within the period; used only for reporting, never for
 *                        allocation, because allocation must be invariant to request order (I9)
 * @param tier            priority tier, which matters only in carry-forward mode
 * @param fullExit        true when the investor asked to redeem their whole holding, which is
 *                        always permitted regardless of the minimum holding
 */
public record RedemptionRequest(
        String requestId,
        String clientRequestId,
        String investorId,
        Units requestedUnits,
        long receivedSequence,
        RequestTier tier,
        boolean fullExit) implements Comparable<RedemptionRequest> {

    public RedemptionRequest {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("request id may not be blank");
        }
        if (investorId == null || investorId.isBlank()) {
            throw new IllegalArgumentException("investor id may not be blank");
        }
        if (!requestedUnits.isPositive()) {
            throw new IllegalArgumentException("a redemption must request more than zero units");
        }
    }

    public static RedemptionRequest of(String requestId, String investorId, Units requestedUnits) {
        return new RedemptionRequest(requestId, requestId, investorId, requestedUnits, 0L, RequestTier.NEW, false);
    }

    public static RedemptionRequest of(String requestId, String investorId, Units requestedUnits, long sequence) {
        return new RedemptionRequest(requestId, requestId, investorId, requestedUnits, sequence, RequestTier.NEW, false);
    }

    public RedemptionRequest asFullExit() {
        return new RedemptionRequest(requestId, clientRequestId, investorId, requestedUnits, receivedSequence, tier, true);
    }

    public RedemptionRequest inTier(RequestTier newTier) {
        return new RedemptionRequest(requestId, clientRequestId, investorId, requestedUnits, receivedSequence, newTier, fullExit);
    }

    public RedemptionRequest withRequestedUnits(Units newUnits) {
        return new RedemptionRequest(requestId, clientRequestId, investorId, newUnits, receivedSequence, tier, fullExit);
    }

    /**
     * The canonical ordering of a request book: tier first, then request id. Deliberately not
     * intake sequence, so that shuffling arrivals within a tier cannot change any allocation.
     */
    @Override
    public int compareTo(RedemptionRequest other) {
        int byTier = Integer.compare(tier.ordinal(), other.tier.ordinal());
        return byTier != 0 ? byTier : requestId.compareTo(other.requestId);
    }
}
