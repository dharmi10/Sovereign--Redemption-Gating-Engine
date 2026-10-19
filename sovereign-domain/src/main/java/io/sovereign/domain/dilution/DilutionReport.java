package io.sovereign.domain.dilution;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;

/**
 * The cost of funding this period's redemptions, and who paid it.
 *
 * <p>This is the real fairness problem of a semi-liquid fund, and it is usually left unstated. The
 * haircut paid to raise cash quickly is not borne by the investors who redeemed — they were paid
 * at the struck NAV, which was set before the sale. It is borne by the investors who stayed, as a
 * permanent reduction in NAV per unit.
 *
 * @param haircutCost        total cost of selling sleeve assets to fund the payouts
 * @param redemptionsPaid    total payouts funded
 * @param costAsShareOfPaid  {@code haircutCost / redemptionsPaid}, floored
 * @param navPerUnitBefore   NAV per unit at the strike
 * @param navPerUnitAfter    NAV per unit on the post-period fund
 * @param navPerUnitImpact   how much of the drop is attributable to the haircut, in micro-dollars
 * @param remainingUnits     units outstanding after the period, which bore the cost
 */
public record DilutionReport(
        Money haircutCost,
        Money redemptionsPaid,
        Rate costAsShareOfPaid,
        NavPerUnit navPerUnitBefore,
        NavPerUnit navPerUnitAfter,
        long navPerUnitImpact,
        Units remainingUnits) {

    public static DilutionReport of(
            Money haircutCost,
            Money redemptionsPaid,
            NavPerUnit navPerUnitBefore,
            NavPerUnit navPerUnitAfter,
            Units remainingUnits) {

        Rate share = redemptionsPaid.isPositive()
                ? haircutCost.ratioFloor(redemptionsPaid)
                : Rate.ZERO;

        // The per-unit cost attributable to the haircut, as distinct from any change in marks:
        // the whole cost spread over the units that remain.
        long impact = remainingUnits.isPositive()
                ? io.sovereign.domain.money.Rounding.mulDivFloor(
                        haircutCost.cents(), Units.VALUE_DIVISOR, remainingUnits.microUnits())
                : 0L;

        return new DilutionReport(haircutCost, redemptionsPaid, share,
                navPerUnitBefore, navPerUnitAfter, impact, remainingUnits);
    }

    /** The per-unit cost rendered as a decimal, e.g. {@code 0.007929}. */
    public String navPerUnitImpactString() {
        return navPerUnitImpact / NavPerUnit.SCALE + "."
                + String.format("%06d", navPerUnitImpact % NavPerUnit.SCALE);
    }
}
