package io.sovereign.app.api;

import io.sovereign.app.command.PolicyCommands;
import io.sovereign.domain.policy.Policy;
import io.sovereign.sim.PeriodReport;
import io.sovereign.sim.Scenario;
import io.sovereign.sim.ScenarioLoader;
import io.sovereign.sim.SimulationResult;
import io.sovereign.sim.SimulationRunner;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Running the multi-period liquidity simulator.
 *
 * <p>Deliberately not idempotency-keyed and not transactional: the simulator writes nothing. It
 * drives the same domain engine the live API does, in memory, and hands back a trajectory. That is
 * why it is safe to expose on a running system and why its answers are worth something — there is
 * no separate model of the fund to drift out of step.
 */
@RestController
@RequestMapping("/simulations")
public class SimulationController {

    private final PolicyCommands policies;

    public SimulationController(PolicyCommands policies) {
        this.policies = policies;
    }

    @GetMapping("/scenarios")
    public List<String> scenarios() {
        return ScenarioLoader.bundledNames();
    }

    /**
     * Runs a bundled scenario, optionally under a second policy version so the two trajectories
     * can be compared — pro-rata cancel against carry-forward in {@code severe}, for instance.
     */
    @PostMapping("/{scenarioName}")
    public SimulationView runBundled(
            @PathVariable String scenarioName,
            @RequestParam(required = false) Integer policyVersion,
            @RequestParam(required = false) Integer comparePolicyVersion) {

        Scenario scenario = loadBundled(scenarioName);
        SimulationResult primary = SimulationRunner.run(scenario, policyFor(policyVersion));

        SimulationView compared = comparePolicyVersion == null ? null
                : SimulationView.of(SimulationRunner.run(scenario, policyFor(comparePolicyVersion)), null);

        return SimulationView.of(primary, compared);
    }

    /** Runs a scenario supplied inline as YAML, for an analyst exploring a what-if. */
    @PostMapping(consumes = "application/yaml")
    public SimulationView runInline(
            @RequestBody String yaml,
            @RequestParam(required = false) Integer policyVersion) {

        return SimulationView.of(
                SimulationRunner.run(ScenarioLoader.fromYaml(yaml), policyFor(policyVersion)), null);
    }

    /** The same trajectory as CSV, for charting. */
    @GetMapping(value = "/{scenarioName}.csv", produces = MediaType.TEXT_PLAIN_VALUE)
    public String csv(@PathVariable String scenarioName,
                      @RequestParam(required = false) Integer policyVersion) {
        return SimulationRunner.run(loadBundled(scenarioName), policyFor(policyVersion)).toCsv();
    }

    private Scenario loadBundled(String scenarioName) {
        if (!ScenarioLoader.bundledNames().contains(scenarioName)) {
            throw new SovereignException(SovereignProblem.SCENARIO_NOT_FOUND,
                    "no bundled scenario named " + scenarioName)
                    .with("available", ScenarioLoader.bundledNames());
        }
        return ScenarioLoader.bundled(scenarioName);
    }

    /**
     * A published policy version, or the §4 defaults when none is named. Falling back to the
     * defaults rather than requiring a published policy means the simulator works on a fresh
     * database, which is what makes it a useful first thing to try.
     */
    private Policy policyFor(Integer policyVersion) {
        if (policyVersion == null) {
            return Policy.defaults();
        }
        return policies.read(policyVersion);
    }

    public record SimulationView(
            String scenario,
            int policyVersion,
            List<PeriodView> periods,
            SummaryView summary,
            String digest,
            SimulationView comparedWith) {

        static SimulationView of(SimulationResult result, SimulationView comparedWith) {
            return new SimulationView(
                    result.scenarioName(),
                    result.policyVersion(),
                    result.periods().stream().map(PeriodView::of).toList(),
                    SummaryView.of(result.summary()),
                    result.digest(),
                    comparedWith);
        }
    }

