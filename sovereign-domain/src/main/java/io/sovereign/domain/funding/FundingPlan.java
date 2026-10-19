package io.sovereign.domain.funding;

import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.money.Money;

import java.util.List;

/**
 * How the fund raises the period's payouts, and what the sleeve looks like afterwards.
 *
 * @param trades          sales in waterfall order; empty when cash above the buffer covered it all
 * @param cashDrawn       cash taken from the sleeve without selling anything
 * @param proceeds        total sale proceeds reaching sleeve cash
 * @param haircutCost     total cost of selling quickly: the dilution borne by remaining investors
 * @param closingSleeve   the sleeve after the sales settle and the payouts leave
 * @param excessProceeds  proceeds above the amount needed, which stay in the fund as cash
 */
public record FundingPlan(
        List<FundingTrade> trades,
        Money cashDrawn,
        Money proceeds,
        Money haircutCost,
        Sleeve closingSleeve,
        Money excessProceeds) {

    public FundingPlan {
        trades = List.copyOf(trades);
    }

    /** Total cash raised for the payouts, from drawn cash and from sales. */
    public Money raised() {
        return cashDrawn.plus(proceeds);
    }
}
