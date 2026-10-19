package io.sovereign.domain.funding;

import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * Implements §5 step 8: raise exactly the period's payouts by walking the policy's waterfall in
 * order, and never touch the cash buffer.
 *
 * <p>Two roundings pull in opposite directions on purpose. The market value to sell is grossed up
 * with a ceiling, so the sale always covers the need; the proceeds are floored, so the fund never
 * books a cent it could not realise. The gap between them is at most a cent per trade and stays in
 * the fund as cash.
 */
public final class FundingWaterfall {

    private FundingWaterfall() {
    }

    /**
     * @param needed      the total of this period's payouts
     * @param strikeNav   the struck fund NAV, which the buffer is a percentage of
     * @param openingSleeve the sleeve before funding
     * @param policy      the pinned policy version
     * @param tradeIdFor  deterministic trade id for an asset class, from the caller's period id
     */
    public static FundingPlan raise(
            Money needed,
            Money strikeNav,
            Sleeve openingSleeve,
            Policy policy,
            BiFunction<AssetClass, Money, String> tradeIdFor) {

        Money bufferAmount = strikeNav.multiplyCeil(policy.cashBuffer());
        Money availableCash = openingSleeve.cash().minusOrZero(bufferAmount);

        Money cashDrawn = availableCash.min(needed);
        Money outstanding = needed.minus(cashDrawn);

        List<FundingTrade> trades = new ArrayList<>();
        Money proceeds = Money.ZERO;
        Money haircutCost = Money.ZERO;
        Sleeve sleeve = openingSleeve;

        for (AssetClass assetClass : policy.waterfall()) {
            if (assetClass == AssetClass.CASH || !outstanding.isPositive()) {
                continue;
            }
            Money marketValue = openingSleeve.marketValueOf(assetClass);
            if (!marketValue.isPositive()) {
                continue;
            }
            Rate haircut = openingSleeve.haircutOf(assetClass);
            Money wholePositionRaises = marketValue.afterHaircutFloor(haircut);

            // Either the whole position goes, or just enough of it, grossed up for the haircut.
            Money sellValue = wholePositionRaises.isLessThan(outstanding)
                    ? marketValue
                    : outstanding.grossUpForHaircutCeil(haircut).min(marketValue);
            Money tradeProceeds = sellValue.afterHaircutFloor(haircut);

            FundingTrade trade = new FundingTrade(
                    tradeIdFor.apply(assetClass, sellValue), assetClass, sellValue, haircut, tradeProceeds);
            trades.add(trade);

            proceeds = proceeds.plus(tradeProceeds);
            haircutCost = haircutCost.plus(trade.haircutCost());
            sleeve = sleeve.withPosition(assetClass, marketValue.minus(sellValue));
            outstanding = outstanding.minusOrZero(tradeProceeds);
        }

        if (outstanding.isPositive()) {
            throw new IllegalStateException(
                    "the waterfall could not raise " + needed + "; " + outstanding
                            + " short. Capacity should have prevented this.");
        }

        Money raised = cashDrawn.plus(proceeds);
        Money excessProceeds = raised.minusOrZero(needed);

        // Proceeds land in sleeve cash and the payouts leave it, so the net movement is the
        // difference. Expressed this way the buffer is provably untouched whenever a sale happened.
        Sleeve closingSleeve = sleeve.withPosition(
                AssetClass.CASH, openingSleeve.cash().plus(proceeds).minus(needed));

        return new FundingPlan(trades, cashDrawn, proceeds, haircutCost, closingSleeve, excessProceeds);
    }
}