    public record PeriodView(
            int period,
            String periodId,
            ApiDtos.MoneyView strikeNav,
            String navPerUnit,
            ApiDtos.UnitsView demandUnits,
            ApiDtos.UnitsView capacityUnits,
            ApiDtos.MoneyView capacityAmount,
            ApiDtos.RateView fillFraction,
            String gateState,
            String gateSignal,
            ApiDtos.MoneyView cash,
            ApiDtos.MoneyView tbills,
            ApiDtos.MoneyView liquidLoans,
            ApiDtos.MoneyView illiquidBook,
            ApiDtos.MoneyView haircutCost,
            ApiDtos.MoneyView couponInflow,
            ApiDtos.MoneyView principalInflow,
            ApiDtos.MoneyView subscriptionInflow,
            ApiDtos.MoneyView payouts,
            ApiDtos.MoneyView levyCharged,
            ApiDtos.MoneyView dilutionBorneByRemaining,
            ApiDtos.RateView coverageRatio,
            ApiDtos.UnitsView queueSize,
            ApiDtos.UnitsView unmetDemand,
            String resultDigest) {

        static PeriodView of(PeriodReport report) {
            return new PeriodView(
                    report.period(), report.periodId(),
                    ApiDtos.MoneyView.of(report.strikeNav()),
                    report.navPerUnit().toPlainString(),
                    ApiDtos.UnitsView.of(report.demandUnits()),
                    ApiDtos.UnitsView.of(report.capacityUnits()),
                    ApiDtos.MoneyView.of(report.capacityAmount()),
                    ApiDtos.RateView.of(report.fillFraction()),
                    report.gateState(), report.gateSignal(),
                    ApiDtos.MoneyView.of(report.cash()),
                    ApiDtos.MoneyView.of(report.tbills()),
                    ApiDtos.MoneyView.of(report.liquidLoans()),
                    ApiDtos.MoneyView.of(report.illiquidBook()),
                    ApiDtos.MoneyView.of(report.haircutCost()),
                    ApiDtos.MoneyView.of(report.couponInflow()),
                    ApiDtos.MoneyView.of(report.principalInflow()),
                    ApiDtos.MoneyView.of(report.subscriptionInflow()),
                    ApiDtos.MoneyView.of(report.payouts()),
                    ApiDtos.MoneyView.of(report.levyCharged()),
                    ApiDtos.MoneyView.of(report.dilutionBorneByRemaining()),
                    ApiDtos.RateView.of(report.coverageRatio()),
                    ApiDtos.UnitsView.of(report.queueSize()),
                    ApiDtos.UnitsView.of(report.unmetDemand()),
                    report.resultDigest());
        }
    }

    public record SummaryView(
            Integer firstWarnPeriod,
            Integer firstGatedNextPeriod,
            ApiDtos.MoneyView cumulativeHaircutCost,
            ApiDtos.MoneyView cumulativeLevyCharged,
            ApiDtos.UnitsView cumulativeUnmetDemand,
            ApiDtos.UnitsView finalQueueSize,
            ApiDtos.RateView finalCoverageRatio,
            ApiDtos.MoneyView finalNav,
            String finalNavPerUnit) {

        static SummaryView of(SimulationResult.Summary summary) {
            return new SummaryView(
                    summary.firstWarnPeriod().orElse(null),
                    summary.firstGatedNextPeriod().orElse(null),
                    ApiDtos.MoneyView.of(summary.cumulativeHaircutCost()),
                    ApiDtos.MoneyView.of(summary.cumulativeLevyCharged()),
                    ApiDtos.UnitsView.of(summary.cumulativeUnmetDemand()),
                    ApiDtos.UnitsView.of(summary.finalQueueSize()),
                    ApiDtos.RateView.of(summary.finalCoverageRatio()),
                    ApiDtos.MoneyView.of(summary.finalNav()),
                    summary.finalNavPerUnit());
        }
    }
}
