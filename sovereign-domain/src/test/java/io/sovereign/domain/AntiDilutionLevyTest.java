package io.sovereign.domain;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.dilution.AntiDilutionLevy;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.period.CounterfactualDiff;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodReplay;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.recon.ConservationChecks;
import io.sovereign.domain.statement.AllocationStatement;
import io.sovereign.domain.statement.Statements;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The anti-dilution levy of §2, charged on the worked example of §5 so that every figure can be
 * checked by hand against the numbers already established by T01.
 *
 * <p>T01 funds $499,999.98 of payouts at a realised haircut cost of $7,731.96. With the levy at
 * 100% that whole cost is recharged to A, B and C in proportion to what each was paid, and the
 * investors who stayed in the fund bear nothing. Which is the entire argument for the policy, and
 * the reason the dilution report and the levy are two views of one number.
 */
class AntiDilutionLevyTest {

    /** T01's policy with the levy turned fully on. */
    private static Policy fullLevy() {
        return Policy.builder(2).antiDilutionLevy(Rate.ONE).build();
    }

    private static PeriodResult runWithFullLevy() {
        return DealingPeriodEngine.run(Fixtures.workedExample(fullLevy()));
    }

    @Test
    @DisplayName("the default policy charges no levy, so nothing about T01 changes")
    void offByDefault() {
        assertThat(Policy.defaults().antiDilutionLevy()).isEqualTo(Rate.ZERO);
        assertThat(Policy.defaults().chargesAntiDilutionLevy()).isFalse();

        PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample());

