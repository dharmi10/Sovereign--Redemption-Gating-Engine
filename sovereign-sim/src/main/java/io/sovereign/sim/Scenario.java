package io.sovereign.sim;

import java.util.List;

/**
 * A multi-period stress scenario, loaded from YAML.
 *
 * <p>Every number here is explicit. There is no random source, no seed and no Monte Carlo: a
 * scenario is reviewable line by line, and its golden output can be checked by hand once and then
 * frozen by digest. Randomness would undermine the only claim the simulator makes, which is that
 * what it reports is exactly what the engine would do.
 *
 * <p>Per-period fields are lists. A list shorter than {@code periods} repeats its last value, so a
 * scenario that holds a condition steady for six periods states it once.
 */
public record Scenario(
        String name,
        String description,
        int periods,
        int policyVersion,
        FundSetup fund,
        List<Integer> redemptionDemandPctNavBasisPoints,
        List<Integer> demandConcentrationPermille,
        List<Integer> subscriptionInflowPctNavBasisPoints,
        List<Integer> illiquidMarkChangeBasisPoints,
        List<Integer> couponYieldAnnualBasisPoints,
        List<Integer> principalRepaymentBasisPoints,
        List<Integer> haircutMultiplierPermille,
        List<Integer> settlementDelayDays,
        List<Integer> overRequestFactorPermille,
        Integer antiDilutionLevyPermille,
        boolean carryForward) {

    /** The fund the scenario starts from. */
    public record FundSetup(
            String fundId,
            int investorCount,
            long totalUnitsWhole,
            long navPerUnitMicro,
            int sleeveSharePermille,
            int cashShareOfSleevePermille,
            int tbillShareOfSleevePermille,
            int tbillHaircutBasisPoints,
            int loanHaircutBasisPoints,
            long minimumHoldingCents) {
    }

    /**
     * The value of a per-period field in a given period. A list shorter than the scenario repeats
     * its last entry; an empty list is zero.
     */
    public int at(List<Integer> series, int period) {
        if (series == null || series.isEmpty()) {
            return 0;
        }
        return series.get(Math.min(period, series.size() - 1));
    }

    /**
     * The share of the realised haircut cost recharged to redeemers, in parts per thousand.
     * Absent or zero means no levy, which is the default policy and what every bundled scenario
     * uses; a scenario sets it to compare the two under the same stress.
     */
    public int levyPermille() {
        return antiDilutionLevyPermille == null ? 0 : antiDilutionLevyPermille;
    }

    public Scenario {
        if (periods < 1) {
            throw new IllegalArgumentException("a scenario needs at least one period, had " + periods);
        }
        if (fund == null) {
            throw new IllegalArgumentException("scenario " + name + " has no fund setup");
        }
    }
}
