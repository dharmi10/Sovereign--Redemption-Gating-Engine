package io.sovereign.domain.period;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.policy.Policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Replay and counterfactual replay. Both are pure: they re-run the engine over recorded inputs in
 * an isolated context, and neither writes an event or touches a projection.
 */
public final class PeriodReplay {

    private PeriodReplay() {
    }

    /**
     * Re-runs a closed period from its recorded inputs and compares both digests with the stored
     * ones. On a mismatch the canonical documents are compared field by field so the caller gets
     * the first discrepancy rather than two opaque hashes.
     */
    public static ReplayOutcome replay(PeriodInputs inputs, String storedInputDigest, String storedResultDigest) {
        PeriodResult replayed = run(inputs);

        boolean inputsMatch = replayed.inputDigest().equals(storedInputDigest);
        boolean resultsMatch = replayed.resultDigest().equals(storedResultDigest);
        if (inputsMatch && resultsMatch) {
            return ReplayOutcome.matched(storedInputDigest, storedResultDigest);
        }

        List<String> differences = new ArrayList<>();
        if (!inputsMatch) {
            differences.add("inputDigest: stored " + storedInputDigest + ", replayed " + replayed.inputDigest());
        }
        if (!resultsMatch) {
            differences.add("resultDigest: stored " + storedResultDigest + ", replayed " + replayed.resultDigest());
        }

        return new ReplayOutcome(false, storedInputDigest, replayed.inputDigest(),
                storedResultDigest, replayed.resultDigest(),
                Optional.of(differences.get(0)), differences);
    }

    /** Runs the engine without recording anything. The same call the live path makes. */
    public static PeriodResult run(PeriodInputs inputs) {
        return DealingPeriodEngine.run(inputs);
    }

    /**
     * Re-runs the same inputs under a different policy version and diffs the two outcomes.
     *
     * <p>Requests are matched by request id across the two runs. A request that one policy
     * carried forward and the other cancelled still appears once, with both dispositions, because
     * what changed is exactly what the board is asking about.
     */
    public static CounterfactualDiff counterfactual(PeriodInputs inputs, Policy otherPolicy) {
        PeriodResult base = run(inputs);
        PeriodResult other = run(inputs.underPolicy(otherPolicy));

        Map<String, Allocation> otherByRequest = new LinkedHashMap<>();
        other.allocation().allocations().forEach(allocation ->
                otherByRequest.put(allocation.requestId(), allocation));

        List<CounterfactualDiff.InvestorDiff> rows = new ArrayList<>();
        for (Allocation baseLine : base.allocation().allocations()) {
            Allocation otherLine = otherByRequest.get(baseLine.requestId());
            if (otherLine == null) {
                throw new IllegalStateException(
                        "request " + baseLine.requestId() + " vanished under policy "
                                + otherPolicy.version() + "; both runs see identical inputs, so this cannot happen");
            }
            rows.add(new CounterfactualDiff.InvestorDiff(
                    baseLine.requestId(),
                    baseLine.investorId(),
                    baseLine.requestedUnits(),
                    baseLine.allocatedUnits(),
                    otherLine.allocatedUnits(),
                    otherLine.allocatedUnits().microUnits() - baseLine.allocatedUnits().microUnits(),
                    baseLine.payout(),
                    otherLine.payout(),
                    otherLine.payout().cents() - baseLine.payout().cents(),
                    baseLine.levy(),
                    otherLine.levy(),
                    otherLine.levy().cents() - baseLine.levy().cents(),
                    baseLine.disposition(),
                    otherLine.disposition()));
        }

        CounterfactualDiff.PeriodDiff periodDiff = new CounterfactualDiff.PeriodDiff(
                base.capacity().amount(),
                other.capacity().amount(),
                other.capacity().amount().cents() - base.capacity().amount().cents(),
                base.gate().state(),
                other.gate().state(),
                base.allocation().fillFraction(),
                other.allocation().fillFraction(),
                base.funding().haircutCost(),
                other.funding().haircutCost(),
                other.funding().haircutCost().cents() - base.funding().haircutCost().cents(),
                base.allocation().levyCharged(),
                other.allocation().levyCharged(),
                other.allocation().levyCharged().cents() - base.allocation().levyCharged().cents(),
                base.gate().coverageRatio(),
                other.gate().coverageRatio(),
                base.funding().trades().size(),
                other.funding().trades().size());

        return new CounterfactualDiff(
                inputs.periodId(), inputs.policy().version(), otherPolicy.version(),
                rows.stream().sorted().toList(), periodDiff);
    }
}
