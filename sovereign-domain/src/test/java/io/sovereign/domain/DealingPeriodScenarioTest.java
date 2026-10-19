package io.sovereign.domain;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.capacity.Capacity;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.gate.GateSignal;
import io.sovereign.domain.gate.GateState;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.BelowMinimumAction;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.recon.ConservationChecks;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.request.SubscriptionRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The adversarial scenarios of §9 that live entirely in the domain: T02, T04, T07, T08(b) and T15.
 * The scenarios that need persistence, idempotency or a payment rail are integration tests in the
 * application module.
 */
class DealingPeriodScenarioTest {

    @Test
    @DisplayName("T02 undersubscribed period: every request fills, the gate stays open, no residual")
    void t02_undersubscribed() {
        PeriodResult result = DealingPeriodEngine.run(Fixtures.withRequests(List.of(
                RedemptionRequest.of("REQ-A", "A", Units.ofWhole(20_000), 1L),
                RedemptionRequest.of("REQ-B", "B", Units.ofWhole(10_000), 2L))));

        assertThat(result.allocation().demandUnits()).isEqualTo(Units.ofWhole(30_000));
        assertThat(result.capacity().units()).isEqualTo(Units.ofWhole(50_000));
        assertThat(result.gate().state()).isEqualTo(GateState.OPEN);
        assertThat(result.allocation().fullyFilled()).isTrue();
        assertThat(result.allocation().fillFraction()).isEqualTo(Rate.ONE);

        assertThat(result.allocation().allocations())
                .allSatisfy(allocation -> {
                    assertThat(allocation.isFullyFilled()).isTrue();
                    assertThat(allocation.disposition()).isEqualTo(RemainderDisposition.NONE);
                });

        // 30,000 units at exactly $10.000000 is a whole number of cents, so nothing is left over.
        assertThat(result.allocation().totalPayout()).isEqualTo(Money.ofDollars(300_000));
        assertThat(result.allocation().roundingResidual()).isEqualTo(Money.ZERO);
        assertThat(result.allocation().subCentDust()).isEqualTo(BigInteger.ZERO);
    }

    @Test
    @DisplayName("T04 insufficient funding: capacity is the fundable $300,000, not the $500,000 cap")
    void t04_limitedByLiquidity() {
        PeriodResult result = DealingPeriodEngine.run(
                Fixtures.liquidityConstrained(Fixtures.workedExampleRequests()));

        assertThat(result.capacity().capAmount()).isEqualTo(Money.ofDollars(500_000));
        assertThat(result.capacity().fundable()).isEqualTo(Money.ofDollars(300_000));
        assertThat(result.capacity().amount()).isEqualTo(Money.ofDollars(300_000));
        assertThat(result.capacity().limitedBy()).isEqualTo(Capacity.Constraint.FUNDABLE);
        assertThat(result.gate().state()).isEqualTo(GateState.LIMITED_BY_LIQUIDITY);

        assertThat(result.capacity().units()).isEqualTo(Units.ofWhole(30_000));
        assertThat(result.allocation().allocatedUnits()).isEqualTo(Units.ofWhole(30_000));

        // Flooring each of the three payouts to the cent leaves $299,999.99 to raise and one cent
        // in the rounding account, so the fund draws a cent less than the full capacity.
        assertThat(result.allocation().totalPayout()).isEqualTo(Money.ofCents(29_999_999L));
        assertThat(result.allocation().roundingResidual()).isEqualTo(Money.ofCents(1L));

        // All of it came from cash, and the untouchable $200,000 buffer is still there.
        assertThat(result.funding().trades()).isEmpty();
        assertThat(result.funding().cashDrawn()).isEqualTo(Money.ofCents(29_999_999L));
        assertThat(result.closingFund().sleeve().cash()).isEqualTo(Money.ofCents(20_000_001L));
        assertThat(result.closingFund().sleeve().cash().cents())
                .isGreaterThanOrEqualTo(result.capacity().bufferAmount().cents());
    }

