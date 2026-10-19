package io.sovereign.domain.period;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.AllocationResult;
import io.sovereign.domain.capacity.Capacity;
import io.sovereign.domain.dilution.DilutionReport;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.funding.FundingPlan;
import io.sovereign.domain.gate.GateAssessment;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;

import java.util.List;
import java.util.Optional;

/**
 * Everything one dealing period decided. Immutable, fully derived from {@link PeriodInputs}, and
 * the sole input to the result digest, the statements, the dilution report and the reconciliation
 * checks.
 */
public record PeriodResult(
        String periodId,
        int policyVersion,
        Money strikeNav,
        NavPerUnit navPerUnit,
        Capacity capacity,
        AllocationResult allocation,
        FundingPlan funding,
        List<SubscriptionIssuance> subscriptions,
        GateAssessment gate,
        DilutionReport dilution,
        Fund closingFund,
        String inputDigest,
        String resultDigest) {

    public PeriodResult {
        subscriptions = List.copyOf(subscriptions);
    }

    public Units unitsRedeemed() {
        return allocation().allocatedUnits();
    }

    public Units unitsIssued() {
        return subscriptions.stream().map(SubscriptionIssuance::unitsIssued).reduce(Units.ZERO, Units::plus);
    }

    public Money subscriptionCash() {
        return subscriptions.stream().map(SubscriptionIssuance::cash).reduce(Money.ZERO, Money::plus);
    }

    public Money totalPayout() {
        return allocation().totalPayout();
    }

    public Optional<Allocation> allocationFor(String investorId) {
        return allocation().allocations().stream()
                .filter(allocation -> allocation.investorId().equals(investorId))
                .findFirst();
    }

    public List<Allocation> allocationsFor(String investorId) {
        return allocation().allocations().stream()
                .filter(allocation -> allocation.investorId().equals(investorId))
                .toList();
    }

    /** A copy carrying the two digests, which are computed after the rest of the result exists. */
    public PeriodResult withDigests(String newInputDigest, String newResultDigest) {
        return new PeriodResult(periodId, policyVersion, strikeNav, navPerUnit, capacity, allocation,
                funding, subscriptions, gate, dilution, closingFund, newInputDigest, newResultDigest);
    }
}
