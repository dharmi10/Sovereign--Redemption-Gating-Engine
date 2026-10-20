package io.sovereign.sim;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;

/**
 * One period of a simulation run, as §8 specifies the output.
 */
public record PeriodReport(
        int period,
        String periodId,
        Money strikeNav,
        NavPerUnit navPerUnit,
        Units demandUnits,
        Units capacityUnits,
        Money capacityAmount,
        Rate fillFraction,
        String gateState,
        String gateSignal,
        Money cash,
        Money tbills,
        Money liquidLoans,
        Money illiquidBook,
        Money haircutCost,
        Money couponInflow,
        Money principalInflow,
        Money subscriptionInflow,
        Money payouts,
        Money levyCharged,
        Money dilutionBorneByRemaining,
        Rate coverageRatio,
        Units queueSize,
        Units unmetDemand,
        String resultDigest) {

    /** The CSV header matching {@link #toCsvRow()}, for charting the trajectory. */
    public static String csvHeader() {
        return String.join(",",
                "period", "periodId", "strikeNavCents", "navPerUnitMicro", "demandUnitsMicro",
                "capacityUnitsMicro", "capacityCents", "fillFractionRaw", "gateState", "gateSignal",
                "cashCents", "tbillCents", "liquidLoanCents", "illiquidBookCents", "haircutCostCents",
                "couponInflowCents", "principalInflowCents", "subscriptionInflowCents", "payoutsCents",
                "levyChargedCents", "dilutionBorneCents",
                "coverageRatioRaw", "queueUnitsMicro", "unmetDemandUnitsMicro");
    }

    public String toCsvRow() {
        return String.join(",",
                Integer.toString(period), periodId,
                Long.toString(strikeNav.cents()), Long.toString(navPerUnit.raw()),
                Long.toString(demandUnits.microUnits()), Long.toString(capacityUnits.microUnits()),
                Long.toString(capacityAmount.cents()), Long.toString(fillFraction.raw()),
                gateState, gateSignal,
                Long.toString(cash.cents()), Long.toString(tbills.cents()),
                Long.toString(liquidLoans.cents()), Long.toString(illiquidBook.cents()),
                Long.toString(haircutCost.cents()), Long.toString(couponInflow.cents()),
                Long.toString(principalInflow.cents()), Long.toString(subscriptionInflow.cents()),
                Long.toString(payouts.cents()),
                Long.toString(levyCharged.cents()), Long.toString(dilutionBorneByRemaining.cents()),
                Long.toString(coverageRatio.raw()),
                Long.toString(queueSize.microUnits()), Long.toString(unmetDemand.microUnits()));
    }
}
