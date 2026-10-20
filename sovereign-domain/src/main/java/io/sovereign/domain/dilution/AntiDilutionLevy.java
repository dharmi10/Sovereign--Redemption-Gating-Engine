package io.sovereign.domain.dilution;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rounding;
import io.sovereign.domain.policy.Policy;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The optional policy of §2 that charges redeemers for the liquidity they consumed.
 *
 * <p>{@link DilutionReport} shows that the haircut paid to raise redemption cash falls on the
 * investors who stayed: redeemers were paid at a NAV struck before the sale, so the realised cost
 * lands in the NAV per unit of everyone still in the fund. A levy answers that by recharging some
 * or all of the cost to the investors who caused it, pro rata to what each was paid.
 *
 * <p>It is deliberately applied <em>after</em> funding rather than before. Levying first would
 * reduce the cash the waterfall has to raise, which would reduce the haircut, which would reduce
 * the levy — a fixed point, and ADR 0005 commits the engine to a single pass with no iteration.
 * Funding the gross payout and then charging the levy keeps the arithmetic one-directional: the
 * levy is withheld from the payment and stays in the fund as cash, so the fund over-raised by
 * exactly the levy and the buffer is never at risk.
 *
 * <p>Every rounding step follows §4. The target is floored, so the fund never recharges more than
 * it actually realised in cost; the per-investor split is floored and the leftover cents are
 * distributed by largest remainder with a request-id tie-break, the same rule the allocation uses,
 * so the charges sum exactly to the amount levied.
 */
public final class AntiDilutionLevy {

    private AntiDilutionLevy() {
    }

    /**
     * @param allocations the allocations, each carrying the levy withheld from its payout
     * @param totalLevy   the sum of those levies, retained by the fund as cash
     */
    public record Charge(List<Allocation> allocations, Money totalLevy) {

        public Charge {
            allocations = List.copyOf(allocations);
        }

        public static Charge none(List<Allocation> allocations) {
            return new Charge(allocations, Money.ZERO);
        }
    }

    /**
     * @param allocations  this period's allocations, in request-id order
     * @param totalPayout  the gross payout the waterfall was asked to raise
     * @param haircutCost  what raising it actually cost
     * @param policy       the pinned policy version
     */
    public static Charge charge(
            List<Allocation> allocations,
            Money totalPayout,
            Money haircutCost,
            Policy policy) {

        if (!policy.chargesAntiDilutionLevy() || !haircutCost.isPositive() || !totalPayout.isPositive()) {
            return Charge.none(allocations);
        }

        Money target = haircutCost.multiplyFloor(policy.antiDilutionLevy());
        if (!target.isPositive()) {
            return Charge.none(allocations);
        }

        // Floor each share, remember the fraction each investor lost to that floor.
        List<Share> shares = new ArrayList<>(allocations.size());
        long distributed = 0L;
        for (Allocation allocation : allocations) {
            if (!allocation.payout().isPositive()) {
                shares.add(new Share(allocation, 0L, BigInteger.ZERO));
                continue;
            }
            long floored = Rounding.mulDivFloor(
                    target.cents(), allocation.payout().cents(), totalPayout.cents());
            BigInteger remainder = Rounding.mulDivRemainder(
                    target.cents(), allocation.payout().cents(), totalPayout.cents());
            shares.add(new Share(allocation, floored, remainder));
            distributed += floored;
        }

        // Largest remainder first, ties broken by request id ascending, exactly as §4 requires.
        List<Share> byRemainder = new ArrayList<>(shares);
        byRemainder.sort(Comparator
                .comparing(Share::remainder).reversed()
                .thenComparing(share -> share.allocation().requestId()));

        long leftover = target.cents() - distributed;
        for (Share share : byRemainder) {
            if (leftover <= 0) {
                break;
            }
            if (!share.allocation().payout().isPositive()) {
                continue;
            }
            share.cents++;
            leftover--;
        }

        List<Allocation> charged = new ArrayList<>(allocations.size());
        Money total = Money.ZERO;
        for (Share share : shares) {
            // A levy can never exceed the payment it is withheld from, whatever the policy says.
            Money levy = Money.ofCents(share.cents).min(share.allocation().payout());
            charged.add(share.allocation().withLevy(levy));
            total = total.plus(levy);
        }

        return new Charge(charged, total);
    }

    /** Mutable only while the leftover cents are being handed out. */
    private static final class Share {
        private final Allocation allocation;
        private long cents;
        private final BigInteger remainder;

        private Share(Allocation allocation, long cents, BigInteger remainder) {
            this.allocation = allocation;
            this.cents = cents;
            this.remainder = remainder;
        }

        private Allocation allocation() {
            return allocation;
        }

        private BigInteger remainder() {
            return remainder;
        }
    }
}
