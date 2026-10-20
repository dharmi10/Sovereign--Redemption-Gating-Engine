package io.sovereign.app.api;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.dilution.DilutionReport;
import io.sovereign.domain.funding.FundingTrade;
import io.sovereign.domain.period.CounterfactualDiff;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.SubscriptionIssuance;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.statement.AllocationStatement;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Request and response bodies.
 *
 * <p>Every money and unit field crosses the wire as an integer in minor units, never as a decimal
 * string and never as a JSON number with a fractional part. A JSON parser on the far side can turn
 * {@code 24999687} into a double and lose nothing; {@code 249996.87} is a trap, and one the
 * financial-services industry falls into regularly.
 *
 * <p>Each response also carries a formatted string alongside the integer, so a human reading the
 * API or a browser console sees {@code "249996.87"} without any client doing arithmetic.
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    // --- requests -------------------------------------------------------------------------

    public record PublishPolicyRequest(
            @Positive int version,
            @PositiveOrZero long redemptionCapRaw,
            @PositiveOrZero long cashBufferRaw,
            List<String> waterfall,
            Map<String, Long> haircutsRaw,
            String fairnessMode,
            @PositiveOrZero long minimumHoldingCents,
            String belowMinimumAfterProration,
            @PositiveOrZero long coverageWarnRaw,
            @PositiveOrZero long coverageGateRaw,
            @PositiveOrZero int maxPaymentRetries,
            @PositiveOrZero long antiDilutionLevyRaw) {
    }

    public record RegisterFundRequest(
            @NotBlank String fundId,
            @PositiveOrZero long illiquidBookCents,
            Map<String, SleevePositionRequest> sleeve,
            List<HoldingRequest> holdings,
            @Positive int policyVersion) {
    }

    public record SleevePositionRequest(
            @PositiveOrZero long marketValueCents,
            @PositiveOrZero long haircutRaw) {
    }

    public record HoldingRequest(@NotBlank String investorId, @PositiveOrZero long unitsMicro) {
    }

    public record OpenPeriodRequest(
            @NotBlank String periodId,
            @NotNull LocalDate dealingDate,
            @NotNull Instant cutoffAt,
            @NotNull LocalDate paymentDate,
            @Positive int policyVersion) {
    }

    public record SubmitRequestBody(
            @NotBlank String type,
            @NotBlank String investorId,
            Long unitsMicro,
            Long cashCents,
            Instant receivedAt) {
    }

    public record StrikeNavRequest(
            @Positive long strikeNavCents,
            @Positive long navPerUnitMicro) {
    }

    public record RailCallbackRequest(
            @NotBlank String instructionId,
            @NotBlank String outcome,
            String reason) {
    }

    public record TaPositionFileRequest(
            @NotBlank String fundId,
            @NotNull LocalDate asOf,
            List<HoldingRequest> positions) {
    }

    // --- responses ------------------------------------------------------------------------

    public record MoneyView(long cents, String formatted) {
        public static MoneyView of(io.sovereign.domain.money.Money money) {
            return new MoneyView(money.cents(), money.toPlainString());
        }
    }

    public record UnitsView(long micro, String formatted) {
        public static UnitsView of(io.sovereign.domain.money.Units units) {
            return new UnitsView(units.microUnits(), units.toPlainString());
        }
    }

    public record RateView(long raw, String percent) {
        public static RateView of(io.sovereign.domain.money.Rate rate) {
            return new RateView(rate.raw(), rate.toPercentString(4));
        }
    }

    public record CapacityView(
            MoneyView capAmount,
            MoneyView bufferAmount,
            MoneyView fundable,
            MoneyView amount,
            UnitsView units,
            String limitedBy) {
    }

    public record GateView(
            String state,
            String signal,
            MoneyView nextFundable,
            MoneyView nextCapAmount,
            RateView coverageRatio) {
    }

    public record AllocationView(
            String requestId,
            String investorId,
            UnitsView requestedUnits,
            UnitsView allocatedUnits,
            MoneyView payout,
            MoneyView levy,
            MoneyView netPayout,
            UnitsView remainderUnits,
            String disposition,
            String tier,
            boolean compulsoryCandidate) {

        public static AllocationView of(Allocation allocation) {
            return new AllocationView(
                    allocation.requestId(),
                    allocation.investorId(),
                    UnitsView.of(allocation.requestedUnits()),
                    UnitsView.of(allocation.allocatedUnits()),
                    MoneyView.of(allocation.payout()),
                    MoneyView.of(allocation.levy()),
                    MoneyView.of(allocation.netPayout()),
                    UnitsView.of(allocation.remainderUnits()),
                    allocation.disposition().name(),
                    allocation.tier().name(),
                    allocation.compulsoryCandidate());
        }
    }

    public record FundingTradeView(
            String tradeId,
            String assetClass,
            MoneyView marketValueSold,
            RateView haircut,
            MoneyView proceeds,
            MoneyView haircutCost) {

        public static FundingTradeView of(FundingTrade trade) {
            return new FundingTradeView(
                    trade.tradeId(),
                    trade.assetClass().name(),
                    MoneyView.of(trade.marketValueSold()),
                    RateView.of(trade.haircut()),
                    MoneyView.of(trade.proceeds()),
                    MoneyView.of(trade.haircutCost()));
        }
    }

    public record SubscriptionIssuanceView(
            String requestId, String investorId, MoneyView cash, UnitsView unitsIssued) {

        public static SubscriptionIssuanceView of(SubscriptionIssuance issuance) {
            return new SubscriptionIssuanceView(issuance.requestId(), issuance.investorId(),
                    MoneyView.of(issuance.cash()), UnitsView.of(issuance.unitsIssued()));
        }
    }

    public record DilutionView(
            MoneyView haircutCost,
            MoneyView levyCharged,
            MoneyView costBorneByRemainingInvestors,
            MoneyView redemptionsPaid,
            RateView costAsShareOfPaid,
            String navPerUnitBefore,
            String navPerUnitAfter,
            String navPerUnitImpact,
            UnitsView remainingUnits,
            String borneBy) {

        public static DilutionView of(DilutionReport report) {
            return new DilutionView(
                    MoneyView.of(report.haircutCost()),
                    MoneyView.of(report.levyCharged()),
                    MoneyView.of(report.costBorneByRemainingInvestors()),
                    MoneyView.of(report.redemptionsPaid()),
                    RateView.of(report.costAsShareOfPaid()),
                    report.navPerUnitBefore().toPlainString(),
                    report.navPerUnitAfter().toPlainString(),
                    report.navPerUnitImpactString(),
                    UnitsView.of(report.remainingUnits()),
                    report.fullyRecovered()
                            ? "redeeming investors, through the anti-dilution levy"
                            : report.levyCharged().isPositive()
                                    ? "redeeming investors for the levied part, investors who remained for the rest"
                                    : "investors who remained in the fund");
        }
    }

    public record PeriodResultView(
            String periodId,
            int policyVersion,
            MoneyView strikeNav,
            String navPerUnit,
            CapacityView capacity,
            GateView gate,
            UnitsView demandUnits,
            UnitsView allocatedUnits,
            RateView fillFraction,
            MoneyView totalPayout,
            MoneyView levyCharged,
            MoneyView totalNetPayout,
            MoneyView roundingResidual,
            String subCentDust,
            List<AllocationView> allocations,
            List<FundingTradeView> fundingTrades,
            List<SubscriptionIssuanceView> subscriptions,
            MoneyView cashDrawn,
            MoneyView saleProceeds,
            MoneyView haircutCost,
            DilutionView dilution,
            UnitsView closingUnitsOutstanding,
            String inputDigest,
            String resultDigest) {

        public static PeriodResultView of(PeriodResult result) {
            return new PeriodResultView(
                    result.periodId(),
                    result.policyVersion(),
                    MoneyView.of(result.strikeNav()),
                    result.navPerUnit().toPlainString(),
                    new CapacityView(
                            MoneyView.of(result.capacity().capAmount()),
                            MoneyView.of(result.capacity().bufferAmount()),
                            MoneyView.of(result.capacity().fundable()),
                            MoneyView.of(result.capacity().amount()),
                            UnitsView.of(result.capacity().units()),
                            result.capacity().limitedBy().name()),
                    new GateView(
                            result.gate().state().name(),
                            result.gate().signal().name(),
                            MoneyView.of(result.gate().nextFundable()),
                            MoneyView.of(result.gate().nextCapAmount()),
                            RateView.of(result.gate().coverageRatio())),
                    UnitsView.of(result.allocation().demandUnits()),
                    UnitsView.of(result.allocation().allocatedUnits()),
                    RateView.of(result.allocation().fillFraction()),
                    MoneyView.of(result.allocation().totalPayout()),
                    MoneyView.of(result.allocation().levyCharged()),
                    MoneyView.of(result.allocation().totalNetPayout()),
                    MoneyView.of(result.allocation().roundingResidual()),
                    result.allocation().subCentDust().toString(),
                    result.allocation().allocations().stream().map(AllocationView::of).toList(),
                    result.funding().trades().stream().map(FundingTradeView::of).toList(),
                    result.subscriptions().stream().map(SubscriptionIssuanceView::of).toList(),
                    MoneyView.of(result.funding().cashDrawn()),
                    MoneyView.of(result.funding().proceeds()),
                    MoneyView.of(result.funding().haircutCost()),
                    DilutionView.of(result.dilution()),
                    UnitsView.of(result.closingFund().unitsOutstanding()),
                    result.inputDigest(),
                    result.resultDigest());
        }
    }

    public record StatementView(
            String periodId,
            String investorId,
            String navPerUnit,
            UnitsView requestedUnits,
            UnitsView allocatedUnits,
            MoneyView payout,
            MoneyView levy,
            MoneyView netPayout,
            UnitsView remainderUnits,
            String disposition,
            UnitsView demandUnits,
            UnitsView capacityUnits,
            RateView fillFraction,
            String gateState,
            UnitsView closingHolding,
            MoneyView closingHoldingValue,
            boolean compulsoryCandidate,
            String explanation) {

        public static StatementView of(AllocationStatement statement) {
            return new StatementView(
                    statement.periodId(),
                    statement.investorId(),
                    statement.navPerUnit().toPlainString(),
                    UnitsView.of(statement.requestedUnits()),
                    UnitsView.of(statement.allocatedUnits()),
                    MoneyView.of(statement.payout()),
                    MoneyView.of(statement.levy()),
                    MoneyView.of(statement.netPayout()),
                    UnitsView.of(statement.remainderUnits()),
                    statement.disposition().name(),
                    UnitsView.of(statement.demandUnits()),
                    UnitsView.of(statement.capacityUnits()),
                    RateView.of(statement.fillFraction()),
                    statement.gateState().name(),
                    UnitsView.of(statement.closingHolding()),
                    MoneyView.of(statement.closingHoldingValue()),
                    statement.compulsoryCandidate(),
                    statement.narrative());
        }
    }

    public record ReplayView(
            String verdict,
            String expectedInputDigest,
            String actualInputDigest,
            String expectedResultDigest,
            String actualResultDigest,
            List<String> differences) {
    }

    public record CounterfactualView(
            String periodId,
            int baseVersion,
            int otherVersion,
            List<InvestorDiffView> perInvestor,
            PeriodDiffView period) {

        public static CounterfactualView of(CounterfactualDiff diff) {
            return new CounterfactualView(
                    diff.periodId(), diff.baseVersion(), diff.otherVersion(),
                    diff.perInvestor().stream().map(InvestorDiffView::of).toList(),
                    PeriodDiffView.of(diff.period()));
        }
    }

    public record InvestorDiffView(
            String requestId,
            String investorId,
            UnitsView requestedUnits,
            UnitsView baseAllocatedUnits,
            UnitsView otherAllocatedUnits,
            long allocatedUnitsDelta,
            MoneyView basePayout,
            MoneyView otherPayout,
            long payoutDeltaCents,
            MoneyView baseLevy,
            MoneyView otherLevy,
            long levyDeltaCents,
            String baseDisposition,
            String otherDisposition) {

        public static InvestorDiffView of(CounterfactualDiff.InvestorDiff diff) {
            return new InvestorDiffView(
                    diff.requestId(), diff.investorId(),
                    UnitsView.of(diff.requestedUnits()),
                    UnitsView.of(diff.baseAllocatedUnits()),
                    UnitsView.of(diff.otherAllocatedUnits()),
                    diff.allocatedUnitsDelta(),
                    MoneyView.of(diff.basePayout()),
                    MoneyView.of(diff.otherPayout()),
                    diff.payoutDeltaCents(),
                    MoneyView.of(diff.baseLevy()),
                    MoneyView.of(diff.otherLevy()),
                    diff.levyDeltaCents(),
                    diff.baseDisposition().name(),
                    diff.otherDisposition().name());
        }
    }

    public record PeriodDiffView(
            MoneyView baseCapacity,
            MoneyView otherCapacity,
            long capacityDeltaCents,
            String baseGateState,
            String otherGateState,
            RateView baseFillFraction,
            RateView otherFillFraction,
            MoneyView baseHaircutCost,
            MoneyView otherHaircutCost,
            long haircutCostDeltaCents,
            MoneyView baseLevyCharged,
            MoneyView otherLevyCharged,
            long levyChargedDeltaCents,
            RateView baseCoverageRatio,
            RateView otherCoverageRatio,
            int baseTradeCount,
            int otherTradeCount) {

        public static PeriodDiffView of(CounterfactualDiff.PeriodDiff diff) {
            return new PeriodDiffView(
                    MoneyView.of(diff.baseCapacity()),
                    MoneyView.of(diff.otherCapacity()),
                    diff.capacityDeltaCents(),
                    diff.baseGateState().name(),
                    diff.otherGateState().name(),
                    RateView.of(diff.baseFillFraction()),
                    RateView.of(diff.otherFillFraction()),
                    MoneyView.of(diff.baseHaircutCost()),
                    MoneyView.of(diff.otherHaircutCost()),
                    diff.haircutCostDeltaCents(),
                    MoneyView.of(diff.baseLevyCharged()),
                    MoneyView.of(diff.otherLevyCharged()),
                    diff.levyChargedDeltaCents(),
                    RateView.of(diff.baseCoverageRatio()),
                    RateView.of(diff.otherCoverageRatio()),
                    diff.baseTradeCount(),
                    diff.otherTradeCount());
        }
    }

    public record CheckView(String name, boolean passed, String expected, String actual, String detail) {
        public static CheckView of(CheckResult check) {
            return new CheckView(check.name(), check.passed(), check.expected(),
                    check.actual(), check.detail());
        }
    }

    public record BreakView(
            String breakId,
            String type,
            String source,
            String investorId,
            String reference,
            long internalValue,
            long externalValue,
            long difference,
            String status,
            LocalDate firstSeenDate,
            int ageDays) {
    }

    public record ReconciliationView(
            String periodId,
            boolean allPassed,
            List<CheckView> checks,
            List<BreakView> breaks) {
    }

    public record RunView(
            String periodId,
            String stateBefore,
            String stateAfter,
            List<String> stepsExecuted,
            String stoppedBecause,
            boolean noOp) {
    }

    public record SubmitRequestView(
            String requestId,
            String periodId,
            String status,
            String rejectReason,
            UnitsView requestedUnits,
            boolean rolledToNextPeriod) {
    }
}
