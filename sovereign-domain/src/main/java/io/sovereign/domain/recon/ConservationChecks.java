package io.sovereign.domain.recon;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.SubscriptionIssuance;
import io.sovereign.domain.policy.AssetClass;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The arithmetic half of the §7 reconciliation table: the checks that need only the period result
 * and the opening fund, with a tolerance of zero.
 *
 * <p>The external checks — register against the transfer agent, cash ledger against the payment
 * rail, projection rebuild — need state outside the domain and live in the application module.
 * These do not, so they run in a unit test with no database in sight.
 *
 * <p>A failure here blocks the period from reaching {@code CLOSED}. That is the point: a fund that
 * cannot prove its units and cash balance has no business declaring a period final.
 */
public final class ConservationChecks {

    public static final String UNIT_CONSERVATION_FUND = "unitConservationFund";
    public static final String UNIT_CONSERVATION_INVESTOR = "unitConservationInvestor";
    public static final String CASH_CONSERVATION = "cashConservation";
    public static final String PAYOUT_CONSERVATION = "payoutConservation";
    public static final String CAPACITY_RESPECTED = "capacityRespected";
    public static final String NO_NEGATIVE_BALANCES = "noNegativeBalances";
    public static final String BUFFER_RESPECTED = "bufferRespected";

    private ConservationChecks() {
    }

    /** Every check in order; all must pass before a period may close. */
    public static List<CheckResult> runAll(Fund openingFund, PeriodResult result) {
        List<CheckResult> checks = new ArrayList<>();
        checks.add(unitConservationFund(openingFund, result));
        checks.add(unitConservationInvestor(openingFund, result));
        checks.add(cashConservation(openingFund, result));
        checks.add(payoutConservation(result));
        checks.add(capacityRespected(result));
        checks.add(noNegativeBalances(result));
        checks.add(bufferRespected(result));
        return List.copyOf(checks);
    }

    public static boolean allPassed(List<CheckResult> checks) {
        return checks.stream().allMatch(CheckResult::passed);
    }

    /** opening units + issued - redeemed = closing units. */
    static CheckResult unitConservationFund(Fund openingFund, PeriodResult result) {
        long expected = openingFund.unitsOutstanding().microUnits()
                + result.unitsIssued().microUnits()
                - result.unitsRedeemed().microUnits();
        return CheckResult.of(UNIT_CONSERVATION_FUND,
                expected, result.closingFund().unitsOutstanding().microUnits(), "micro-units");
    }

    /** The same identity per investor, plus the sum of holdings against units outstanding. */
    static CheckResult unitConservationInvestor(Fund openingFund, PeriodResult result) {
        Map<String, Long> movement = new HashMap<>();
        for (Allocation allocation : result.allocation().allocations()) {
            movement.merge(allocation.investorId(), -allocation.allocatedUnits().microUnits(), Long::sum);
        }
        for (SubscriptionIssuance issuance : result.subscriptions()) {
            movement.merge(issuance.investorId(), issuance.unitsIssued().microUnits(), Long::sum);
        }

        for (Investor closing : result.closingFund().investorsInIdOrder()) {
            long opening = openingFund.holdingOf(closing.id()).microUnits();
            long expected = opening + movement.getOrDefault(closing.id(), 0L);
            if (expected != closing.holding().microUnits()) {
                return CheckResult.fail(UNIT_CONSERVATION_INVESTOR,
                        Long.toString(expected), Long.toString(closing.holding().microUnits()),
                        "investor " + closing.id() + " holding does not reconcile");
            }
        }

        return CheckResult.of(UNIT_CONSERVATION_INVESTOR,
                result.closingFund().unitsOutstanding().microUnits(),
                result.closingFund().sumOfHoldings().microUnits(), "micro-units");
    }

