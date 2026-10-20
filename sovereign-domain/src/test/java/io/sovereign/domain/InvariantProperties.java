package io.sovereign.domain;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.capacity.CapacityCalculator;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The invariants of §9, checked against generated request books rather than chosen examples.
 *
 * <p>This is the difference between "I checked some cases" and "this property holds": each
 * property below runs a thousand generated periods, and jqwik shrinks any failure to the smallest
 * book that still breaks it.
 */
class InvariantProperties {

    private static final int TRIALS = 1_000;

    @Provide
    Arbitrary<PeriodInputs> periods() {
        Arbitrary<List<Integer>> holdings = Arbitraries.integers().between(1, 250_000).list().ofMinSize(1).ofMaxSize(12);
        Arbitrary<List<Integer>> permille = Arbitraries.integers().between(0, 1_000).list().ofMinSize(1).ofMaxSize(12);
        Arbitrary<Integer> cap = Arbitraries.integers().between(0, 2_000);
        Arbitrary<Integer> buffer = Arbitraries.integers().between(0, 500);
        Arbitrary<Integer> cashShare = Arbitraries.integers().between(0, 1_000);
        Arbitrary<Boolean> carryForward = Arbitraries.of(true, false);

        return Combinators.combine(holdings, permille, cap, buffer, cashShare, carryForward);
    }

    /** jqwik's own {@code Combinators} only reaches four arbitraries, so this flattens six. */
    private static final class Combinators {
        static Arbitrary<PeriodInputs> combine(
                Arbitrary<List<Integer>> holdings,
                Arbitrary<List<Integer>> permille,
                Arbitrary<Integer> cap,
                Arbitrary<Integer> buffer,
                Arbitrary<Integer> cashShare,
                Arbitrary<Boolean> carryForward) {
            return net.jqwik.api.Combinators.combine(holdings, permille, cap, buffer)
                    .flatAs((h, p, c, b) -> net.jqwik.api.Combinators.combine(cashShare, carryForward)
                            .as((share, carry) -> RequestBooks.of(h, p, c, b, share, carry).inputs()));
        }
    }

    @Property(tries = TRIALS)
    void i1_allocatedValueNeverExceedsCapacityWhichNeverExceedsTheCap(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);

        assertThat(result.allocation().allocatedUnits().microUnits())
                .as("allocated units within capacity units")
                .isLessThanOrEqualTo(result.capacity().units().microUnits());

        BigInteger allocatedValue = result.allocation().allocatedUnits().exactValueNumerator(result.navPerUnit());
        BigInteger capacityValue = BigInteger.valueOf(result.capacity().amount().cents())
                .multiply(BigInteger.valueOf(Units.VALUE_DIVISOR));
        assertThat(allocatedValue).as("allocated value within capacity").isLessThanOrEqualTo(capacityValue);

