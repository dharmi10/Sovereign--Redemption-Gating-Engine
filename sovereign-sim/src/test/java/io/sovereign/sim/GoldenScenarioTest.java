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
                        severe.overRequestFactorPermille(), false),
                Policy.builder(2).fairnessMode(FairnessMode.PRO_RATA_CANCEL).build());

        assertThat(cancel.digest())
                .as("cancelling remainders and queueing them cannot produce the same trajectory")
                .isNotEqualTo(carryForward.digest());
        assertThat(cancel.summary().finalQueueSize().isZero())
                .as("nothing queues under PRO_RATA_CANCEL")
                .isTrue();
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
