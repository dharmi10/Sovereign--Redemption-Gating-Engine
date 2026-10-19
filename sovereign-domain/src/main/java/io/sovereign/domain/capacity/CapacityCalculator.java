package io.sovereign.domain.capacity;

import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;

/**
 * Implements §5 step 4. Two numbers, then the smaller of them.
 *
 * <p>The cap rounds down and the buffer rounds up, both against the fund: between them they
 * guarantee the fund never commits to pay a cent more than the policy allows, and never funds its
 * way below the buffer.
 */
public final class CapacityCalculator {

    private CapacityCalculator() {
    }

    public static Capacity compute(Money strikeNav, Sleeve sleeve, NavPerUnit navPerUnit, Policy policy) {
        Money capAmount = strikeNav.multiplyFloor(policy.redemptionCap());
        Money buffer = bufferAmount(strikeNav, policy);
        Money fundable = fundable(strikeNav, sleeve, policy);
        Money amount = capAmount.min(fundable);

        // A tie goes to CAP: when the sleeve can fund exactly the cap, the fund is capped, not
        // illiquid, and the gate state that follows should say so.
        Capacity.Constraint limitedBy = fundable.isLessThan(capAmount)
                ? Capacity.Constraint.FUNDABLE
                : Capacity.Constraint.CAP;

        return new Capacity(capAmount, buffer, fundable, amount, amount.toUnitsFloor(navPerUnit), limitedBy);
    }

    /**
     * Cash above the buffer, plus what every non-cash sleeve position would raise after its
     * haircut. If cash is already at or below the buffer, it contributes nothing rather than a
     * negative number (I7): funding may not draw on the buffer under any circumstances.
     */
    public static Money fundable(Money strikeNav, Sleeve sleeve, Policy policy) {
        Money bufferAmount = bufferAmount(strikeNav, policy);
        Money fundable = sleeve.cash().minusOrZero(bufferAmount);

        for (AssetClass assetClass : policy.waterfall()) {
            if (assetClass == AssetClass.CASH) {
                continue;
            }
            Money marketValue = sleeve.marketValueOf(assetClass);
            if (marketValue.isPositive()) {
                fundable = fundable.plus(marketValue.afterHaircutFloor(sleeve.haircutOf(assetClass)));
            }
        }
        return fundable;
    }

    /** The cash that must remain after funding: {@code ceil(cashBuffer x strikeNav)}. */
    public static Money bufferAmount(Money strikeNav, Policy policy) {
        return strikeNav.multiplyCeil(policy.cashBuffer());
    }
}
