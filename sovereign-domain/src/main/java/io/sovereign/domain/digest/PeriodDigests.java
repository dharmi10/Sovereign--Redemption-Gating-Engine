package io.sovereign.domain.digest;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.funding.FundingTrade;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.SubscriptionIssuance;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.SubscriptionRequest;

import java.util.ArrayList;
import java.util.List;

/**
 * Canonical renderings of a period's inputs and result, and the two digests over them.
 *
 * <p>Every field written here is an integer or a stable enum name. Nothing time-dependent appears:
 * {@code recorded_at} and the engine version are metadata on the run record, deliberately outside
 * the digest, so that re-running the same period on a different day or a different build produces
 * the same two hashes.
 */
public final class PeriodDigests {

    private PeriodDigests() {
    }

    public static String inputCanonical(PeriodInputs inputs) {
        CanonicalJson.Obj root = CanonicalJson.object()
                .put("periodId", inputs.periodId())
                .put("dealingDate", inputs.dealingDate().toString())
                .put("strikeNavCents", inputs.strikeNav().cents())
                .put("navPerUnitMicro", inputs.navPerUnit().raw())
                .put("openingUnitsOutstandingMicro", inputs.openingFund().unitsOutstanding().microUnits())
                .put("openingIlliquidBookCents", inputs.openingFund().illiquidBookValue().cents())
                .put("openingSleeve", sleeve(inputs.openingFund().sleeve()))
                .put("policy", policy(inputs.policy()));

        List<CanonicalJson.Obj> holdings = new ArrayList<>();
        for (Investor investor : inputs.openingFund().investorsInIdOrder()) {
            holdings.add(CanonicalJson.object()
                    .put("investorId", investor.id())
                    .put("holdingMicro", investor.holding().microUnits()));
        }
        root.putArray("openingHoldings", holdings);

        List<CanonicalJson.Obj> redemptions = new ArrayList<>();
        for (RedemptionRequest request : inputs.redemptions()) {
            redemptions.add(CanonicalJson.object()
                    .put("requestId", request.requestId())
                    .put("investorId", request.investorId())
                    .put("requestedUnitsMicro", request.requestedUnits().microUnits())
                    .put("tier", request.tier())
                    .put("fullExit", request.fullExit()));
        }
        root.putArray("redemptions", redemptions);

        List<CanonicalJson.Obj> subscriptions = new ArrayList<>();
        for (SubscriptionRequest request : inputs.subscriptions()) {
            subscriptions.add(CanonicalJson.object()
                    .put("requestId", request.requestId())
                    .put("investorId", request.investorId())
                    .put("cashCents", request.cash().cents()));
        }
        root.putArray("subscriptions", subscriptions);

        return root.render();
    }

