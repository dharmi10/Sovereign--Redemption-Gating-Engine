package io.sovereign.domain;

import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.digest.PeriodDigests;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.CounterfactualDiff;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodReplay;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.ReplayOutcome;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.IntakeDecision;
import io.sovereign.domain.request.RedemptionIntake;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RejectReason;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.statement.AllocationStatement;
import io.sovereign.domain.statement.Statements;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Intake validation, the digest machinery, replay, counterfactual replay and the per-investor
 * statement — all of it pure domain logic, tested here without a database or a container.
 */
@DisplayName("intake, digests, replay and statements")
class IntakeAndReportingTest {

    @Nested
    @DisplayName("intake validation")
    class Intake {

        private RedemptionIntake intake() {
            return new RedemptionIntake(Fixtures.workedExampleFund(), Policy.defaults(),
                    NavPerUnit.ofDollars(10));
        }

        @Test
        @DisplayName("a valid request is accepted and its units reserved")
        void accepted() {
            RedemptionIntake intake = intake();
            IntakeDecision decision = intake.submit(
                    RedemptionRequest.of("REQ-A", "A", Units.ofWhole(40_000)));

            assertThat(decision.isAccepted()).isTrue();
            assertThat(decision.rejectReason()).isEmpty();
            assertThat(decision.request().requestId()).isEqualTo("REQ-A");
            assertThat(intake.reservedFor("A")).isEqualTo(Units.ofWhole(40_000));
            assertThat(intake.reservedFor("B")).isEqualTo(Units.ZERO);
        }

        @Test
        @DisplayName("an unknown investor is rejected before anything else is checked")
        void unknownInvestor() {
            IntakeDecision decision = intake().submit(
                    RedemptionRequest.of("REQ-X", "NOBODY", Units.ofWhole(1)));

            assertThat(decision.isAccepted()).isFalse();
            assertThat(decision.rejectReason()).contains(RejectReason.UNKNOWN_INVESTOR);
        }

