package io.sovereign.sim;

import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A whole simulation run: every period, the summary of §8, and a digest over the canonical form.
 *
 * <p>The digest is the regression test. A golden copy of this document is committed, CI recomputes
 * it, and a mismatch fails the build — so a behavioural change has to be accepted deliberately, in
 * the same commit, where a reviewer can see it.
 */
public record SimulationResult(
        String scenarioName,
        int policyVersion,
        List<PeriodReport> periods,
        Summary summary,
        String digest) {

    public SimulationResult {
        periods = List.copyOf(periods);
    }

    /**
     * @param firstWarnPeriod      the first period whose coverage ratio fell below the warn level
     * @param firstGatedNextPeriod the first period that signalled a gate for the next one
     * @param cumulativeHaircutCost total cost of funding redemptions across the run
     * @param cumulativeLevyCharged the part of that cost recharged to redeemers by the levy
     * @param cumulativeUnmetDemand total units requested and not filled
     * @param finalCoverageRatio   where the fund ended up
     */
    public record Summary(
            Optional<Integer> firstWarnPeriod,
            Optional<Integer> firstGatedNextPeriod,
            Money cumulativeHaircutCost,
            Money cumulativeLevyCharged,
            Units cumulativeUnmetDemand,
            Units finalQueueSize,
            io.sovereign.domain.money.Rate finalCoverageRatio,
            Money finalNav,
            String finalNavPerUnit) {
    }

    public static SimulationResult of(String scenarioName, int policyVersion,
                                      List<PeriodReport> periods, Summary summary) {
        String canonical = canonical(scenarioName, policyVersion, periods, summary);
        return new SimulationResult(scenarioName, policyVersion, periods, summary,
                Digest.sha256(canonical));
    }

    /** The canonical JSON the digest is taken over, and the committed golden file's contents. */
    public String canonicalJson() {
        return canonical(scenarioName, policyVersion, periods, summary);
    }

    public String toCsv() {
        StringBuilder csv = new StringBuilder(PeriodReport.csvHeader()).append('\n');
        periods.forEach(period -> csv.append(period.toCsvRow()).append('\n'));
        return csv.toString();
    }

    private static String canonical(String scenarioName, int policyVersion,
                                    List<PeriodReport> periods, Summary summary) {
        List<CanonicalJson.Obj> rows = new ArrayList<>();
        for (PeriodReport period : periods) {
            rows.add(CanonicalJson.object()
                    .put("period", period.period())
                    .put("periodId", period.periodId())
                    .put("strikeNavCents", period.strikeNav().cents())
                    .put("navPerUnitMicro", period.navPerUnit().raw())
                    .put("demandUnitsMicro", period.demandUnits().microUnits())
                    .put("capacityUnitsMicro", period.capacityUnits().microUnits())
                    .put("capacityCents", period.capacityAmount().cents())
                    .put("fillFractionRaw", period.fillFraction().raw())
                    .put("gateState", period.gateState())
                    .put("gateSignal", period.gateSignal())
                    .put("cashCents", period.cash().cents())
                    .put("tbillCents", period.tbills().cents())
                    .put("liquidLoanCents", period.liquidLoans().cents())
                    .put("illiquidBookCents", period.illiquidBook().cents())
                    .put("haircutCostCents", period.haircutCost().cents())
                    .put("couponInflowCents", period.couponInflow().cents())
                    .put("principalInflowCents", period.principalInflow().cents())
                    .put("subscriptionInflowCents", period.subscriptionInflow().cents())
                    .put("payoutsCents", period.payouts().cents())
                    .put("levyChargedCents", period.levyCharged().cents())
                    .put("dilutionBorneCents", period.dilutionBorneByRemaining().cents())
                    .put("coverageRatioRaw", period.coverageRatio().raw())
                    .put("queueUnitsMicro", period.queueSize().microUnits())
                    .put("unmetDemandUnitsMicro", period.unmetDemand().microUnits())
                    .put("resultDigest", period.resultDigest()));
        }

        CanonicalJson.Obj summaryObj = CanonicalJson.object()
                .put("firstWarnPeriod", summary.firstWarnPeriod().orElse(-1))
                .put("firstGatedNextPeriod", summary.firstGatedNextPeriod().orElse(-1))
                .put("cumulativeHaircutCostCents", summary.cumulativeHaircutCost().cents())
                .put("cumulativeLevyChargedCents", summary.cumulativeLevyCharged().cents())
                .put("cumulativeUnmetDemandUnitsMicro", summary.cumulativeUnmetDemand().microUnits())
                .put("finalQueueUnitsMicro", summary.finalQueueSize().microUnits())
                .put("finalCoverageRatioRaw", summary.finalCoverageRatio().raw())
                .put("finalNavCents", summary.finalNav().cents())
                .put("finalNavPerUnit", summary.finalNavPerUnit());

        return CanonicalJson.object()
                .put("scenario", scenarioName)
                .put("policyVersion", policyVersion)
                .putArray("periods", rows)
                .put("summary", summaryObj)
                .render();
    }
}
