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
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;

import java.util.ArrayList;
import java.util.List;

/**
 * A generated dealing period: a fund, a policy and a request book that are consistent with each
 * other, so that a property failure is always a bug in the engine rather than in the fixture.
 *
 * <p>Built from a plain list of integers rather than from jqwik's combinators so the same shape can
 * be reused by example tests, and so a shrunk counterexample is readable.
 */
public record RequestBooks(PeriodInputs inputs) {

    /**
     * @param holdingsInWholeUnits one holding per investor, in whole units
     * @param requestPermille      per investor, the share of their holding they request, in parts
     *                             per thousand; zero means they submit no request
     * @param capBasisPoints       the redemption cap
     * @param bufferBasisPoints    the cash buffer
     * @param cashShareOfSleeve    how much of the sleeve is cash, in parts per thousand
     * @param carryForward         the fairness mode
     */
    public static RequestBooks of(
            List<Integer> holdingsInWholeUnits,
            List<Integer> requestPermille,
            int capBasisPoints,
            int bufferBasisPoints,
            int cashShareOfSleeve,
            boolean carryForward) {

        List<Investor> investors = new ArrayList<>();
        for (int i = 0; i < holdingsInWholeUnits.size(); i++) {
            investors.add(Investor.of(investorId(i), Units.ofWhole(holdingsInWholeUnits.get(i))));
        }

        // A sleeve of roughly 15% of NAV, as §1 describes, split between cash and the two
        // marketable classes. Exact proportions do not matter to the invariants; what matters is
        // that they vary.
        long totalUnits = holdingsInWholeUnits.stream().mapToLong(Integer::longValue).sum();
        Money nav = Money.ofDollars(totalUnits * 10L);
        Money sleeveTotal = Money.ofCents(nav.cents() * 15L / 100L);
        Money cash = Money.ofCents(sleeveTotal.cents() * cashShareOfSleeve / 1000L);
        Money remainder = sleeveTotal.minus(cash);
        Money tbills = Money.ofCents(remainder.cents() / 2L);
        Money loans = remainder.minus(tbills);

        Sleeve sleeve = Sleeve.of(
                SleevePosition.of(AssetClass.CASH, cash, Rate.ZERO),
                SleevePosition.of(AssetClass.TBILL, tbills, Rate.ofBasisPoints(50)),
                SleevePosition.of(AssetClass.LIQUID_LOAN, loans, Rate.ofPercent(3)));

        Fund fund = Fund.of("generated", nav.minus(sleeveTotal), sleeve, investors);

        List<RedemptionRequest> requests = new ArrayList<>();
        for (int i = 0; i < holdingsInWholeUnits.size(); i++) {
            int permille = requestPermille.get(i % requestPermille.size());
            if (permille <= 0) {
                continue;
            }
            Units holding = investors.get(i).holding();
            Units requested = Units.ofMicro(Math.max(1L, holding.microUnits() * Math.min(permille, 1000) / 1000L));
            RedemptionRequest request = RedemptionRequest.of("REQ-" + investorId(i), investorId(i), requested, i);
            requests.add(requested.equals(holding) ? request.asFullExit() : request);
        }

        Policy policy = Policy.builder(1)
                .redemptionCap(Rate.ofBasisPoints(capBasisPoints))
                .cashBuffer(Rate.ofBasisPoints(bufferBasisPoints))
                .fairnessMode(carryForward ? FairnessMode.PRO_RATA_CARRY_FORWARD : FairnessMode.PRO_RATA_CANCEL)
                .build();

        return new RequestBooks(PeriodInputs.of(Fixtures.PERIOD_ID, Fixtures.DEALING_DATE,
                fund, requests, List.of(), policy));
    }

    /** Ids are zero-padded so that string order and index order agree, which keeps tests readable. */
    public static String investorId(int index) {
        return String.format("INV-%04d", index);
    }
}
