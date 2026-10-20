package io.sovereign.sim;

import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The golden scenario tests of §9.
 *
 * <p>Each bundled scenario has a committed canonical output and a digest. CI recomputes both and
 * fails if either changed, so determinism is a regression test rather than a claim. A deliberate
 * behavioural change means updating the golden file in the same commit — which is exactly the
 * point: the diff a reviewer sees is the behaviour that changed, in numbers.
 *
 * <p>Run with {@code -Dsovereign.golden.write=true} to regenerate, after reviewing the diff by
 * hand. There is no automatic regeneration: a test that silently rewrites its own expectation is
 * not a test.
 */
class GoldenScenarioTest {

    private static final Path GOLDEN_DIR = findGoldenDir();
    private static final boolean WRITE = Boolean.getBoolean("sovereign.golden.write");

    @ParameterizedTest(name = "{0} reproduces its committed golden output")
    @ValueSource(strings = {"baseline", "adverse", "severe"})
    void goldenOutputIsStable(String scenarioName) throws IOException {
        Scenario scenario = ScenarioLoader.bundled(scenarioName);
        SimulationResult result = SimulationRunner.run(scenario, Policy.defaults());

        Path goldenFile = GOLDEN_DIR.resolve(scenarioName + ".json");
        Path digestFile = GOLDEN_DIR.resolve(scenarioName + ".digest");

        if (WRITE) {
            Files.createDirectories(GOLDEN_DIR);
            Files.writeString(goldenFile, result.canonicalJson(), StandardCharsets.UTF_8);
            Files.writeString(digestFile, result.digest() + "\n", StandardCharsets.UTF_8);
            Files.writeString(GOLDEN_DIR.resolve(scenarioName + ".csv"), result.toCsv(),
                    StandardCharsets.UTF_8);
        }

        assertThat(goldenFile)
                .as("golden output for %s; regenerate with -Dsovereign.golden.write=true "
                        + "and review the diff before committing", scenarioName)
                .exists();

        assertThat(Files.readString(digestFile, StandardCharsets.UTF_8).trim())
                .as("determinism digest for %s", scenarioName)
                .isEqualTo(result.digest());

        assertThat(result.canonicalJson())
                .as("canonical output for %s", scenarioName)
                .isEqualTo(Files.readString(goldenFile, StandardCharsets.UTF_8));
    }

    @ParameterizedTest(name = "{0} is deterministic across two runs in the same JVM")
    @ValueSource(strings = {"baseline", "adverse", "severe"})
    void runningTwiceGivesTheSameDigest(String scenarioName) {
        Scenario scenario = ScenarioLoader.bundled(scenarioName);
        SimulationResult first = SimulationRunner.run(scenario, Policy.defaults());
        SimulationResult second = SimulationRunner.run(scenario, Policy.defaults());

        assertThat(second.digest()).isEqualTo(first.digest());
        assertThat(second.canonicalJson()).isEqualTo(first.canonicalJson());
    }

    @Test
    @DisplayName("baseline never gates: demand stays within the cap in every period")
    void baselineNeverGates() {
        SimulationResult result = SimulationRunner.run(
                ScenarioLoader.bundled("baseline"), Policy.defaults());

        assertThat(result.periods()).hasSize(6);
        assertThat(result.periods()).allSatisfy(period ->
                assertThat(period.gateState())
                        .as("period %d gate state", period.period())
                        .isEqualTo("OPEN"));
        assertThat(result.summary().cumulativeUnmetDemand().isZero()).isTrue();
        assertThat(result.summary().firstGatedNextPeriod()).isEmpty();
    }

    @Test
    @DisplayName("adverse pro-rates from the first period and never fills demand in full")
    void adverseProRates() {
        SimulationResult result = SimulationRunner.run(
                ScenarioLoader.bundled("adverse"), Policy.defaults());

        assertThat(result.periods().get(0).gateState())
                .as("demand of 700bp against a 500bp cap must pro-rate immediately")
                .isIn("PRORATED_BY_CAP", "LIMITED_BY_LIQUIDITY");
        assertThat(result.summary().cumulativeUnmetDemand().isPositive()).isTrue();
        assertThat(result.summary().cumulativeHaircutCost().isPositive())
                .as("funding redemptions from the sleeve costs something")
                .isTrue();
    }

    @Test
    @DisplayName("severe ends up limited by liquidity, not merely by the cap")
    void severeRunsOutOfLiquidity() {
        SimulationResult result = SimulationRunner.run(
                ScenarioLoader.bundled("severe"), Policy.defaults());

        assertThat(result.periods()).hasSize(8);
        assertThat(result.periods().stream().map(PeriodReport::gateState))
                .as("a run on the fund must at some point exhaust the liquid sleeve")
                .contains("LIMITED_BY_LIQUIDITY");
        assertThat(result.summary().finalQueueSize().isPositive())
                .as("carry-forward mode leaves a queue behind")
                .isTrue();
    }

