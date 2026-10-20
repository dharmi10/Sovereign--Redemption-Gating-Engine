package io.sovereign.domain.dilution;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Rounding;
import io.sovereign.domain.money.Units;

/**
 * The cost of funding this period's redemptions, and who paid it.
 *
 * <p>This is the real fairness problem of a semi-liquid fund, and it is usually left unstated. The
 * haircut paid to raise cash quickly is not borne by the investors who redeemed — they were paid
 * at the struck NAV, which was set before the sale. It is borne by the investors who stayed, as a
 * permanent reduction in NAV per unit.
 *
 * <p>Unless the policy charges the anti-dilution levy of §2, in which case {@code levyCharged} was
 * withheld from the redeemers' payments and {@code costBorneByRemainingInvestors} is what is left
 * for everyone else. With a levy at 100% the remaining investors bear nothing, which is the whole
 * argument for having one.
 *
 * @param haircutCost        total cost of selling sleeve assets to fund the payouts
 * @param levyCharged        the part of that cost recharged to the redeemers
 * @param costBorneByRemainingInvestors {@code haircutCost - levyCharged}
 * @param redemptionsPaid    total payouts funded, gross of the levy
 * @param costAsShareOfPaid  {@code haircutCost / redemptionsPaid}, floored
 * @param navPerUnitBefore   NAV per unit at the strike
 * @param navPerUnitAfter    NAV per unit on the post-period fund
 * @param navPerUnitImpact   the borne cost spread over the remaining units, in micro-dollars
 * @param remainingUnits     units outstanding after the period, which bore the cost
 */
public record DilutionReport(
        Money haircutCost,
        Money levyCharged,
        Money costBorneByRemainingInvestors,
        Money redemptionsPaid,
        Rate costAsShareOfPaid,
        NavPerUnit navPerUnitBefore,
        NavPerUnit navPerUnitAfter,
        long navPerUnitImpact,
        Units remainingUnits) {

    public static DilutionReport of(
            Money haircutCost,
            Money levyCharged,
            Money redemptionsPaid,
            NavPerUnit navPerUnitBefore,
            NavPerUnit navPerUnitAfter,
            Units remainingUnits) {

        Rate share = redemptionsPaid.isPositive()
                ? haircutCost.ratioFloor(redemptionsPaid)
                : Rate.ZERO;

        Money borne = haircutCost.minusOrZero(levyCharged);

        // The per-unit cost attributable to the haircut, as distinct from any change in marks:
        // whatever the levy did not recover, spread over the units that remain.
        long impact = remainingUnits.isPositive()
                ? Rounding.mulDivFloor(borne.cents(), Units.VALUE_DIVISOR, remainingUnits.microUnits())
                : 0L;

        return new DilutionReport(haircutCost, levyCharged, borne, redemptionsPaid, share,
                navPerUnitBefore, navPerUnitAfter, impact, remainingUnits);
    }

    /** True when the policy recharged the whole realised cost to the redeemers. */
    public boolean fullyRecovered() {
        return haircutCost.isPositive() && !costBorneByRemainingInvestors.isPositive();
    }

    /** The per-unit cost rendered as a decimal, e.g. {@code 0.007929}. */
    public String navPerUnitImpactString() {
        return navPerUnitImpact / NavPerUnit.SCALE + "."
                + String.format("%06d", navPerUnitImpact % NavPerUnit.SCALE);
    }
}
