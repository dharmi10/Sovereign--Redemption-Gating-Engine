package io.sovereign.domain.period;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.AllocationEngine;
import io.sovereign.domain.allocation.AllocationResult;
import io.sovereign.domain.capacity.Capacity;
import io.sovereign.domain.capacity.CapacityCalculator;
import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.digest.PeriodDigests;
import io.sovereign.domain.dilution.AntiDilutionLevy;
import io.sovereign.domain.dilution.DilutionReport;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.funding.FundingPlan;
import io.sovereign.domain.funding.FundingWaterfall;
import io.sovereign.domain.gate.GateAssessment;
import io.sovereign.domain.gate.GateAssessor;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.request.SubscriptionRequest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One dealing period, start to finish, as a pure function: {@link PeriodInputs} in,
 * {@link PeriodResult} out.
 *
 * <p>The order of the steps is the whole design. Capacity is computed before allocation, so there
 * is no iteration anywhere: the engine never allocates and then discovers it cannot fund what it
 * allocated. Everything downstream — payouts, funding, the gate, the dilution report — is a
 * consequence of a number already fixed.
 *
 * <p>Both the live API and the multi-period simulator call this same method. There is no separate
 * model of the fund, so a simulated period is exactly what the engine would do in production.
 */
public final class DealingPeriodEngine {

    private DealingPeriodEngine() {
    }

    public static PeriodResult run(PeriodInputs inputs) {
        Fund openingFund = inputs.openingFund();
        NavPerUnit navPerUnit = inputs.navPerUnit();

        // Step 4: what the fund may pay, and what it can pay.
        Capacity capacity = CapacityCalculator.compute(
                inputs.strikeNav(), openingFund.sleeve(), navPerUnit, inputs.policy());

        // Steps 5 to 7: divide it up, floor every number, account for every residual.
        Map<String, Units> holdings = new HashMap<>();
        openingFund.investorsInIdOrder().forEach(investor -> holdings.put(investor.id(), investor.holding()));
        AllocationResult allocation = AllocationEngine.allocate(
                inputs.redemptions(), capacity.units(), navPerUnit, inputs.policy(), holdings);

        // Step 8: raise exactly the payouts, in waterfall order, without touching the buffer.
        FundingPlan funding = FundingWaterfall.raise(
                allocation.totalPayout(),
                inputs.strikeNav(),
                openingFund.sleeve(),
                inputs.policy(),
                (assetClass, sellValue) -> Digest.fundingTradeId(inputs.periodId(), assetClass.name()));

        // The optional levy of §2, charged only now that funding has revealed what the haircut
        // actually cost. The gross payout is what the waterfall raised and what the units were
        // worth; the levy is withheld from the payment and stays in the fund as cash.
        AntiDilutionLevy.Charge levy = AntiDilutionLevy.charge(
                allocation.allocations(), allocation.totalPayout(), funding.haircutCost(), inputs.policy());
        allocation = allocation.withLevy(levy.allocations(), levy.totalLevy());

        // The register side: units cancelled at the dealing date, then this period's issuances.
        Fund fund = openingFund.withSleeve(funding.closingSleeve());
        if (allocation.levyCharged().isPositive()) {
            // Funding deducted the gross payout from sleeve cash; only the net leaves the fund.
            fund = fund.withSleeve(fund.sleeve().plusCash(allocation.levyCharged()));
        }
        for (Allocation line : allocation.allocations()) {
            fund = fund.cancelUnits(line.investorId(), line.allocatedUnits());
        }

        List<SubscriptionIssuance> issuances = new ArrayList<>();
        for (SubscriptionRequest subscription : inputs.subscriptions()) {
            Units issued = subscription.cash().toUnitsFloor(navPerUnit);
            issuances.add(new SubscriptionIssuance(
                    subscription.requestId(), subscription.investorId(), subscription.cash(), issued));
            fund = fund.issueUnits(subscription.investorId(), issued);
        }
        // Subscription cash arrives in the sleeve. It funded nothing this period — capacity was
        // struck on the opening sleeve — but it is there for the next one, which is where the
        // coverage ratio picks it up.
        Money subscriptionCash = issuances.stream()
                .map(SubscriptionIssuance::cash)
                .reduce(Money.ZERO, Money::plus);
        if (subscriptionCash.isPositive()) {
            fund = fund.withSleeve(fund.sleeve().plusCash(subscriptionCash));
        }

        // Step 9: what this means for next period.
        GateAssessment gate = GateAssessor.assess(capacity, allocation.demandUnits(), fund, inputs.policy());

        DilutionReport dilution = DilutionReport.of(
                funding.haircutCost(),
                allocation.levyCharged(),
                allocation.totalPayout(),
                navPerUnit,
                fund.unitsOutstanding().isPositive() ? fund.navPerUnit() : navPerUnit,
                fund.unitsOutstanding());

        PeriodResult result = new PeriodResult(
                inputs.periodId(),
                inputs.policy().version(),
                inputs.strikeNav(),
                navPerUnit,
                capacity,
                allocation,
                funding,
                issuances,
                gate,
                dilution,
                fund,
                "",
                "");

        return result.withDigests(PeriodDigests.inputDigest(inputs), PeriodDigests.resultDigest(result));
    }

    /**
     * The closing sleeve's cash after the period, used by the simulator when it rolls the fund
     * forward. Exposed here so no caller has to re-derive which asset class cash lives in.
     */
    public static Money closingCash(PeriodResult result) {
        return result.closingFund().sleeve().marketValueOf(AssetClass.CASH);
    }
}
