package io.sovereign.domain.funding;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;

/**
 * A sale of a sleeve asset raised to fund redemptions: the trade-flow artefact of a dealing
 * period. The trade id is deterministic, so re-executing the funding step after a crash proposes
 * the same trade rather than a second one.
 *
 * @param tradeId    {@code sha256(periodId | assetClass | "SELL")}, assigned by the caller
 * @param assetClass what was sold
 * @param marketValueSold {@code ceil(needed / (1 - haircut))}; the sale must cover the need
 * @param haircut    the haircut applied
 * @param proceeds   {@code floor(marketValueSold x (1 - haircut))}; what reaches sleeve cash
 */
public record FundingTrade(
        String tradeId,
        AssetClass assetClass,
        Money marketValueSold,
        Rate haircut,
        Money proceeds) implements Comparable<FundingTrade> {

    /** The cost of raising this cash quickly, borne by the investors who stayed. */
    public Money haircutCost() {
        return marketValueSold.minus(proceeds);
    }

    /** Trades are reported in waterfall order, which is asset-class declaration order. */
    @Override
    public int compareTo(FundingTrade other) {
        return Integer.compare(assetClass.ordinal(), other.assetClass.ordinal());
    }
}