    @Test
    @DisplayName("the same scenario under two fairness modes gives different outcomes")
    void fairnessModesDiffer() {
        Scenario severe = ScenarioLoader.bundled("severe");

        SimulationResult carryForward = SimulationRunner.run(severe, Policy.defaults());
        SimulationResult cancel = SimulationRunner.run(
                new Scenario(severe.name(), severe.description(), severe.periods(), 2, severe.fund(),
                        severe.redemptionDemandPctNavBasisPoints(), severe.demandConcentrationPermille(),
                        severe.subscriptionInflowPctNavBasisPoints(), severe.illiquidMarkChangeBasisPoints(),
                        severe.couponYieldAnnualBasisPoints(), severe.principalRepaymentBasisPoints(),
                        severe.haircutMultiplierPermille(), severe.settlementDelayDays(),
                        severe.overRequestFactorPermille(), severe.antiDilutionLevyPermille(), false),
                Policy.builder(2).fairnessMode(FairnessMode.PRO_RATA_CANCEL).build());

        assertThat(cancel.digest())
                .as("cancelling remainders and queueing them cannot produce the same trajectory")
                .isNotEqualTo(carryForward.digest());
        assertThat(cancel.summary().finalQueueSize().isZero())
                .as("nothing queues under PRO_RATA_CANCEL")
                .isTrue();
    }

    /**
     * The levy compared against no levy over a whole stressed run.
     *
     * <p>Within any one period the levy moves the cost and nothing else: the same investors are
     * allocated the same units, and the charge exactly covers the haircut. Across periods it does
     * more than that, and the simulator is what shows it — the levy stays in the sleeve, so the
     * fund enters each later period with more cash, sells fewer loans, and pays a smaller haircut.
     * Over the adverse run the levied fund's cumulative cost of funding is lower than the
     * unlevied fund's. That is not a rounding artefact; it is the compounding benefit of not
     * leaking value out of the sleeve every quarter, and it is the argument for the policy.
     */
    @Test
    @DisplayName("an anti-dilution levy moves the cost within a period and lowers it across the run")
    void theLevyMovesTheCostAndCompounds() {
        Scenario adverse = ScenarioLoader.bundled("adverse");

        SimulationResult without = SimulationRunner.run(adverse, Policy.defaults());
        SimulationResult with = SimulationRunner.run(
                withLevy(adverse, 1_000), Policy.builder(2).build());

        assertThat(with.summary().cumulativeLevyCharged())
                .as("a levy at 100% recovers the whole cost of funding its own run")
                .isEqualTo(with.summary().cumulativeHaircutCost());
        assertThat(without.summary().cumulativeLevyCharged()).isEqualTo(
                io.sovereign.domain.money.Money.ZERO);

        assertThat(with.summary().cumulativeHaircutCost().isLessThan(
                without.summary().cumulativeHaircutCost()))
                .as("retaining the levy leaves more cash in the sleeve, so later periods sell less: "
                        + "%s levied against %s unlevied",
                        with.summary().cumulativeHaircutCost(),
                        without.summary().cumulativeHaircutCost())
                .isTrue();

        // The first period opens on the same fund under both policies, so it isolates the effect
        // of the levy from the effect of the cash it leaves behind.
        PeriodReport firstWithout = without.periods().get(0);
        PeriodReport firstWith = with.periods().get(0);
        assertThat(firstWith.demandUnits()).isEqualTo(firstWithout.demandUnits());
        assertThat(firstWith.capacityUnits()).isEqualTo(firstWithout.capacityUnits());
        assertThat(firstWith.gateState()).isEqualTo(firstWithout.gateState());
        assertThat(firstWith.payouts()).isEqualTo(firstWithout.payouts());
        assertThat(firstWith.haircutCost()).isEqualTo(firstWithout.haircutCost());
        assertThat(firstWith.levyCharged()).isEqualTo(firstWithout.haircutCost());

        assertThat(firstWithout.dilutionBorneByRemaining().isPositive())
                .as("without a levy the remaining investors bear the cost")
                .isTrue();
        assertThat(with.periods()).allSatisfy(period ->
                assertThat(period.dilutionBorneByRemaining())
                        .as("period %d leaves nothing for the remaining investors to bear",
                                period.period())
                        .isEqualTo(io.sovereign.domain.money.Money.ZERO));
    }

    private static Scenario withLevy(Scenario scenario, int permille) {
        return new Scenario(scenario.name(), scenario.description(), scenario.periods(), 2,
                scenario.fund(), scenario.redemptionDemandPctNavBasisPoints(),
                scenario.demandConcentrationPermille(), scenario.subscriptionInflowPctNavBasisPoints(),
                scenario.illiquidMarkChangeBasisPoints(), scenario.couponYieldAnnualBasisPoints(),
                scenario.principalRepaymentBasisPoints(), scenario.haircutMultiplierPermille(),
                scenario.settlementDelayDays(), scenario.overRequestFactorPermille(), permille,
                scenario.carryForward());
    }

    /** Walks up from the module directory to the repository root, where {@code golden/} lives. */
    private static Path findGoldenDir() {
        Path candidate = Paths.get("").toAbsolutePath();
        for (int depth = 0; depth < 4; depth++) {
            Path golden = candidate.resolve("golden");
            if (Files.isDirectory(golden)) {
                return golden;
            }
            candidate = candidate.getParent();
            if (candidate == null) {
                break;
            }
        }
        return Paths.get("").toAbsolutePath().getParent().resolve("golden");
    }
}