    public static String resultCanonical(PeriodResult result) {
        CanonicalJson.Obj root = CanonicalJson.object()
                .put("periodId", result.periodId())
                .put("policyVersion", result.policyVersion())
                .put("strikeNavCents", result.strikeNav().cents())
                .put("navPerUnitMicro", result.navPerUnit().raw())
                .put("capAmountCents", result.capacity().capAmount().cents())
                .put("bufferAmountCents", result.capacity().bufferAmount().cents())
                .put("fundableCents", result.capacity().fundable().cents())
                .put("capacityCents", result.capacity().amount().cents())
                .put("capacityUnitsMicro", result.capacity().units().microUnits())
                .put("capacityLimitedBy", result.capacity().limitedBy())
                .put("gateState", result.gate().state())
                .put("gateSignal", result.gate().signal())
                .put("coverageRatioRaw", result.gate().coverageRatio().raw())
                .put("nextFundableCents", result.gate().nextFundable().cents())
                .put("nextCapAmountCents", result.gate().nextCapAmount().cents())
                .put("demandUnitsMicro", result.allocation().demandUnits().microUnits())
                .put("allocatedUnitsMicro", result.allocation().allocatedUnits().microUnits())
                .put("fillFractionRaw", result.allocation().fillFraction().raw())
                .put("totalPayoutCents", result.allocation().totalPayout().cents())
                .put("levyChargedCents", result.allocation().levyCharged().cents())
                .put("roundingResidualCents", result.allocation().roundingResidual().cents())
                .put("subCentDust", result.allocation().subCentDust())
                .put("cashDrawnCents", result.funding().cashDrawn().cents())
                .put("saleProceedsCents", result.funding().proceeds().cents())
                .put("haircutCostCents", result.funding().haircutCost().cents())
                .put("excessProceedsCents", result.funding().excessProceeds().cents())
                .put("dilutionShareRaw", result.dilution().costAsShareOfPaid().raw())
                .put("dilutionBorneCents", result.dilution().costBorneByRemainingInvestors().cents())
                .put("dilutionNavImpactMicro", result.dilution().navPerUnitImpact())
                .put("closingUnitsOutstandingMicro", result.closingFund().unitsOutstanding().microUnits())
                .put("closingIlliquidBookCents", result.closingFund().illiquidBookValue().cents())
                .put("closingSleeve", sleeve(result.closingFund().sleeve()));

        List<CanonicalJson.Obj> allocations = new ArrayList<>();
        for (Allocation allocation : result.allocation().allocations()) {
            allocations.add(CanonicalJson.object()
                    .put("requestId", allocation.requestId())
                    .put("investorId", allocation.investorId())
                    .put("requestedUnitsMicro", allocation.requestedUnits().microUnits())
                    .put("allocatedUnitsMicro", allocation.allocatedUnits().microUnits())
                    .put("payoutCents", allocation.payout().cents())
                    .put("levyCents", allocation.levy().cents())
                    .put("remainderUnitsMicro", allocation.remainderUnits().microUnits())
                    .put("disposition", allocation.disposition())
                    .put("tier", allocation.tier())
                    .put("compulsoryCandidate", allocation.compulsoryCandidate()));
        }
        root.putArray("allocations", allocations);

        List<CanonicalJson.Obj> trades = new ArrayList<>();
        for (FundingTrade trade : result.funding().trades()) {
            trades.add(CanonicalJson.object()
                    .put("tradeId", trade.tradeId())
                    .put("assetClass", trade.assetClass())
                    .put("marketValueSoldCents", trade.marketValueSold().cents())
                    .put("haircutRaw", trade.haircut().raw())
                    .put("proceedsCents", trade.proceeds().cents()));
        }
        root.putArray("fundingTrades", trades);

        List<CanonicalJson.Obj> issuances = new ArrayList<>();
        for (SubscriptionIssuance issuance : result.subscriptions()) {
            issuances.add(CanonicalJson.object()
                    .put("requestId", issuance.requestId())
                    .put("investorId", issuance.investorId())
                    .put("cashCents", issuance.cash().cents())
                    .put("unitsIssuedMicro", issuance.unitsIssued().microUnits()));
        }
        root.putArray("subscriptionIssuances", issuances);

        List<CanonicalJson.Obj> closingHoldings = new ArrayList<>();
        for (Investor investor : result.closingFund().investorsInIdOrder()) {
            closingHoldings.add(CanonicalJson.object()
                    .put("investorId", investor.id())
                    .put("holdingMicro", investor.holding().microUnits()));
        }
        root.putArray("closingHoldings", closingHoldings);

        return root.render();
    }

    public static String inputDigest(PeriodInputs inputs) {
        return Digest.sha256(inputCanonical(inputs));
    }

    public static String resultDigest(PeriodResult result) {
        return Digest.sha256(resultCanonical(result));
    }

    private static CanonicalJson.Obj sleeve(Sleeve sleeve) {
        CanonicalJson.Obj obj = CanonicalJson.object();
        for (AssetClass assetClass : AssetClass.values()) {
            SleevePosition position = sleeve.positions().get(assetClass);
            obj.put(assetClass.name() + "Cents", position == null ? 0L : position.marketValue().cents());
            obj.put(assetClass.name() + "HaircutRaw", position == null ? 0L : position.haircut().raw());
        }
        return obj;
    }

    private static CanonicalJson.Obj policy(Policy policy) {
        CanonicalJson.Obj obj = CanonicalJson.object()
                .put("version", policy.version())
                .put("redemptionCapRaw", policy.redemptionCap().raw())
                .put("cashBufferRaw", policy.cashBuffer().raw())
                .put("fairnessMode", policy.fairnessMode())
                .put("minimumHoldingCents", policy.minimumHolding().cents())
                .put("belowMinimumAfterProration", policy.belowMinimumAfterProration())
                .put("coverageWarnRaw", policy.coverageWarn().raw())
                .put("coverageGateRaw", policy.coverageGate().raw())
                .put("maxPaymentRetries", policy.maxPaymentRetries())
                .put("antiDilutionLevyRaw", policy.antiDilutionLevy().raw())
                .putStringArray("waterfall", policy.waterfall().stream().map(AssetClass::name).toList());
        for (AssetClass assetClass : AssetClass.values()) {
            obj.put("haircut" + assetClass.name() + "Raw", policy.haircutFor(assetClass).raw());
        }
        return obj;
    }
}
