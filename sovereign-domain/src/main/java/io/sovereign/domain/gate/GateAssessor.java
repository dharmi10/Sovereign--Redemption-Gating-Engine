package io.sovereign.domain.gate;

import io.sovereign.domain.capacity.Capacity;
import io.sovereign.domain.capacity.CapacityCalculator;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.Policy;

/**
 * Implements §5 step 9. The gate state is a statement about what just happened; the signal is a
 * statement about what the fund can afford next time.
 *
 * <p>The coverage ratio is the number worth arguing about in an interview: private credit is
 * cash-generative, so coupons and principal repayments refill the sleeve every period. Whether a
 * fund gates depends on demand outrunning that refill rate, not on one bad quarter.
 */
public final class GateAssessor {

    private GateAssessor() {
    }

    public static GateAssessment assess(
            Capacity capacity,
            Units demandUnits,
            Fund postPeriodFund,
            Policy policy) {

        GateState state = stateOf(capacity, demandUnits);

        Money nextStrikeNav = postPeriodFund.nav();
        Money nextFundable = CapacityCalculator.fundable(nextStrikeNav, postPeriodFund.sleeve(), policy);
        Money nextCapAmount = nextStrikeNav.multiplyFloor(policy.redemptionCap());
        Rate coverageRatio = coverageRatio(nextFundable, nextCapAmount);

        return new GateAssessment(state, signalOf(coverageRatio, policy), nextFundable, nextCapAmount, coverageRatio);
    }

    static GateState stateOf(Capacity capacity, Units demandUnits) {
        if (!demandUnits.isGreaterThan(capacity.units())) {
            return GateState.OPEN;
        }
        return capacity.limitedByLiquidity() ? GateState.LIMITED_BY_LIQUIDITY : GateState.PRORATED_BY_CAP;
    }

    /**
     * A cap of zero means the fund offers no liquidity at all, so there is nothing to fail to
     * cover; coverage is reported as fully covered rather than as a division by zero.
     */
    static Rate coverageRatio(Money nextFundable, Money nextCapAmount) {
        if (!nextCapAmount.isPositive()) {
            return Rate.ONE;
        }
        return nextFundable.ratioFloor(nextCapAmount);
    }

    static GateSignal signalOf(Rate coverageRatio, Policy policy) {
        if (coverageRatio.isLessThan(policy.coverageGate())) {
            return GateSignal.GATED_NEXT;
        }
        if (coverageRatio.isLessThan(policy.coverageWarn())) {
            return GateSignal.WARN;
        }
        return GateSignal.NONE;
    }
}
