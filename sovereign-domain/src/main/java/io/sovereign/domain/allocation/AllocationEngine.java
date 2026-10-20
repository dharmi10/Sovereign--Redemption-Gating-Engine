package io.sovereign.domain.allocation;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.BelowMinimumAction;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RequestTier;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/**
 * Implements §5 steps 5 to 7: divide capacity among the request book, floor every number in the
 * stated direction, and account for every residual.
 *
 * <p>The engine is a pure function of its arguments. It reads no clock, no random source and no
 * mutable field, and it sorts the request book into tier-then-request-id order before doing any
 * arithmetic, which is what makes allocation invariant to the order requests arrived in (I9).
 */
public final class AllocationEngine {

    private AllocationEngine() {
    }

    /**
     * @param requests      accepted requests; order is irrelevant, the engine sorts them
     * @param capacityUnits what capacity allows, already floored to the micro-unit
     * @param navPerUnit    the struck NAV per unit
     * @param policy        the pinned policy version
     * @param holdings      opening units per investor, for the post-proration minimum check
     */
    public static AllocationResult allocate(
            List<RedemptionRequest> requests,
            Units capacityUnits,
            NavPerUnit navPerUnit,
            Policy policy,
            Map<String, Units> holdings) {

        List<RedemptionRequest> book = requests.stream().sorted().toList();
        Units demand = book.stream().map(RedemptionRequest::requestedUnits).reduce(Units.ZERO, Units::plus);

        Map<String, Units> filledByTier = fillByTier(book, capacityUnits);
        List<Allocation> allocations = toAllocations(book, filledByTier, navPerUnit, policy);
        allocations = applyMinimumHoldingCheck(allocations, policy, navPerUnit, holdings);

        return summarise(allocations, demand, capacityUnits, navPerUnit);
    }

    /**
     * Walks the tiers in priority order, filling each completely before the next receives
     * anything. Whichever tier capacity runs out in is pro-rated within itself; every later tier
     * gets nothing. In {@code PRO_RATA_CANCEL} mode every request is in the same tier, so this
     * reduces to a single pro-ration across the whole book.
     */
    private static Map<String, Units> fillByTier(List<RedemptionRequest> book, Units capacityUnits) {
        SequencedMap<RequestTier, List<RedemptionRequest>> tiers = new LinkedHashMap<>();
        for (RequestTier tier : RequestTier.values()) {
            tiers.put(tier, new ArrayList<>());
        }
        book.forEach(request -> tiers.get(request.tier()).add(request));

        Map<String, Units> filled = new HashMap<>();
        Units remaining = capacityUnits;

        for (List<RedemptionRequest> tier : tiers.values()) {
            if (tier.isEmpty()) {
                continue;
            }
            Units tierDemand = tier.stream().map(RedemptionRequest::requestedUnits).reduce(Units.ZERO, Units::plus);

            if (remaining.isZero()) {
                tier.forEach(request -> filled.put(request.requestId(), Units.ZERO));
                continue;
            }
            if (!tierDemand.isGreaterThan(remaining)) {
                tier.forEach(request -> filled.put(request.requestId(), request.requestedUnits()));
                remaining = remaining.minus(tierDemand);
                continue;
            }
            filled.putAll(proRate(tier, remaining, tierDemand));
            remaining = Units.ZERO;
        }
        return filled;
    }

    /**
     * Pro-rata with largest remainder. Every request is floored to the micro-unit first, then the
     * micro-units capacity still has left are handed out one each to the largest discarded
     * fractions, ties broken by investor id ascending and then request id, so the result is a
     * single total order with no arbitrary choices in it.
     */
    private static Map<String, Units> proRate(List<RedemptionRequest> tier, Units capacity, Units demand) {
        record Share(RedemptionRequest request, Units floored, BigInteger remainder) {
        }

        long numerator = capacity.microUnits();
        long denominator = demand.microUnits();

        List<Share> shares = tier.stream()
                .map(request -> new Share(
                        request,
                        request.requestedUnits().proRataFloor(numerator, denominator),
                        request.requestedUnits().proRataRemainder(numerator, denominator)))
                .toList();

        Units flooredTotal = shares.stream().map(Share::floored).reduce(Units.ZERO, Units::plus);
        long residualMicroUnits = capacity.microUnits() - flooredTotal.microUnits();

        List<Share> byRemainder = shares.stream()
                .sorted(Comparator.comparing(Share::remainder).reversed()
                        .thenComparing(share -> share.request().investorId())
                        .thenComparing(share -> share.request().requestId()))
                .toList();

        Map<String, Units> filled = new HashMap<>();
        shares.forEach(share -> filled.put(share.request().requestId(), share.floored()));

        for (int i = 0; i < residualMicroUnits; i++) {
            Share share = byRemainder.get(i);
            String requestId = share.request().requestId();
            filled.put(requestId, filled.get(requestId).plus(Units.ofMicro(1L)));
        }
        return filled;
    }