        assertThat(result.capacity().amount().cents())
                .as("capacity within the cap")
                .isLessThanOrEqualTo(result.capacity().capAmount().cents());
    }

    @Property(tries = TRIALS)
    void i2_noAllocationExceedsItsRequest(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);
        for (Allocation allocation : result.allocation().allocations()) {
            assertThat(allocation.allocatedUnits().microUnits())
                    .isBetween(0L, allocation.requestedUnits().microUnits());
            assertThat(allocation.payout().cents()).isNotNegative();
        }
    }

    /**
     * I3 — fairness. Two requests in the same tier are filled at the same fraction to within the
     * rounding that integer allocation forces.
     *
     * <p>The PRD states the bound as one micro-unit divided by the smaller request. The provable
     * bound is one micro-unit per request, so {@code |f_i - f_j| < 1/r_i + 1/r_j}: each request can
     * lose up to one micro-unit to the floor or gain one from the largest-remainder pass, and the
     * two errors can point in opposite directions. Rearranged to integers to avoid division, the
     * check below is exact and the factor-of-two difference from the PRD's wording is deliberate.
     */
    @Property(tries = TRIALS)
    void i3_fillFractionsAreEqualToWithinOneMicroUnitPerRequest(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);
        List<Allocation> sameTier = result.allocation().allocations().stream()
                .filter(allocation -> !allocation.compulsoryCandidate())
                .toList();

        for (int i = 0; i < sameTier.size(); i++) {
            for (int j = i + 1; j < sameTier.size(); j++) {
                Allocation a = sameTier.get(i);
                Allocation b = sameTier.get(j);
                if (a.tier() != b.tier()) {
                    continue;
                }
                BigInteger crossA = BigInteger.valueOf(a.allocatedUnits().microUnits())
                        .multiply(BigInteger.valueOf(b.requestedUnits().microUnits()));
                BigInteger crossB = BigInteger.valueOf(b.allocatedUnits().microUnits())
                        .multiply(BigInteger.valueOf(a.requestedUnits().microUnits()));
                BigInteger bound = BigInteger.valueOf(a.requestedUnits().microUnits())
                        .add(BigInteger.valueOf(b.requestedUnits().microUnits()));
                assertThat(crossA.subtract(crossB).abs())
                        .as("fill fractions of %s and %s", a.requestId(), b.requestId())
                        .isLessThanOrEqualTo(bound);
            }
        }
    }

    @Property(tries = TRIALS)
    void i4_payoutsPlusResidualEqualTheExactValueOfAllocatedUnits(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);
        assertThat(result.allocation().conservationHolds(result.navPerUnit())).isTrue();
        assertThat(result.allocation().subCentDust().signum()).isNotNegative();
        assertThat(result.allocation().subCentDust())
                .as("dust is strictly less than one cent")
                .isLessThan(BigInteger.valueOf(Units.VALUE_DIVISOR));
    }

    @Property(tries = TRIALS)
    void i5_unitsAndCashAreConservedAcrossThePeriod(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);

        Units expectedClosingUnits = inputs.openingFund().unitsOutstanding()
                .minus(result.allocation().allocatedUnits())
                .plus(result.unitsIssued());
        assertThat(result.closingFund().unitsOutstanding()).isEqualTo(expectedClosingUnits);
        assertThat(result.closingFund().sumOfHoldings()).isEqualTo(expectedClosingUnits);

        Money expectedClosingCash = inputs.openingFund().sleeve().cash()
                .plus(result.funding().proceeds())
                .plus(result.subscriptionCash())
                .minus(result.allocation().totalPayout());
        assertThat(result.closingFund().sleeve().marketValueOf(AssetClass.CASH)).isEqualTo(expectedClosingCash);
    }

    @Property(tries = TRIALS)
    void i6_noHoldingOrSleevePositionIsEverNegative(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);
        result.closingFund().investorsInIdOrder()
                .forEach(investor -> assertThat(investor.holding().microUnits()).isNotNegative());
        for (AssetClass assetClass : AssetClass.values()) {
            assertThat(result.closingFund().sleeve().marketValueOf(assetClass).cents()).isNotNegative();
        }
    }

    @Property(tries = TRIALS)
    void i7_fundingNeverDrawsCashBelowTheBuffer(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult result = DealingPeriodEngine.run(inputs);
        Money buffer = CapacityCalculator.bufferAmount(inputs.strikeNav(), inputs.policy());
        Money openingCash = inputs.openingFund().sleeve().cash();
        Money closingCash = result.closingFund().sleeve().marketValueOf(AssetClass.CASH);

        if (openingCash.isLessThan(buffer)) {
            assertThat(result.funding().cashDrawn())
                    .as("cash already below the buffer is never drawn on")
                    .isEqualTo(Money.ZERO);
            assertThat(closingCash.cents())
                    .as("cash below the buffer can only go up")
                    .isGreaterThanOrEqualTo(openingCash.cents());
        } else {
            assertThat(closingCash.cents())
                    .as("cash stays at or above the buffer")
                    .isGreaterThanOrEqualTo(buffer.cents());
        }
    }

    @Property(tries = TRIALS)
    void i8_sameInputsAndPolicyProduceTheSameDigestTwice(@ForAll("periods") PeriodInputs inputs) {
        PeriodResult first = DealingPeriodEngine.run(inputs);
        PeriodResult second = DealingPeriodEngine.run(inputs);
        assertThat(second.inputDigest()).isEqualTo(first.inputDigest());
        assertThat(second.resultDigest()).isEqualTo(first.resultDigest());
    }

    @Property(tries = TRIALS)
    void i9_shufflingRequestsWithinATierChangesNothing(
            @ForAll("periods") PeriodInputs inputs,
            @ForAll @IntRange(min = 0, max = 10_000) int seed) {

        PeriodResult ordered = DealingPeriodEngine.run(inputs);

        List<io.sovereign.domain.request.RedemptionRequest> shuffled = new ArrayList<>(inputs.redemptions());
        Collections.shuffle(shuffled, new Random(seed));
        PeriodInputs reordered = new PeriodInputs(inputs.periodId(), inputs.dealingDate(), inputs.openingFund(),
                inputs.strikeNav(), inputs.navPerUnit(), shuffled, inputs.subscriptions(), inputs.policy());

        PeriodResult after = DealingPeriodEngine.run(reordered);
        assertThat(after.resultDigest()).isEqualTo(ordered.resultDigest());
        assertThat(after.allocation().allocations()).isEqualTo(ordered.allocation().allocations());
    }

    /**
     * I11. The anti-dilution levy recovers part of a cost that was actually realised and charges
     * it to the investors who caused it, and it can do neither more nor less than that: never more
     * than the haircut, never more than the payment it is withheld from, and never a cent lost
     * between the total charged and the sum of the charges.
     */
    @Property(tries = TRIALS)
    void i11_theLevyNeverExceedsTheCostOrAnyPayout(
            @ForAll("periods") PeriodInputs inputs,
            @ForAll @IntRange(min = 1, max = 1_000) int levyPermille) {

        Policy levied = inputs.policy().toBuilder(inputs.policy().version() + 1)
                .antiDilutionLevy(Rate.ofRaw(levyPermille * (Rate.SCALE / 1_000L)))
                .build();

        PeriodResult base = DealingPeriodEngine.run(inputs);
        PeriodResult result = DealingPeriodEngine.run(inputs.underPolicy(levied));

        Money charged = result.allocation().levyCharged();

        assertThat(charged.cents())
                .as("the levy never exceeds the cost it recovers")
                .isBetween(0L, result.funding().haircutCost().cents());

        Money summed = Money.ZERO;
        for (Allocation allocation : result.allocation().allocations()) {
            assertThat(allocation.levy().cents())
                    .as("no charge exceeds the payment it is withheld from")
                    .isBetween(0L, allocation.payout().cents());
            summed = summed.plus(allocation.levy());
        }
        assertThat(summed).as("the charges sum to the levy").isEqualTo(charged);

        assertThat(result.dilution().costBorneByRemainingInvestors())
                .as("what the levy did not recover is what the remaining investors bear")
                .isEqualTo(result.funding().haircutCost().minusOrZero(charged));

        // The levy is a transfer, not a decision: it cannot change who was allocated what.
        assertThat(result.allocation().allocatedUnits()).isEqualTo(base.allocation().allocatedUnits());
        assertThat(result.allocation().totalPayout()).isEqualTo(base.allocation().totalPayout());
        assertThat(result.capacity()).isEqualTo(base.capacity());

        // And it stays in the fund: closing cash is higher by exactly what was charged.
        assertThat(result.closingFund().sleeve().marketValueOf(AssetClass.CASH).cents())
                .isEqualTo(base.closingFund().sleeve().marketValueOf(AssetClass.CASH).cents()
                        + charged.cents());
    }
}