    @Test
    @DisplayName("T07 rounding: largest remainder with an investor-id tie-break, residual accounted for")
    void t07_roundingAndTieBreak() {
        // Three identical requests against a capacity of 1 micro-unit more than divides evenly:
        // every exact share is the same, so the tie-break is the only thing that can decide.
        Fund fund = Fund.of("tie-break", Money.ofDollars(9_000_000), Fixtures.workedExampleSleeve(), List.of(
                Investor.of("INV-1", Units.ofWhole(30_000)),
                Investor.of("INV-2", Units.ofWhole(30_000)),
                Investor.of("INV-3", Units.ofWhole(30_000)),
                Investor.of("INV-Z", Units.ofWhole(910_000))));

        PeriodInputs inputs = PeriodInputs.of(Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund, List.of(
                RedemptionRequest.of("REQ-1", "INV-1", Units.ofMicro(25_000_000_001L), 1L),
                RedemptionRequest.of("REQ-2", "INV-2", Units.ofMicro(25_000_000_001L), 2L),
                RedemptionRequest.of("REQ-3", "INV-3", Units.ofMicro(25_000_000_001L), 3L)),
                List.of(), Policy.defaults());

        PeriodResult result = DealingPeriodEngine.run(inputs);

        assertThat(result.allocation().allocatedUnits()).isEqualTo(result.capacity().units());
        assertThat(result.allocation().conservationHolds(result.navPerUnit())).isTrue();

        // Capacity of 50,000 units over three equal requests leaves 2 micro-units to hand out, and
        // they go to the two lowest investor ids.
        List<Allocation> byId = result.allocation().allocations();
        long first = byId.get(0).allocatedUnits().microUnits();
        long second = byId.get(1).allocatedUnits().microUnits();
        long third = byId.get(2).allocatedUnits().microUnits();
        assertThat(first).isEqualTo(second);
        assertThat(first - third).isEqualTo(1L);
        assertThat(byId.get(2).investorId()).isEqualTo("INV-3");

        assertThat(ConservationChecks.allPassed(
                ConservationChecks.runAll(fund, result))).isTrue();
    }

    @Test
    @DisplayName("T08b minimum holding: pro-ration leaving an investor below $25,000 flags them")
    void t08b_flaggedAfterProration() {
        // D holds 3,000 units ($30,000) and asks to exit. A fill of anything less than the whole
        // position leaves them under the $25,000 minimum.
        Fund fund = Fund.of("min-holding", Money.ofDollars(9_000_000), Fixtures.workedExampleSleeve(), List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("D", Units.ofWhole(3_000)),
                Investor.of("Z", Units.ofWhole(897_000))));

