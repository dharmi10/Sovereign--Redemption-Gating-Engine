package io.sovereign.domain;

import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.SubscriptionRequest;

import java.time.LocalDate;
import java.util.List;

/**
 * Northbank Private Credit Fund I, as specified in §1 and §5 of the PRD.
 *
 * <p>The numbers here are not illustrative: the worked example in §5 is test T01, and every figure
 * in it — down to the two residual micro-units and the two cents in the rounding account — is
 * asserted against this fixture.
 */
public final class Fixtures {

    public static final LocalDate DEALING_DATE = LocalDate.of(2026, 12, 31);
    public static final String PERIOD_ID = "2026Q4";

    /** $10,000,000.00 fund NAV: $9,000,000 of loan book and $1,000,000 of sleeve. */
    public static final Money ILLIQUID_BOOK = Money.ofDollars(9_000_000);

    private Fixtures() {
    }

    /** Cash $200,000, T-bills $300,000 at 0.5%, liquid loans $500,000 at 3%. */
    public static Sleeve workedExampleSleeve() {
        return Sleeve.of(
                SleevePosition.of(AssetClass.CASH, Money.ofDollars(200_000), Rate.ZERO),
                SleevePosition.of(AssetClass.TBILL, Money.ofDollars(300_000), Rate.ofBasisPoints(50)),
                SleevePosition.of(AssetClass.LIQUID_LOAN, Money.ofDollars(500_000), Rate.ofPercent(3)));
    }

    /**
     * A, B and C are the investors of the worked example; Z holds the balance so that units
     * outstanding come to exactly 1,000,000 and NAV per unit strikes at $10.000000.
     */
    public static Fund workedExampleFund() {
        return Fund.of("northbank-pc-1", ILLIQUID_BOOK, workedExampleSleeve(), List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("B", Units.ofWhole(60_000)),
                Investor.of("C", Units.ofWhole(10_001)),
                Investor.of("Z", Units.ofWhole(829_999))));
    }

    /** A redeems 40,000 units, B redeems 30,000, C redeems all 10,001. Demand 80,001 units. */
    public static List<RedemptionRequest> workedExampleRequests() {
        return List.of(
                RedemptionRequest.of("REQ-A", "A", Units.ofWhole(40_000), 1L),
                RedemptionRequest.of("REQ-B", "B", Units.ofWhole(30_000), 2L),
                RedemptionRequest.of("REQ-C", "C", Units.ofWhole(10_001), 3L).asFullExit());
    }

    public static PeriodInputs workedExample() {
        return workedExample(Policy.defaults());
    }

    public static PeriodInputs workedExample(Policy policy) {
        return PeriodInputs.of(PERIOD_ID, DEALING_DATE, workedExampleFund(),
                workedExampleRequests(), List.of(), policy);
    }

    /** The same fund and policy, with a request book the caller supplies. */
    public static PeriodInputs withRequests(List<RedemptionRequest> requests) {
        return PeriodInputs.of(PERIOD_ID, DEALING_DATE, workedExampleFund(), requests, List.of(), Policy.defaults());
    }

    public static PeriodInputs withRequestsAndSubscriptions(
            List<RedemptionRequest> requests, List<SubscriptionRequest> subscriptions) {
        return PeriodInputs.of(PERIOD_ID, DEALING_DATE, workedExampleFund(), requests, subscriptions, Policy.defaults());
    }

    /**
     * A fund whose sleeve can fund only $300,000 against a $500,000 cap (T04). NAV is still
     * $10,000,000, so the cap and the buffer are unchanged; the whole sleeve is cash, of which the
     * $200,000 buffer is untouchable, leaving $300,000 of capacity.
     */
    public static Fund liquidityConstrainedFund() {
        Sleeve sleeve = Sleeve.of(SleevePosition.of(AssetClass.CASH, Money.ofDollars(500_000), Rate.ZERO));
        return Fund.of("northbank-pc-1", Money.ofDollars(9_500_000), sleeve, List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("B", Units.ofWhole(60_000)),
                Investor.of("C", Units.ofWhole(10_001)),
                Investor.of("Z", Units.ofWhole(829_999))));
    }

    public static PeriodInputs liquidityConstrained(List<RedemptionRequest> requests) {
        return liquidityConstrained(requests, Policy.defaults());
    }

    public static PeriodInputs liquidityConstrained(List<RedemptionRequest> requests, Policy policy) {
        return PeriodInputs.of(PERIOD_ID, DEALING_DATE, liquidityConstrainedFund(),
                requests, List.of(), policy);
    }

    /** The all-cash sleeve of T04 with the worked example's request book. */
    public static PeriodInputs liquidityConstrained(Policy policy) {
        return liquidityConstrained(workedExampleRequests(), policy);
    }
}