    private static List<Allocation> toAllocations(
            List<RedemptionRequest> book,
            Map<String, Units> filled,
            NavPerUnit navPerUnit,
            Policy policy) {

        RemainderDisposition unfilledDisposition = policy.carriesForward()
                ? RemainderDisposition.CARRIED_FORWARD
                : RemainderDisposition.CANCELLED;

        List<Allocation> allocations = new ArrayList<>(book.size());
        for (RedemptionRequest request : book) {
            Units allocated = filled.getOrDefault(request.requestId(), Units.ZERO);
            Units remainder = request.requestedUnits().minus(allocated);
            allocations.add(Allocation.of(
                    request.requestId(),
                    request.investorId(),
                    request.requestedUnits(),
                    allocated,
                    allocated.valueFloor(navPerUnit),
                    remainder,
                    remainder.isZero() ? RemainderDisposition.NONE : unfilledDisposition,
                    request.tier(),
                    false));
        }
        return allocations;
    }

    /**
     * §5 step 6. A pro-rated fill that leaves an investor holding less than the minimum is either
     * flagged for compulsory redemption next period, or — under {@code DEFER_TO_FULL_EXIT} —
     * reversed so the whole request carries forward and the investor exits in one piece later.
     *
     * <p>Reversing an allocation leaves that capacity unused for the period. Redistributing it
     * would require a second allocation pass, and the engine is deliberately single-pass (ADR
     * 0005): an iterative fixed point is both harder to prove and harder to explain to a board.
     */
    private static List<Allocation> applyMinimumHoldingCheck(
            List<Allocation> allocations,
            Policy policy,
            NavPerUnit navPerUnit,
            Map<String, Units> holdings) {

        Map<String, Units> allocatedPerInvestor = new HashMap<>();
        for (Allocation allocation : allocations) {
            allocatedPerInvestor.merge(allocation.investorId(), allocation.allocatedUnits(), Units::plus);
        }

        List<Allocation> adjusted = new ArrayList<>(allocations.size());
        for (Allocation allocation : allocations) {
            if (allocation.isUnfilled() || allocation.isFullyFilled()) {
                adjusted.add(allocation);
                continue;
            }
            Units opening = holdings.getOrDefault(allocation.investorId(), Units.ZERO);
            Units remainingHolding = opening.minusOrZero(allocatedPerInvestor.get(allocation.investorId()));
            boolean belowMinimum = remainingHolding.isPositive()
                    && remainingHolding.valueFloor(navPerUnit).isLessThan(policy.minimumHolding());

            if (!belowMinimum) {
                adjusted.add(allocation);
            } else if (policy.belowMinimumAfterProration() == BelowMinimumAction.FLAG_COMPULSORY) {
                adjusted.add(allocation.asCompulsoryCandidate());
            } else {
                adjusted.add(Allocation.of(
                        allocation.requestId(),
                        allocation.investorId(),
                        allocation.requestedUnits(),
                        Units.ZERO,
                        Money.ZERO,
                        allocation.requestedUnits(),
                        RemainderDisposition.CARRIED_FORWARD,
                        allocation.tier(),
                        false));
            }
        }
        return adjusted;
    }

    private static AllocationResult summarise(
            List<Allocation> allocations,
            Units demand,
            Units capacityUnits,
            NavPerUnit navPerUnit) {

        List<Allocation> sorted = allocations.stream().sorted().toList();

        Units allocated = Units.ZERO;
        Money payouts = Money.ZERO;
        BigInteger exactValue = BigInteger.ZERO;
        for (Allocation allocation : sorted) {
            allocated = allocated.plus(allocation.allocatedUnits());
            payouts = payouts.plus(allocation.payout());
            exactValue = exactValue.add(allocation.allocatedUnits().exactValueNumerator(navPerUnit));
        }

        BigInteger divisor = BigInteger.valueOf(Units.VALUE_DIVISOR);
        BigInteger residualNumerator = exactValue.subtract(BigInteger.valueOf(payouts.cents()).multiply(divisor));
        BigInteger[] centsAndDust = residualNumerator.divideAndRemainder(divisor);

        Rate fillFraction = demand.isZero()
                ? Rate.ONE
                : Rate.ofRaw(Math.min(Rate.SCALE,
                        io.sovereign.domain.money.Rounding.mulDivFloor(
                                capacityUnits.microUnits(), Rate.SCALE, demand.microUnits())));

        return new AllocationResult(
                sorted,
                demand,
                allocated,
                payouts,
                Money.ofCents(centsAndDust[0].longValueExact()),
                centsAndDust[1],
                fillFraction,
                Money.ZERO);
    }
}