        PeriodInputs inputs = PeriodInputs.of(Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund, List.of(
                RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L).asFullExit(),
                RedemptionRequest.of("REQ-D", "D", Units.ofWhole(3_000), 2L).asFullExit()),
                List.of(), Policy.defaults());

        PeriodResult result = DealingPeriodEngine.run(inputs);

        Allocation d = result.allocation().allocations().stream()
                .filter(allocation -> allocation.investorId().equals("D"))
                .findFirst().orElseThrow();

        assertThat(d.isUnfilled()).isFalse();
        assertThat(d.compulsoryCandidate())
                .as("a pro-rated fill left D below the minimum, so D is flagged rather than refused")
                .isTrue();
        assertThat(result.closingFund().holdingOf("D").valueFloor(result.navPerUnit()).cents())
                .isLessThan(Money.ofDollars(25_000).cents());
        assertThat(result.allocation().compulsoryCandidates()).containsExactly("D");
    }

    @Test
    @DisplayName("T08b alternative: DEFER_TO_FULL_EXIT carries the whole request forward instead")
    void t08b_deferToFullExit() {
        Fund fund = Fund.of("min-holding", Money.ofDollars(9_000_000), Fixtures.workedExampleSleeve(), List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("D", Units.ofWhole(3_000)),
                Investor.of("Z", Units.ofWhole(897_000))));

        Policy deferring = Policy.builder(2)
                .belowMinimumAfterProration(BelowMinimumAction.DEFER_TO_FULL_EXIT)
                .build();

        PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund, List.of(
                        RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L).asFullExit(),
                        RedemptionRequest.of("REQ-D", "D", Units.ofWhole(3_000), 2L).asFullExit()),
                List.of(), deferring));

        Allocation d = result.allocation().allocations().stream()
                .filter(allocation -> allocation.investorId().equals("D"))
                .findFirst().orElseThrow();

        assertThat(d.allocatedUnits()).isEqualTo(Units.ZERO);
        assertThat(d.disposition()).isEqualTo(RemainderDisposition.CARRIED_FORWARD);
        assertThat(d.compulsoryCandidate()).isFalse();
        assertThat(result.closingFund().holdingOf("D")).isEqualTo(Units.ofWhole(3_000));

        // The capacity D would have used goes unfilled: the engine is single-pass by design and
        // does not reallocate what a deferral released.
        assertThat(result.allocation().allocatedUnits().microUnits())
                .isLessThan(result.capacity().units().microUnits());
    }

    @Test
    @DisplayName("T15 carry-forward priority: tier 1 fills completely before tier 2 gets anything")
    void t15_carryForwardPriority() {
        Policy carryForward = Policy.builder(3)
                .fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD)
                .build();

        // A carries forward 30,000 units from an earlier period; B and C submit new requests.
        // Capacity is 50,000 units, so A fills in full and 20,000 units are left for B and C.
        PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, Fixtures.workedExampleFund(), List.of(
                        RedemptionRequest.of("REQ-A", "A", Units.ofWhole(30_000), 1L)
                                .inTier(RequestTier.CARRIED_FORWARD),
                        RedemptionRequest.of("REQ-B", "B", Units.ofWhole(30_000), 2L),
                        RedemptionRequest.of("REQ-C", "C", Units.ofWhole(10_000), 3L)),
                List.of(), carryForward));

        Allocation a = allocation(result, "REQ-A");
        Allocation b = allocation(result, "REQ-B");
        Allocation c = allocation(result, "REQ-C");

        assertThat(a.allocatedUnits()).as("tier 1 fills in full").isEqualTo(Units.ofWhole(30_000));
        assertThat(a.isFullyFilled()).isTrue();

        assertThat(b.allocatedUnits().plus(c.allocatedUnits()))
                .as("tier 2 shares only what tier 1 left")
                .isEqualTo(Units.ofWhole(20_000));
        assertThat(b.allocatedUnits()).isEqualTo(Units.ofWhole(15_000));
        assertThat(c.allocatedUnits()).isEqualTo(Units.ofWhole(5_000));
        assertThat(b.disposition()).isEqualTo(RemainderDisposition.CARRIED_FORWARD);
        assertThat(result.allocation().carriedForward()).hasSize(2);
    }

    @Test
    @DisplayName("tier 1 larger than capacity leaves tier 2 with nothing at all")
    void carryForwardStarvesTierTwo() {
        Policy carryForward = Policy.builder(3)
                .fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD)
                .build();

        PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, Fixtures.workedExampleFund(), List.of(
                        RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L)
                                .inTier(RequestTier.CARRIED_FORWARD).asFullExit(),
                        RedemptionRequest.of("REQ-B", "B", Units.ofWhole(30_000), 2L)),
                List.of(), carryForward));

        assertThat(allocation(result, "REQ-A").allocatedUnits()).isEqualTo(Units.ofWhole(50_000));
        assertThat(allocation(result, "REQ-B").allocatedUnits()).isEqualTo(Units.ZERO);
        assertThat(allocation(result, "REQ-B").disposition()).isEqualTo(RemainderDisposition.CARRIED_FORWARD);
    }

    @Test
    @DisplayName("subscriptions issue units at the struck NAV and their cash lands in the sleeve")
    void subscriptionsIssueUnitsAndCash() {
        PeriodResult result = DealingPeriodEngine.run(Fixtures.withRequestsAndSubscriptions(
                List.of(RedemptionRequest.of("REQ-A", "A", Units.ofWhole(10_000), 1L)),
                List.of(SubscriptionRequest.of("SUB-1", "NEW-1", Money.ofDollars(100_000)))));

        assertThat(result.subscriptions()).hasSize(1);
        assertThat(result.unitsIssued()).isEqualTo(Units.ofWhole(10_000));
        assertThat(result.closingFund().holdingOf("NEW-1")).isEqualTo(Units.ofWhole(10_000));
        assertThat(result.closingFund().unitsOutstanding()).isEqualTo(Units.ofWhole(1_000_000));

        // Cash opened exactly at the $200,000 buffer, so funding could not draw on it and sold
        // T-bills for the $100,000 payout instead. Cash therefore ends at the buffer plus the
        // subscription: $200,000 + $100,000 of proceeds - $100,000 paid out + $100,000 subscribed.
        assertThat(result.funding().cashDrawn()).isEqualTo(Money.ZERO);
        assertThat(result.funding().proceeds()).isEqualTo(Money.ofDollars(100_000));
        assertThat(result.closingFund().sleeve().cash()).isEqualTo(Money.ofDollars(300_000));
    }

    @Test
    @DisplayName("gate signals warn and then gate as the sleeve is drained")
    void gateSignals() {
        // A fund with a thin sleeve: after a full-capacity period, next period's fundable amount
        // falls well below next period's cap.
        Sleeve thinSleeve = Sleeve.of(
                SleevePosition.of(AssetClass.CASH, Money.ofDollars(250_000), Rate.ZERO),
                SleevePosition.of(AssetClass.LIQUID_LOAN, Money.ofDollars(300_000), Rate.ofPercent(3)));
        Fund fund = Fund.of("thin", Money.ofDollars(9_450_000), thinSleeve, List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("Z", Units.ofWhole(900_000))));

        PeriodResult result = DealingPeriodEngine.run(PeriodInputs.of(
                Fixtures.PERIOD_ID, Fixtures.DEALING_DATE, fund,
                List.of(RedemptionRequest.of("REQ-A", "A", Units.ofWhole(100_000), 1L).asFullExit()),
                List.of(), Policy.defaults()));

        assertThat(result.gate().coverageRatio().raw()).isLessThan(Rate.ONE.raw());
        assertThat(result.gate().signal()).isIn(GateSignal.WARN, GateSignal.GATED_NEXT);
        assertThat(result.gate().nextCapAmount().isPositive()).isTrue();
    }

    @Test
    @DisplayName("every conservation check passes on the worked example")
    void conservationChecksPassOnT01() {
        PeriodResult result = DealingPeriodEngine.run(Fixtures.workedExample());
        List<CheckResult> checks = ConservationChecks.runAll(Fixtures.workedExampleFund(), result);

        assertThat(checks).hasSize(7);
        assertThat(checks).allSatisfy(check ->
                assertThat(check.passed()).as("check %s: %s", check.name(), check.detail()).isTrue());
    }

    @Test
    @DisplayName("a period with no requests at all is a no-op that still closes cleanly")
    void emptyRequestBook() {
        PeriodResult result = DealingPeriodEngine.run(Fixtures.withRequests(List.of()));

        assertThat(result.allocation().allocations()).isEmpty();
        assertThat(result.allocation().totalPayout()).isEqualTo(Money.ZERO);
        assertThat(result.gate().state()).isEqualTo(GateState.OPEN);
        assertThat(result.funding().trades()).isEmpty();
        assertThat(result.closingFund().unitsOutstanding()).isEqualTo(Units.ofWhole(1_000_000));
        assertThat(ConservationChecks.allPassed(
                ConservationChecks.runAll(Fixtures.workedExampleFund(), result))).isTrue();
    }

    private static Allocation allocation(PeriodResult result, String requestId) {
        return result.allocation().allocations().stream()
                .filter(line -> line.requestId().equals(requestId))
                .findFirst().orElseThrow(() -> new AssertionError("no allocation for " + requestId));
    }
}