        @Test
        @DisplayName("more units than the holding is INSUFFICIENT_UNITS")
        void tooManyUnits() {
            assertThat(intake().submit(RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_001)))
                    .rejectReason()).contains(RejectReason.INSUFFICIENT_UNITS);
        }

        @Test
        @DisplayName("reservations accumulate, so a second request sees only what is left")
        void reservationsAccumulate() {
            RedemptionIntake intake = intake();

            assertThat(intake.submit(RedemptionRequest.of("R1", "B", Units.ofWhole(40_000)))
                    .isAccepted()).isTrue();
            // B holds 60,000. 40,000 are reserved, so 30,000 more is too many.
            assertThat(intake.submit(RedemptionRequest.of("R2", "B", Units.ofWhole(30_000)))
                    .rejectReason()).contains(RejectReason.INSUFFICIENT_UNITS);
            // 20,000 fits exactly, and takes B to a full exit.
            IntakeDecision third = intake.submit(RedemptionRequest.of("R3", "B", Units.ofWhole(20_000)));
            assertThat(third.isAccepted()).isTrue();
            assertThat(third.request().fullExit())
                    .as("the reservations together redeem the whole holding")
                    .isTrue();
            assertThat(intake.reservedFor("B")).isEqualTo(Units.ofWhole(60_000));
        }

        @Test
        @DisplayName("a partial request leaving less than the minimum is MIN_HOLDING")
        void minimumHolding() {
            // C holds 10,001 units ($100,010). Leaving 1,000 units is $10,000, under the minimum.
            assertThat(intake().submit(RedemptionRequest.of("REQ-C", "C", Units.ofWhole(9_001)))
                    .rejectReason()).contains(RejectReason.MIN_HOLDING);

            // Leaving 2,500 units is exactly $25,000, which is allowed.
            assertThat(intake().submit(RedemptionRequest.of("REQ-C", "C", Units.ofWhole(7_501)))
                    .isAccepted()).isTrue();
        }

        @Test
        @DisplayName("a full exit is always allowed, however small the holding")
        void fullExitIsAlwaysAllowed() {
            Fund tinyHolder = Fund.of("tiny", Money.ofDollars(9_000_000),
                    Fixtures.workedExampleSleeve(),
                    List.of(Investor.of("TINY", Units.ofWhole(100)),
                            Investor.of("Z", Units.ofWhole(999_900))));

            RedemptionIntake intake = new RedemptionIntake(tinyHolder, Policy.defaults(),
                    NavPerUnit.ofDollars(10));
            IntakeDecision decision = intake.submit(
                    RedemptionRequest.of("REQ-T", "TINY", Units.ofWhole(100)));

            assertThat(decision.isAccepted()).isTrue();
            assertThat(decision.request().fullExit()).isTrue();
        }

        @Test
        @DisplayName("a whole book is validated in arrival order")
        void submitAll() {
            List<IntakeDecision> decisions = intake().submitAll(List.of(
                    RedemptionRequest.of("R1", "A", Units.ofWhole(40_000)),
                    RedemptionRequest.of("R2", "A", Units.ofWhole(70_000)),
                    RedemptionRequest.of("R3", "B", Units.ofWhole(10_000))));

            assertThat(decisions).hasSize(3);
            assertThat(decisions.get(0).isAccepted()).isTrue();
            assertThat(decisions.get(1).rejectReason()).contains(RejectReason.INSUFFICIENT_UNITS);
            assertThat(decisions.get(2).isAccepted()).isTrue();
        }

        @Test
        @DisplayName("a request for zero or fewer units cannot even be constructed")
        void nonPositiveUnits() {
            assertThatThrownBy(() -> RedemptionRequest.of("R", "A", Units.ZERO))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("more than zero units");
        }

        @Test
        @DisplayName("requests sort by tier then request id, never by arrival")
        void canonicalOrdering() {
            RedemptionRequest newRequest = RedemptionRequest.of("ZZZ", "A", Units.ofWhole(1), 1L);
            RedemptionRequest carried = RedemptionRequest.of("AAA", "A", Units.ofWhole(1), 99L)
                    .inTier(RequestTier.CARRIED_FORWARD);
            RedemptionRequest compulsory = RedemptionRequest.of("MMM", "A", Units.ofWhole(1), 50L)
                    .inTier(RequestTier.COMPULSORY);

            assertThat(List.of(newRequest, carried, compulsory).stream().sorted().toList())
                    .extracting(RedemptionRequest::requestId)
                    .containsExactly("MMM", "AAA", "ZZZ");
        }
    }

    @Nested
    @DisplayName("canonical JSON and digests")
    class Digests {

        @Test
        @DisplayName("keys are sorted and there is no insignificant whitespace")
        void sortedKeys() {
            String rendered = CanonicalJson.object()
                    .put("zebra", 1L)
                    .put("alpha", 2L)
                    .put("middle", 3L)
                    .render();

            assertThat(rendered).isEqualTo("{\"alpha\":2,\"middle\":3,\"zebra\":1}");
        }

        @Test
        @DisplayName("every value type renders as an integer, a boolean, a string or a nested object")
        void valueTypes() {
            String rendered = CanonicalJson.object()
                    .put("count", 42L)
                    .put("big", new java.math.BigInteger("123456789012345678901234567890"))
                    .put("flag", true)
                    .put("name", "northbank")
                    .put("missing", (String) null)
                    .put("mode", FairnessMode.PRO_RATA_CANCEL)
                    .put("nested", CanonicalJson.object().put("inner", 1L))
                    .putStringArray("list", List.of("a", "b"))
                    .putArray("objects", List.of(CanonicalJson.object().put("x", 1L)))
                    .render();

            assertThat(rendered)
                    .contains("\"count\":42")
                    .contains("\"big\":123456789012345678901234567890")
                    .contains("\"flag\":true")
                    .contains("\"name\":\"northbank\"")
                    .contains("\"missing\":null")
                    .contains("\"mode\":\"PRO_RATA_CANCEL\"")
                    .contains("\"nested\":{\"inner\":1}")
                    .contains("\"list\":[\"a\",\"b\"]")
                    .contains("\"objects\":[{\"x\":1}]")
                    .doesNotContain(" ")
                    .doesNotContain("\n");
        }

        @Test
        @DisplayName("strings are escaped to the JSON minimum, including control characters")
        void escaping() {
            String rendered = CanonicalJson.object()
                    .put("quote", "say \"hello\"")
                    .put("backslash", "a\\b")
                    .put("newline", "a\nb")
                    .put("tab", "a\tb")
                    .put("carriage", "a\rb")
                    .put("backspace", "a\bb")
                    .put("formfeed", "a\fb")
                    .put("control", "a\u0001b")
                    .render();

            assertThat(rendered)
                    .contains("\\\"hello\\\"")
                    .contains("a\\\\b")
                    .contains("a\\nb")
                    .contains("a\\tb")
                    .contains("a\\rb")
                    .contains("a\\bb")
                    .contains("a\\fb")
                    .contains("a\\u0001b");
        }

        @Test
        @DisplayName("a top-level array renders without whitespace too")
        void arrays() {
            assertThat(CanonicalJson.array(List.of(
                    CanonicalJson.object().put("a", 1L),
                    CanonicalJson.object().put("a", 2L))))
                    .isEqualTo("[{\"a\":1},{\"a\":2}]");
            assertThat(CanonicalJson.object().put("x", 1L)).hasToString("{\"x\":1}");
        }

        @Test
        @DisplayName("the id scheme is sha256 over pipe-joined parts, and is stable")
        void idScheme() {
            assertThat(Digest.paymentInstructionId("2026Q4", "REQ-A"))
                    .isEqualTo(Digest.sha256("2026Q4|REQ-A|PAY"))
                    .isEqualTo(Digest.paymentInstructionId("2026Q4", "REQ-A"))
                    .hasSize(64)
                    .matches("[0-9a-f]{64}");

            assertThat(Digest.fundingTradeId("2026Q4", "TBILL"))
                    .isEqualTo(Digest.sha256("2026Q4|TBILL|SELL"))
                    .isNotEqualTo(Digest.fundingTradeId("2026Q4", "LIQUID_LOAN"));

            assertThat(Digest.id("a", "b", "c")).isEqualTo(Digest.sha256("a|b|c"));
        }

        @Test
        @DisplayName("the input digest changes when an input changes, and not otherwise")
        void inputDigestSensitivity() {
            PeriodInputs base = Fixtures.workedExample();
            String digest = PeriodDigests.inputDigest(base);

            assertThat(PeriodDigests.inputDigest(Fixtures.workedExample()))
                    .as("the same inputs hash the same")
                    .isEqualTo(digest);

            PeriodInputs oneMoreUnit = Fixtures.withRequests(List.of(
                    RedemptionRequest.of("REQ-A", "A", Units.ofMicro(40_000_000_001L), 1L),
                    RedemptionRequest.of("REQ-B", "B", Units.ofWhole(30_000), 2L),
                    RedemptionRequest.of("REQ-C", "C", Units.ofWhole(10_001), 3L)));
            assertThat(PeriodDigests.inputDigest(oneMoreUnit))
                    .as("one micro-unit of difference changes the hash")
                    .isNotEqualTo(digest);

            assertThat(PeriodDigests.inputDigest(base.underPolicy(
                    Policy.builder(2).redemptionCap(Rate.ofPercent(7)).build())))
                    .as("the policy is part of the inputs")
                    .isNotEqualTo(digest);
        }

        @Test
        @DisplayName("the canonical input document names every field a replay needs")
        void inputCanonicalContents() {
            String canonical = PeriodDigests.inputCanonical(Fixtures.workedExample());

            assertThat(canonical)
                    .contains("\"periodId\":\"2026Q4\"")
                    .contains("\"dealingDate\":\"2026-12-31\"")
                    .contains("\"strikeNavCents\":1000000000")
                    .contains("\"navPerUnitMicro\":10000000")
                    .contains("\"openingUnitsOutstandingMicro\":1000000000000")
                    .contains("\"openingIlliquidBookCents\":900000000")
                    .contains("\"redemptions\"")
                    .contains("\"openingHoldings\"")
                    .contains("\"policy\"")
                    .contains("\"waterfall\":[\"CASH\",\"TBILL\",\"LIQUID_LOAN\"]");
        }

        @Test
        @DisplayName("the canonical result document names every figure of the run record")
        void resultCanonicalContents() {
            String canonical = PeriodDigests.resultCanonical(
                    DealingPeriodEngine.run(Fixtures.workedExample()));

            assertThat(canonical)
                    .contains("\"capacityCents\":50000000")
                    .contains("\"bufferAmountCents\":20000000")
                    .contains("\"fundableCents\":78350000")
                    .contains("\"gateState\":\"PRORATED_BY_CAP\"")
                    .contains("\"totalPayoutCents\":49999998")
                    .contains("\"roundingResidualCents\":2")
                    .contains("\"haircutCostCents\":773196")
                    .contains("\"allocations\"")
                    .contains("\"fundingTrades\"")
                    .contains("\"closingHoldings\"");
        }

        @Test
        @DisplayName("a subscription appears in the input digest")
        void subscriptionsAreDigested() {
            PeriodInputs withSubscription = Fixtures.withRequestsAndSubscriptions(
                    Fixtures.workedExampleRequests(),
                    List.of(io.sovereign.domain.request.SubscriptionRequest.of(
                            "SUB-1", "NEW-1", Money.ofDollars(100_000))));

            assertThat(PeriodDigests.inputCanonical(withSubscription))
                    .contains("\"cashCents\":10000000");
            assertThat(PeriodDigests.inputDigest(withSubscription))
                    .isNotEqualTo(PeriodDigests.inputDigest(Fixtures.workedExample()));
        }
    }

    @Nested
    @DisplayName("replay and counterfactual")
    class Replay {

        @Test
        @DisplayName("a replay of unchanged inputs matches both digests")
        void matchingReplay() {
            PeriodInputs inputs = Fixtures.workedExample();
            PeriodResult original = DealingPeriodEngine.run(inputs);

            ReplayOutcome outcome = PeriodReplay.replay(
                    inputs, original.inputDigest(), original.resultDigest());

            assertThat(outcome.match()).isTrue();
            assertThat(outcome.verdict()).isEqualTo("MATCH");
            assertThat(outcome.firstDifference()).isEmpty();
            assertThat(outcome.differences()).isEmpty();
            assertThat(outcome.actualInputDigest()).isEqualTo(original.inputDigest());
        }

        @Test
        @DisplayName("a replay against a wrong stored digest names the first difference")
        void mismatchedReplay() {
            PeriodInputs inputs = Fixtures.workedExample();
            PeriodResult original = DealingPeriodEngine.run(inputs);

            ReplayOutcome outcome = PeriodReplay.replay(inputs, "not-the-input-digest", "not-the-result");

            assertThat(outcome.match()).isFalse();
            assertThat(outcome.verdict()).isEqualTo("MISMATCH");
            assertThat(outcome.differences()).hasSize(2);
            assertThat(outcome.firstDifference()).isPresent();
            assertThat(outcome.firstDifference().orElseThrow())
                    .startsWith("inputDigest: stored not-the-input-digest");
            assertThat(outcome.actualResultDigest()).isEqualTo(original.resultDigest());
        }

        @Test
        @DisplayName("a result-only mismatch reports just that field")
        void resultOnlyMismatch() {
            PeriodInputs inputs = Fixtures.workedExample();
            PeriodResult original = DealingPeriodEngine.run(inputs);

            ReplayOutcome outcome = PeriodReplay.replay(
                    inputs, original.inputDigest(), "not-the-result");

            assertThat(outcome.differences()).hasSize(1);
            assertThat(outcome.firstDifference().orElseThrow()).startsWith("resultDigest:");
        }

        @Test
        @DisplayName("a 7% cap would have filled every request at about 87.5% instead of 62.5%")
        void counterfactualAtASevenPercentCap() {
            CounterfactualDiff diff = PeriodReplay.counterfactual(
                    Fixtures.workedExample(),
                    Policy.builder(7).redemptionCap(Rate.ofPercent(7)).build());

            assertThat(diff.periodId()).isEqualTo("2026Q4");
            assertThat(diff.baseVersion()).isEqualTo(1);
            assertThat(diff.otherVersion()).isEqualTo(7);

            assertThat(diff.period().baseFillFraction().toPercentString(4)).isEqualTo("62.4992");
            assertThat(diff.period().otherFillFraction().toPercentString(4)).isEqualTo("87.4989");
            assertThat(diff.period().baseCapacity()).isEqualTo(Money.ofDollars(500_000));
            assertThat(diff.period().otherCapacity()).isEqualTo(Money.ofDollars(700_000));
            assertThat(diff.period().capacityDeltaCents()).isEqualTo(20_000_000L);
            assertThat(diff.period().haircutCostDeltaCents()).isPositive();
            assertThat(diff.period().otherCoverageRatio().raw())
                    .isLessThan(diff.period().baseCoverageRatio().raw());
            assertThat(diff.period().otherTradeCount()).isGreaterThanOrEqualTo(diff.period().baseTradeCount());

            assertThat(diff.perInvestor()).hasSize(3);
            assertThat(diff.perInvestor()).extracting(CounterfactualDiff.InvestorDiff::requestId)
                    .containsExactly("REQ-A", "REQ-B", "REQ-C");
            assertThat(diff.perInvestor()).allSatisfy(row -> {
                assertThat(row.allocatedUnitsDelta()).isPositive();
                assertThat(row.payoutDeltaCents()).isPositive();
                assertThat(row.baseDisposition()).isEqualTo(RemainderDisposition.CANCELLED);
            });
        }

        @Test
        @DisplayName("a carry-forward policy changes the disposition, not the allocation")
        void counterfactualOnFairnessMode() {
            CounterfactualDiff diff = PeriodReplay.counterfactual(
                    Fixtures.workedExample(),
                    Policy.builder(2).fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD).build());

            assertThat(diff.perInvestor()).allSatisfy(row -> {
                assertThat(row.allocatedUnitsDelta())
                        .as("the same capacity divided the same way")
                        .isZero();
                assertThat(row.baseDisposition()).isEqualTo(RemainderDisposition.CANCELLED);
                assertThat(row.otherDisposition()).isEqualTo(RemainderDisposition.CARRIED_FORWARD);
            });
            assertThat(diff.period().capacityDeltaCents()).isZero();
        }

        @Test
        @DisplayName("PeriodReplay.run is the same call the live path makes")
        void runDelegatesToTheEngine() {
            assertThat(PeriodReplay.run(Fixtures.workedExample()).resultDigest())
                    .isEqualTo(DealingPeriodEngine.run(Fixtures.workedExample()).resultDigest());
        }
    }

    @Nested
    @DisplayName("per-investor statement")
    class Statement {

        @Test
        @DisplayName("C's statement reproduces the §7 wording exactly")
        void proRatedStatement() {
            PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample());
            AllocationStatement statement = Statements.forInvestor(result, "C", Policy.defaults());

            assertThat(statement.periodId()).isEqualTo("2026Q4");
            assertThat(statement.investorId()).isEqualTo("C");
            assertThat(statement.requestedUnits()).isEqualTo(Units.ofWhole(10_001));
            assertThat(statement.allocatedUnits()).isEqualTo(Units.ofMicro(6_250_546_868L));
            assertThat(statement.payout()).isEqualTo(Money.ofCents(6_250_546L));
            assertThat(statement.closingHolding()).isEqualTo(Units.ofMicro(3_750_453_132L));
            assertThat(statement.closingHoldingValue()).isEqualTo(Money.ofCents(3_750_453L));
            assertThat(statement.compulsoryCandidate()).isFalse();
            assertThat(statement.notes()).isEmpty();

            assertThat(statement.narrative()).isEqualTo(
                    "You requested 10001.000000 units. "
                            + "Demand this period was 80001.000000 units against capacity of "
                            + "50000.000000 units (5% cap), so every request was filled at 62.4992%. "
                            + "You received 6250.546868 units at $10.000000, a payment of $62505.46. "
                            + "Your remaining 3750.453132 units were cancelled from the request; "
                            + "you may resubmit next period. "
                            + "Your holding after this period is 3750.453132 units, valued at "
                            + "$37504.53 at the same net asset value per unit.");
        }

        @Test
        @DisplayName("an undersubscribed period says every request filled in full")
        void fullyFilledStatement() {
            PeriodResult result = DealingPeriodEngine.run(Fixtures.withRequests(List.of(
                    RedemptionRequest.of("REQ-A", "A", Units.ofWhole(20_000), 1L))));

            String narrative = Statements.forInvestor(result, "A", Policy.defaults()).narrative();

            assertThat(narrative)
                    .contains("so every request was filled in full")
                    .contains("You received 20000.000000 units at $10.000000")
                    .doesNotContain("cancelled")
                    .doesNotContain("%.");
        }

        @Test
        @DisplayName("a carried-forward remainder says it stays in the queue")
        void carryForwardStatement() {
            Policy carryForward = Policy.builder(2)
                    .fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD).build();
            PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample(carryForward));

            assertThat(Statements.forInvestor(result, "C", carryForward).narrative())
                    .contains("stay in the queue and will be filled ahead of new requests next period");
        }

        @Test
        @DisplayName("a liquidity-limited period explains that the sleeve, not the cap, bound it")
        void liquidityLimitedStatement() {
            PeriodResult result = DealingPeriodEngine.run(
                    Fixtures.liquidityConstrained(Fixtures.workedExampleRequests()));

            assertThat(Statements.forInvestor(result, "A", Policy.defaults()).narrative())
                    .contains("Capacity was set by what the fund could raise from its liquid assets")
                    .contains("below the fund's buffer");
        }

        @Test
        @DisplayName("a flagged investor is told their holding is below the minimum")
        void compulsoryStatement() {
            Fund fund = Fund.of("min-holding", Money.ofDollars(9_000_000),
                    Fixtures.workedExampleSleeve(), List.of(
                            Investor.of("A", Units.ofWhole(100_000)),
                            Investor.of("D", Units.ofWhole(3_000)),
                            Investor.of("Z", Units.ofWhole(897_000))));

            PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                    Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund, List.of(
                            RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L).asFullExit(),
                            RedemptionRequest.of("REQ-D", "D", Units.ofWhole(3_000), 2L).asFullExit()),
                    List.of(), Policy.defaults()));

            AllocationStatement statement = Statements.forInvestor(result, "D", Policy.defaults());

            assertThat(statement.compulsoryCandidate()).isTrue();
            assertThat(statement.narrative())
                    .contains("below the fund's minimum")
                    .contains("flagged for compulsory redemption and will be given priority next period");
        }

        @Test
        @DisplayName("a gated outlook is added as a note for the whole fund")
        void gateNote() {
            Sleeve thinSleeve = Sleeve.of(
                    SleevePosition.of(AssetClass.CASH, Money.ofDollars(250_000), Rate.ZERO),
                    SleevePosition.of(AssetClass.LIQUID_LOAN, Money.ofDollars(300_000), Rate.ofPercent(3)));
            Fund fund = Fund.of("thin", Money.ofDollars(9_450_000), thinSleeve, List.of(
                    Investor.of("A", Units.ofWhole(100_000)),
                    Investor.of("Z", Units.ofWhole(900_000))));

            PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                    Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund,
                    List.of(RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L).asFullExit()),
                    List.of(), Policy.defaults()));

            AllocationStatement statement = Statements.forInvestor(result, "A", Policy.defaults());
            if (result.gate().gatesNextPeriod()) {
                assertThat(statement.notes()).hasSize(1);
                assertThat(statement.narrative()).contains("next period's redemptions may be limited");
            } else {
                assertThat(statement.notes()).isEmpty();
            }
        }

        @Test
        @DisplayName("statements for a whole period come back in investor-id order")
        void statementsForAPeriod() {
            PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample());

            assertThat(Statements.forPeriod(result, Policy.defaults()))
                    .extracting(AllocationStatement::investorId)
                    .containsExactly("A", "B", "C");
        }
    }
}