    /**
     * opening cash + subscriptions + sale proceeds - payouts settled = closing cash.
     *
     * <p>The payout here is net of any anti-dilution levy, because the levy never left the fund:
     * the waterfall raised the gross amount and the levy stayed behind as cash.
     */
    static CheckResult cashConservation(Fund openingFund, PeriodResult result) {
        long expected = openingFund.sleeve().cash().cents()
                + result.subscriptionCash().cents()
                + result.funding().proceeds().cents()
                - result.allocation().totalNetPayout().cents();
        return CheckResult.of(CASH_CONSERVATION,
                expected, result.closingFund().sleeve().marketValueOf(AssetClass.CASH).cents(), "cents");
    }

    /** Payouts plus the rounding residual plus the sub-cent dust equal the exact allocated value. */
    static CheckResult payoutConservation(PeriodResult result) {
        if (result.allocation().conservationHolds(result.navPerUnit())) {
            return CheckResult.pass(PAYOUT_CONSERVATION);
        }
        BigInteger exact = BigInteger.ZERO;
        for (Allocation allocation : result.allocation().allocations()) {
            exact = exact.add(allocation.allocatedUnits().exactValueNumerator(result.navPerUnit()));
        }
        return CheckResult.fail(PAYOUT_CONSERVATION,
                exact.toString(),
                BigInteger.valueOf(result.allocation().totalPayout().cents())
                        .add(BigInteger.valueOf(result.allocation().roundingResidual().cents()))
                        .multiply(BigInteger.valueOf(Units.VALUE_DIVISOR))
                        .add(result.allocation().subCentDust()).toString(),
                "payouts plus residual do not equal the exact value of allocated units");
    }

    /** The value of everything allocated is within the capacity struck before allocation. */
    static CheckResult capacityRespected(PeriodResult result) {
        BigInteger allocatedValue = result.allocation().allocatedUnits()
                .exactValueNumerator(result.navPerUnit());
        BigInteger capacityValue = BigInteger.valueOf(result.capacity().amount().cents())
                .multiply(BigInteger.valueOf(Units.VALUE_DIVISOR));
        if (allocatedValue.compareTo(capacityValue) <= 0) {
            return CheckResult.pass(CAPACITY_RESPECTED);
        }
        return CheckResult.fail(CAPACITY_RESPECTED, capacityValue.toString(), allocatedValue.toString(),
                "allocated value exceeds the capacity struck before allocation");
    }

    static CheckResult noNegativeBalances(PeriodResult result) {
        for (Investor investor : result.closingFund().investorsInIdOrder()) {
            if (investor.holding().microUnits() < 0) {
                return CheckResult.fail(NO_NEGATIVE_BALANCES, "0",
                        Long.toString(investor.holding().microUnits()),
                        "investor " + investor.id() + " holds a negative position");
            }
        }
        for (AssetClass assetClass : AssetClass.values()) {
            Money value = result.closingFund().sleeve().marketValueOf(assetClass);
            if (value.cents() < 0) {
                return CheckResult.fail(NO_NEGATIVE_BALANCES, "0", Long.toString(value.cents()),
                        assetClass + " closed negative");
            }
        }
        return CheckResult.pass(NO_NEGATIVE_BALANCES);
    }

    /**
     * Cash closes at or above the buffer, unless it opened below it, in which case funding must not
     * have reduced it further. The buffer amount is carried on the capacity the period was struck
     * with, so this check needs no access to the policy.
     */
    static CheckResult bufferRespected(PeriodResult result) {
        Money buffer = result.capacity().bufferAmount();
        Money closingCash = result.closingFund().sleeve().marketValueOf(AssetClass.CASH);
        if (!closingCash.isLessThan(buffer) || result.funding().cashDrawn().isZero()) {
            return CheckResult.pass(BUFFER_RESPECTED);
        }
        return CheckResult.fail(BUFFER_RESPECTED, Long.toString(buffer.cents()),
                Long.toString(closingCash.cents()), "funding drew cash below the buffer");
    }
}
