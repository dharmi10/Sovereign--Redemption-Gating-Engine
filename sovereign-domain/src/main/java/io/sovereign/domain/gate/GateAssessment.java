package io.sovereign.domain.gate;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;

/**
 * This period's gate state and next period's outlook.
 *
 * @param state            what the gate did this period
 * @param signal           what it says about next period
 * @param nextFundable     the fundable amount on the post-period fund
 * @param nextCapAmount    next period's cap amount on the post-period fund
 * @param coverageRatio    {@code nextFundable / nextCapAmount}, floored; the headline liquidity number
 */
public record GateAssessment(
        GateState state,
        GateSignal signal,
        Money nextFundable,
        Money nextCapAmount,
        Rate coverageRatio) {

    public boolean gatesNextPeriod() {
        return signal == GateSignal.GATED_NEXT;
    }
}
