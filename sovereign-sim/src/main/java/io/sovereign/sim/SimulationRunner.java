package io.sovereign.sim;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Rounding;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.request.SubscriptionRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Drives the real dealing-period engine through a scenario's periods, one after another.
 *
 * <p>There is no second model of the fund in here. Each period is handed to
 * {@link DealingPeriodEngine#run}, exactly as the live API does, and what the simulator reports is
 * therefore what the engine would actually do (ADR 0009). What this class contributes is the bit
 * between periods: coupons and principal arriving in the sleeve, marks moving, new money coming
 * in, and the carry-forward queue rolling over.
 *
 * <p>The interview point it exists to make: private credit is cash-generative, so the sleeve
 * refills every period. Whether a fund gates depends on demand outrunning that refill rate, not on
 * a single bad quarter — and the trajectory output is what lets you show that rather than assert it.
 */
public final class SimulationRunner {

    /** Quarterly dealing, so a period is a quarter of the annual coupon yield. */
    private static final long PERIODS_PER_YEAR = 4L;

    private static final LocalDate FIRST_DEALING_DATE = LocalDate.of(2026, 3, 31);

    private SimulationRunner() {
    }

    public static SimulationResult run(Scenario scenario, Policy basePolicy) {
        Fund fund = initialFund(scenario);
        Policy policy = policyFor(scenario, basePolicy);

        List<PeriodReport> reports = new ArrayList<>();
        List<CarriedRemainder> queue = new ArrayList<>();

        Money cumulativeHaircutCost = Money.ZERO;
        Money cumulativeLevyCharged = Money.ZERO;
        Units cumulativeUnmetDemand = Units.ZERO;
        Optional<Integer> firstWarn = Optional.empty();
        Optional<Integer> firstGated = Optional.empty();
        Rate coverageRatio = Rate.ONE;

        for (int period = 0; period < scenario.periods(); period++) {
            Policy periodPolicy = withHaircutMultiplier(policy,
                    scenario.at(scenario.haircutMultiplierPermille(), period));
            Fund marked = applyHaircutMultiplier(fund,
                    scenario.at(scenario.haircutMultiplierPermille(), period));

            String periodId = periodId(period);
            LocalDate dealingDate = FIRST_DEALING_DATE.plusMonths(3L * period);
            NavPerUnit navPerUnit = marked.navPerUnit();
            Money strikeNav = marked.nav();

            List<RedemptionRequest> requests = buildRequestBook(scenario, period, marked,
                    navPerUnit, queue, periodId);
            List<SubscriptionRequest> subscriptions = buildSubscriptions(scenario, period,
                    strikeNav, periodId);

            PeriodResult result = DealingPeriodEngine.run(new PeriodInputs(
                    periodId, dealingDate, marked, strikeNav, navPerUnit,
                    requests, subscriptions, periodPolicy));

            // Roll the queue: what this period carried forward is next period's tier 1.
            queue = nextQueue(result, periodId);

            Units unmet = result.allocation().demandUnits().minus(result.allocation().allocatedUnits());
            cumulativeUnmetDemand = cumulativeUnmetDemand.plus(unmet);
            cumulativeHaircutCost = cumulativeHaircutCost.plus(result.funding().haircutCost());
            cumulativeLevyCharged = cumulativeLevyCharged.plus(result.allocation().levyCharged());
            coverageRatio = result.gate().coverageRatio();

            if (firstWarn.isEmpty() && coverageRatio.isLessThan(periodPolicy.coverageWarn())) {
                firstWarn = Optional.of(period);
            }
            if (firstGated.isEmpty() && result.gate().gatesNextPeriod()) {
                firstGated = Optional.of(period);
            }

            // Between periods: the loan book pays, repays and is re-marked.
            Inflows inflows = applyInterPeriodCashflows(scenario, period, result.closingFund());
            fund = inflows.fund();

            reports.add(new PeriodReport(
                    period, periodId, strikeNav, navPerUnit,
                    result.allocation().demandUnits(), result.capacity().units(),
                    result.capacity().amount(), result.allocation().fillFraction(),
                    result.gate().state().name(), result.gate().signal().name(),
                    fund.sleeve().marketValueOf(AssetClass.CASH),
                    fund.sleeve().marketValueOf(AssetClass.TBILL),
                    fund.sleeve().marketValueOf(AssetClass.LIQUID_LOAN),
                    fund.illiquidBookValue(),
                    result.funding().haircutCost(),
                    inflows.coupon(), inflows.principal(), result.subscriptionCash(),
                    result.allocation().totalPayout(), result.allocation().levyCharged(),
                    result.dilution().costBorneByRemainingInvestors(), coverageRatio,
                    queueTotal(queue), unmet, result.resultDigest()));
        }

        SimulationResult.Summary summary = new SimulationResult.Summary(
                firstWarn, firstGated, cumulativeHaircutCost, cumulativeLevyCharged, cumulativeUnmetDemand,
                queueTotal(queue), coverageRatio, fund.nav(),
                fund.unitsOutstanding().isPositive() ? fund.navPerUnit().toPlainString() : "0.000000");

        return SimulationResult.of(scenario.name(), policy.version(), reports, summary);
    }

    // --- the fund the scenario starts from ---------------------------------------------------

    static Fund initialFund(Scenario scenario) {
        Scenario.FundSetup setup = scenario.fund();

        // Holdings follow a fixed, declining profile so that demand concentration is meaningful:
        // investor 0 is the largest holder, and the roster is identical on every run.
        List<Investor> investors = new ArrayList<>(setup.investorCount());
        long remaining = setup.totalUnitsWhole();
        for (int i = 0; i < setup.investorCount(); i++) {
            long weight = setup.investorCount() - i;
            long totalWeight = (long) setup.investorCount() * (setup.investorCount() + 1) / 2L;
            long units = i == setup.investorCount() - 1
                    ? remaining
                    : setup.totalUnitsWhole() * weight / totalWeight;
            units = Math.max(1L, Math.min(units, remaining - (setup.investorCount() - 1 - i)));
            remaining -= units;
            investors.add(Investor.of(investorId(i), Units.ofWhole(units)));
        }

        Money nav = Money.ofCents(Rounding.mulDivFloor(
                Units.ofWhole(setup.totalUnitsWhole()).microUnits(),
                setup.navPerUnitMicro(), Units.VALUE_DIVISOR));

        Money sleeveTotal = Money.ofCents(nav.cents() * setup.sleeveSharePermille() / 1000L);
        Money cash = Money.ofCents(sleeveTotal.cents() * setup.cashShareOfSleevePermille() / 1000L);
        Money tbills = Money.ofCents(sleeveTotal.cents() * setup.tbillShareOfSleevePermille() / 1000L);
        Money loans = sleeveTotal.minus(cash).minus(tbills);

        Sleeve sleeve = Sleeve.of(
                SleevePosition.of(AssetClass.CASH, cash, Rate.ZERO),
                SleevePosition.of(AssetClass.TBILL, tbills,
                        Rate.ofBasisPoints(setup.tbillHaircutBasisPoints())),
                SleevePosition.of(AssetClass.LIQUID_LOAN, loans,
                        Rate.ofBasisPoints(setup.loanHaircutBasisPoints())));

        return Fund.of(setup.fundId(), nav.minus(sleeveTotal), sleeve, investors);
    }

    static Policy policyFor(Scenario scenario, Policy basePolicy) {
        Policy.Builder builder = basePolicy.toBuilder(scenario.policyVersion());
        builder.fairnessMode(scenario.carryForward()
                ? FairnessMode.PRO_RATA_CARRY_FORWARD
                : FairnessMode.PRO_RATA_CANCEL);
        if (scenario.fund().minimumHoldingCents() > 0) {
            builder.minimumHolding(Money.ofCents(scenario.fund().minimumHoldingCents()));
        }
        if (scenario.levyPermille() > 0) {
            builder.antiDilutionLevy(Rate.ofRaw(
                    Math.multiplyExact((long) scenario.levyPermille(), Rate.SCALE / 1000L)));
        }
        return builder.build();
    }

    // --- the request book ---------------------------------------------------------------------

    /**
     * Builds this period's request book: the carried-forward queue as tier 1, then new demand
     * spread across holders by the concentration rule.
     *
     * <p>Concentration says what share of demand comes from the ten largest holders. The rest is
     * spread evenly across everyone else. Fixed, not random, so the book is identical on every run.
     */
    static List<RedemptionRequest> buildRequestBook(Scenario scenario, int period, Fund fund,
                                                    NavPerUnit navPerUnit,
                                                    List<CarriedRemainder> queue, String periodId) {
        List<RedemptionRequest> requests = new ArrayList<>();
        long sequence = 0L;

        for (CarriedRemainder carried : queue) {
            Units available = fund.holdingOf(carried.investorId());
            Units units = carried.units().min(available);
            if (units.isPositive()) {
                requests.add(new RedemptionRequest(
                        periodId + ":CF:" + carried.investorId(), periodId + ":CF:" + carried.investorId(),
                        carried.investorId(), units, sequence++, RequestTier.CARRIED_FORWARD,
                        units.equals(available)));
            }
        }

        int demandBasisPoints = scenario.at(scenario.redemptionDemandPctNavBasisPoints(), period);
        if (demandBasisPoints <= 0) {
            return requests;
        }

        int overRequest = scenario.at(scenario.overRequestFactorPermille(), period);
        long effectiveBasisPoints = overRequest > 0
                ? demandBasisPoints * (long) overRequest / 1000L
                : demandBasisPoints;

        Money nav = fund.nav();
        Money demandValue = nav.multiplyFloor(Rate.ofBasisPoints(effectiveBasisPoints));
        Units totalDemand = demandValue.toUnitsFloor(navPerUnit);
        if (!totalDemand.isPositive()) {
            return requests;
        }

        List<Investor> investors = fund.investorsInIdOrder();
        int largeCount = Math.min(10, investors.size());
        int concentrationPermille = Math.min(1000,
                Math.max(0, scenario.at(scenario.demandConcentrationPermille(), period)));

        Units toLarge = Units.ofMicro(totalDemand.microUnits() * concentrationPermille / 1000L);
        Units toRest = totalDemand.minus(toLarge);

        // The ten largest holders are the ten with the most units, which the declining roster
        // profile makes the first ten by id.
        List<Investor> large = investors.subList(0, largeCount);
        List<Investor> rest = investors.subList(largeCount, investors.size());

        sequence = addEvenly(requests, large, toLarge, fund, periodId, sequence, queue);
        if (!rest.isEmpty()) {
            addEvenly(requests, rest, toRest, fund, periodId, sequence, queue);
        }
        return requests;
    }

    /**
     * Spreads an amount of demand evenly over a group, capped at each investor's unreserved
     * holding so the book the engine receives is one intake would have accepted.
     */
    private static long addEvenly(List<RedemptionRequest> requests, List<Investor> group,
                                  Units total, Fund fund, String periodId, long sequence,
                                  List<CarriedRemainder> queue) {
        if (group.isEmpty() || !total.isPositive()) {
            return sequence;
        }
        long each = total.microUnits() / group.size();
        if (each <= 0) {
            return sequence;
        }

        long nextSequence = sequence;
        for (Investor investor : group) {
            Units alreadyQueued = queue.stream()
                    .filter(carried -> carried.investorId().equals(investor.id()))
                    .map(CarriedRemainder::units)
                    .reduce(Units.ZERO, Units::plus);
            Units available = investor.holding().minusOrZero(alreadyQueued);
            Units units = Units.ofMicro(Math.min(each, available.microUnits()));
            if (!units.isPositive()) {
                continue;
            }
            requests.add(new RedemptionRequest(
                    periodId + ":NEW:" + investor.id(), periodId + ":NEW:" + investor.id(),
                    investor.id(), units, nextSequence++, RequestTier.NEW,
                    units.equals(investor.holding())));
        }
        return nextSequence;
    }

    static List<SubscriptionRequest> buildSubscriptions(Scenario scenario, int period,
                                                        Money strikeNav, String periodId) {
        int inflowBasisPoints = scenario.at(scenario.subscriptionInflowPctNavBasisPoints(), period);
        if (inflowBasisPoints <= 0) {
            return List.of();
        }
        Money cash = strikeNav.multiplyFloor(Rate.ofBasisPoints(inflowBasisPoints));
        if (!cash.isPositive()) {
            return List.of();
        }
        // New money arrives as one wholesale subscription from the distribution platform, which is
        // how it reaches an evergreen fund in practice.
        return List.of(new SubscriptionRequest(periodId + ":SUB", periodId + ":SUB",
                "INV-PLATFORM", cash, 0L));
    }

    // --- between periods ----------------------------------------------------------------------

    /** Coupons, principal repayments and a change in the mark on the loan book. */
    record Inflows(Fund fund, Money coupon, Money principal) {
    }

    static Inflows applyInterPeriodCashflows(Scenario scenario, int period, Fund fund) {
        Money book = fund.illiquidBookValue();

        long couponAnnualBasisPoints = scenario.at(scenario.couponYieldAnnualBasisPoints(), period);
        Money coupon = Money.ofCents(Rounding.mulDivFloor(
                book.cents(), couponAnnualBasisPoints, 10_000L * PERIODS_PER_YEAR));

        long repaymentBasisPoints = scenario.at(scenario.principalRepaymentBasisPoints(), period);
        Money principal = book.multiplyFloor(Rate.ofBasisPoints(repaymentBasisPoints));

        // Marks move after the repayment, on what is left of the book.
        Money afterRepayment = book.minusOrZero(principal);
        long markBasisPoints = scenario.at(scenario.illiquidMarkChangeBasisPoints(), period);
        Money remarked = markBasisPoints >= 0
                ? afterRepayment.plus(afterRepayment.multiplyFloor(Rate.ofBasisPoints(markBasisPoints)))
                : afterRepayment.minusOrZero(
                        afterRepayment.multiplyFloor(Rate.ofBasisPoints(-markBasisPoints)));

        Fund updated = fund
                .withIlliquidBookValue(remarked)
                .withSleeve(fund.sleeve().plusCash(coupon).plusCash(principal));

        return new Inflows(updated, coupon, principal);
    }

    static Policy withHaircutMultiplier(Policy policy, int multiplierPermille) {
        if (multiplierPermille <= 0 || multiplierPermille == 1000) {
            return policy;
        }
        return policy.toBuilder(policy.version())
                .haircutMultiplier(Rate.ofRaw(multiplierPermille * (Rate.SCALE / 1000L)))
                .build();
    }

    static Fund applyHaircutMultiplier(Fund fund, int multiplierPermille) {
        if (multiplierPermille <= 0 || multiplierPermille == 1000) {
            return fund;
        }
        return fund.withSleeve(fund.sleeve().withHaircutMultiplier(
                Rate.ofRaw(multiplierPermille * (Rate.SCALE / 1000L))));
    }

    // --- the carry-forward queue --------------------------------------------------------------

    /** One investor's unfilled remainder, waiting at the front of the next period's book. */
    record CarriedRemainder(String investorId, Units units, String originPeriod) {
    }

    /**
     * The next period's queue, with one entry per investor.
     *
     * <p>Coalescing by investor is not a tidying-up step, it is required for correctness. In
     * carry-forward mode an investor can hold both a carried request and a new one in the same
     * period, and both can leave a remainder. Queued as two entries they would become two requests
     * with the same id next period, each capped against the whole holding — and together they
     * would redeem more units than the investor owns. One entry per investor, summed, cannot.
     */
    static List<CarriedRemainder> nextQueue(PeriodResult result, String periodId) {
        java.util.SortedMap<String, Units> byInvestor = new java.util.TreeMap<>();
        for (Allocation allocation : result.allocation().allocations()) {
            if (allocation.disposition() == RemainderDisposition.CARRIED_FORWARD
                    && allocation.remainderUnits().isPositive()) {
                byInvestor.merge(allocation.investorId(), allocation.remainderUnits(), Units::plus);
            }
        }
        List<CarriedRemainder> queue = new ArrayList<>(byInvestor.size());
        byInvestor.forEach((investorId, units) ->
                queue.add(new CarriedRemainder(investorId, units, periodId)));
        return queue;
    }

    static Units queueTotal(List<CarriedRemainder> queue) {
        return queue.stream().map(CarriedRemainder::units).reduce(Units.ZERO, Units::plus);
    }

    static String periodId(int period) {
        return "SIM-" + (2026 + period / 4) + "Q" + (period % 4 + 1);
    }

    static String investorId(int index) {
        return String.format("INV-%04d", index);
    }
}
