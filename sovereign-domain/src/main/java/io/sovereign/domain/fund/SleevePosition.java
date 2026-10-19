package io.sovereign.domain.fund;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;

/**
 * One holding in the liquid sleeve. The haircut lives on the position rather than only in the
 * policy so that a stressed scenario can widen it per position without rewriting the policy.
 */
public record SleevePosition(AssetClass assetClass, Money marketValue, Rate haircut) {

    public SleevePosition {
        if (assetClass == AssetClass.CASH && !haircut.isZero()) {
            throw new IllegalArgumentException("cash cannot carry a haircut, was " + haircut);
        }
    }

    public static SleevePosition of(AssetClass assetClass, Money marketValue, Rate haircut) {
        return new SleevePosition(assetClass, marketValue, haircut);
    }

    /** What this position would raise if the whole of it were sold now. */
    public Money fundableValue() {
        return marketValue.afterHaircutFloor(haircut);
    }

    public SleevePosition withMarketValue(Money newMarketValue) {
        return new SleevePosition(assetClass, newMarketValue, haircut);
    }

    public SleevePosition withHaircut(Rate newHaircut) {
        return new SleevePosition(assetClass, marketValue, newHaircut);
    }
}