        assertThat(result.allocation().levyCharged()).isEqualTo(Money.ZERO);
        assertThat(result.allocation().totalNetPayout()).isEqualTo(result.allocation().totalPayout());
        assertThat(result.allocation().allocations()).allSatisfy(allocation -> {
            assertThat(allocation.levy()).isEqualTo(Money.ZERO);
            assertThat(allocation.netPayout()).isEqualTo(allocation.payout());
        });
        assertThat(result.dilution().costBorneByRemainingInvestors())
                .as("without a levy the whole cost falls on the investors who stayed")
                .isEqualTo(Money.ofCents(773_196));
        assertThat(result.dilution().fullyRecovered()).isFalse();
    }

    @Nested
    @DisplayName("charged at 100% on the worked example")
    class OnTheWorkedExample {

        private final PeriodResult result = runWithFullLevy();

        @Test
        @DisplayName("the levy recovers exactly the realised haircut cost, to the cent")
        void recoversTheWholeCost() {
            assertThat(result.funding().haircutCost()).isEqualTo(Money.ofCents(773_196));
            assertThat(result.allocation().levyCharged()).isEqualTo(Money.ofCents(773_196));
            assertThat(result.dilution().costBorneByRemainingInvestors()).isEqualTo(Money.ZERO);
            assertThat(result.dilution().navPerUnitImpact()).isZero();
            assertThat(result.dilution().fullyRecovered()).isTrue();
        }

        /**
         * Pro rata to each payout, floored, with the two leftover cents going to the largest
         * fractional remainders — C's and B's — exactly as §4 requires of every split.
         */
        @Test
        @DisplayName("each redeemer is charged their share, the leftover cents by largest remainder")
        void chargedProRataToThePayout() {
            List<Allocation> lines = result.allocation().allocations();

            assertThat(lines).extracting(Allocation::requestId, Allocation::payout,
                            Allocation::levy, Allocation::netPayout)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("REQ-A",
                                    Money.ofCents(24_999_687), Money.ofCents(386_593), Money.ofCents(24_613_094)),
                            org.assertj.core.groups.Tuple.tuple("REQ-B",
                                    Money.ofCents(18_749_765), Money.ofCents(289_945), Money.ofCents(18_459_820)),
                            org.assertj.core.groups.Tuple.tuple("REQ-C",
                                    Money.ofCents(6_250_546), Money.ofCents(96_658), Money.ofCents(6_153_888)));

            Money levies = lines.stream().map(Allocation::levy).reduce(Money.ZERO, Money::plus);
            assertThat(levies)
                    .as("the charges sum to the levy, with nothing lost to rounding")
                    .isEqualTo(result.allocation().levyCharged());
        }

        @Test
        @DisplayName("the fund pays out net and keeps the levy as cash")
        void theLevyStaysInTheFund() {
            assertThat(result.allocation().totalPayout()).isEqualTo(Money.ofCents(49_999_998));
            assertThat(result.allocation().totalNetPayout()).isEqualTo(Money.ofCents(49_226_802));

            // Funding raised the gross payout; the levy was withheld, so cash closes above the
            // $200,000 it would have closed at without one.
            assertThat(result.closingFund().sleeve().marketValueOf(AssetClass.CASH))
                    .isEqualTo(Money.ofCents(20_773_196));
        }

        @Test
        @DisplayName("allocations, capacity and the gate are untouched by the levy")
        void allocationIsUnaffected() {
            PeriodResult without = DealingPeriodEngine.run(Fixtures.workedExample());

            assertThat(result.capacity()).isEqualTo(without.capacity());
            assertThat(result.gate().state()).isEqualTo(without.gate().state());
            assertThat(result.allocation().allocatedUnits()).isEqualTo(without.allocation().allocatedUnits());
            assertThat(result.allocation().totalPayout()).isEqualTo(without.allocation().totalPayout());
            assertThat(result.allocation().roundingResidual()).isEqualTo(without.allocation().roundingResidual());
            assertThat(result.funding().trades()).isEqualTo(without.funding().trades());
        }

        @Test
        @DisplayName("every conservation check still passes, cash included")
        void conservationHolds() {
            List<CheckResult> checks = ConservationChecks.runAll(Fixtures.workedExampleFund(), result);
            assertThat(ConservationChecks.allPassed(checks))
                    .as(checks.toString())
                    .isTrue();
        }

        @Test
        @DisplayName("the statement explains the levy and the net payment")
        void theStatementExplainsIt() {
            AllocationStatement statement = Statements.forInvestor(result, "C", fullLevy());

            assertThat(statement.levy()).isEqualTo(Money.ofCents(96_658));
            assertThat(statement.netPayout()).isEqualTo(Money.ofCents(6_153_888));
            assertThat(statement.narrative())
                    .contains("valued at $62505.46")
                    .contains("anti-dilution levy of $966.58")
                    .contains("the payment to you is $61538.88")
                    .contains("stays in the fund for the benefit of the investors who remain");
        }

        @Test
        @DisplayName("the digest moves when the levy does, so a levy run is never mistaken for a free one")
        void thePolicyChangesTheDigest() {
            PeriodResult without = DealingPeriodEngine.run(Fixtures.workedExample());
            assertThat(result.resultDigest()).isNotEqualTo(without.resultDigest());
            assertThat(result.inputDigest())
                    .as("the policy is part of the input digest")
                    .isNotEqualTo(without.inputDigest());
        }
    }

    @Test
    @DisplayName("a partial levy splits the cost between redeemers and remaining investors")
    void partialLevy() {
        Policy half = Policy.builder(3).antiDilutionLevy(Rate.ofPercent(50)).build();
        PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample(half));

        assertThat(result.allocation().levyCharged()).isEqualTo(Money.ofCents(386_598));
        assertThat(result.dilution().costBorneByRemainingInvestors()).isEqualTo(Money.ofCents(386_598));
        assertThat(result.dilution().haircutCost()).isEqualTo(Money.ofCents(773_196));
        assertThat(result.dilution().fullyRecovered()).isFalse();
        assertThat(ConservationChecks.allPassed(
                ConservationChecks.runAll(Fixtures.workedExampleFund(), result))).isTrue();
    }

    @Test
    @DisplayName("the counterfactual answers what the levy would have cost each investor")
    void counterfactualAgainstNoLevy() {
        CounterfactualDiff diff = PeriodReplay.counterfactual(Fixtures.workedExample(), fullLevy());

        assertThat(diff.period().baseLevyCharged()).isEqualTo(Money.ZERO);
        assertThat(diff.period().otherLevyCharged()).isEqualTo(Money.ofCents(773_196));
        assertThat(diff.period().levyChargedDeltaCents()).isEqualTo(773_196L);

        // The levy changes nothing about who got what, only about what they were paid for it.
        assertThat(diff.perInvestor()).allSatisfy(row -> {
            assertThat(row.allocatedUnitsDelta()).isZero();
            assertThat(row.payoutDeltaCents()).isZero();
        });
        assertThat(diff.perInvestor()).extracting(CounterfactualDiff.InvestorDiff::levyDeltaCents)
                .containsExactly(386_593L, 289_945L, 96_658L);
    }

    @Test
    @DisplayName("nothing is charged when there was no cost to recharge")
    void nothingToCharge() {
        // An all-cash sleeve has no haircut, so a levy at 100% still charges nothing.
        Policy policy = Policy.builder(4).antiDilutionLevy(Rate.ONE).build();
        PeriodResult result = DealingPeriodEngine.run(Fixtures.liquidityConstrained(policy));

        assertThat(result.funding().haircutCost()).isEqualTo(Money.ZERO);
        assertThat(result.allocation().levyCharged()).isEqualTo(Money.ZERO);
        assertThat(result.dilution().fullyRecovered()).isFalse();
    }

    @Test
    @DisplayName("an empty book, a zero target and a policy that is off are all no-ops")
    void degenerateCases() {
        Policy off = Policy.defaults();
        Policy on = Policy.builder(5).antiDilutionLevy(Rate.ONE).build();
        List<Allocation> none = List.of();

        assertThat(AntiDilutionLevy.charge(none, Money.ofDollars(1), Money.ofDollars(1), off).totalLevy())
                .isEqualTo(Money.ZERO);
        assertThat(AntiDilutionLevy.charge(none, Money.ZERO, Money.ofDollars(1), on).totalLevy())
                .as("no payouts, so nothing to charge against")
                .isEqualTo(Money.ZERO);
        assertThat(AntiDilutionLevy.charge(none, Money.ofDollars(1), Money.ZERO, on).totalLevy())
                .as("no haircut, so no cost to recharge")
                .isEqualTo(Money.ZERO);

        // A cost so small that the levy floors to nothing is charged as nothing, never as a cent.
        Policy tiny = Policy.builder(6).antiDilutionLevy(Rate.ofBasisPoints(1)).build();
        assertThat(AntiDilutionLevy.charge(none, Money.ofDollars(1), Money.ofCents(1), tiny).totalLevy())
                .isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("a levy may never exceed the payment it is withheld from")
    void neverExceedsThePayout() {
        assertThatThrownBy(() -> Allocation.of("REQ-A", "A",
                io.sovereign.domain.money.Units.ofWhole(10),
                io.sovereign.domain.money.Units.ofWhole(10),
                Money.ofDollars(100),
                io.sovereign.domain.money.Units.ZERO,
                io.sovereign.domain.allocation.RemainderDisposition.NONE,
                io.sovereign.domain.request.RequestTier.NEW,
                false).withLevy(Money.ofDollars(101)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds the payout");
    }

    @Test
    @DisplayName("a policy cannot levy more than the cost it is recovering")
    void policyValidation() {
        assertThatThrownBy(() -> Policy.builder(7).antiDilutionLevy(Rate.ofPercent(101)).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("may not exceed 100%");
    }
}
