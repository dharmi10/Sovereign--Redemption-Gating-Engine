package io.sovereign.domain;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.capacity.Capacity;
import io.sovereign.domain.funding.FundingTrade;
import io.sovereign.domain.gate.GateState;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.AssetClass;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T01 — the oversubscribed period of §5, asserted figure by figure.
 *
 * <p>This test is the specification. If a refactor changes any number here, the refactor is wrong
 * until the PRD says otherwise.
 */
@DisplayName("T01 oversubscribed period")
class T01WorkedExampleTest {

    private static PeriodResult result;

    @BeforeAll
    static void runThePeriod() {
        result = DealingPeriodEngine.run(Fixtures.workedExample());
    }

    @Nested
    @DisplayName("capacity")
    class CapacityFigures {

        @Test
        @DisplayName("the cap is 5% of the $10,000,000 strike NAV")
        void capAmount() {
            assertThat(result.capacity().capAmount()).isEqualTo(Money.ofDollars(500_000));
        }

        @Test
        @DisplayName("fundable is $783,500: no free cash, $298,500 of T-bills, $485,000 of loans")
        void fundable() {
            assertThat(result.capacity().fundable()).isEqualTo(Money.ofCents(78_350_000));
        }

        @Test
        @DisplayName("capacity is the cap, $500,000, which is 50,000 units at $10.000000")
        void capacity() {
            assertThat(result.capacity().amount()).isEqualTo(Money.ofDollars(500_000));
            assertThat(result.capacity().units()).isEqualTo(Units.ofWhole(50_000));
            assertThat(result.capacity().limitedBy()).isEqualTo(Capacity.Constraint.CAP);
        }

        @Test
        @DisplayName("the gate pro-rates at the cap, not at liquidity")
        void gateState() {
            assertThat(result.gate().state()).isEqualTo(GateState.PRORATED_BY_CAP);
        }
    }

    @Nested
    @DisplayName("allocation")
    class AllocationFigures {

        @Test
        @DisplayName("demand is 80,001 units and every one of 50,000 units of capacity is used")
        void demandAndFill() {
            assertThat(result.allocation().demandUnits()).isEqualTo(Units.ofWhole(80_001));
            assertThat(result.allocation().allocatedUnits()).isEqualTo(Units.ofWhole(50_000));
        }

        @Test
        @DisplayName("the fill fraction is 62.4992%")
        void fillFraction() {
            assertThat(result.allocation().fillFraction()).isEqualTo(Rate.ofRaw(624_992));
            assertThat(result.allocation().fillFraction().toPercentString(4)).isEqualTo("62.4992");
        }

        @Test
        @DisplayName("A receives 24,999.687504 units and $249,996.87, having gained a residual micro-unit")
        void investorA() {
            Allocation a = allocationFor("REQ-A");
            assertThat(a.allocatedUnits()).isEqualTo(Units.ofMicro(24_999_687_504L));
            assertThat(a.payout()).isEqualTo(Money.ofCents(24_999_687L));
            assertThat(a.remainderUnits()).isEqualTo(Units.ofMicro(15_000_312_496L));
            assertThat(a.disposition()).isEqualTo(RemainderDisposition.CANCELLED);
        }

        @Test
        @DisplayName("B receives 18,749.765628 units and $187,497.65, having gained a residual micro-unit")
        void investorB() {
            Allocation b = allocationFor("REQ-B");
            assertThat(b.allocatedUnits()).isEqualTo(Units.ofMicro(18_749_765_628L));
            assertThat(b.payout()).isEqualTo(Money.ofCents(18_749_765L));
        }

        @Test
        @DisplayName("C receives 6,250.546868 units and $62,505.46, gaining no residual micro-unit")
        void investorC() {
            Allocation c = allocationFor("REQ-C");
            assertThat(c.allocatedUnits()).isEqualTo(Units.ofMicro(6_250_546_868L));
            assertThat(c.payout()).isEqualTo(Money.ofCents(6_250_546L));
        }

        @Test
        @DisplayName("the two residual micro-units went to the two largest fractional remainders")
        void largestRemainder() {
            Units flooredTotal = Units.ofMicro(24_999_687_503L + 18_749_765_627L + 6_250_546_868L);
            assertThat(flooredTotal).isEqualTo(Units.ofMicro(49_999_999_998L));
            assertThat(result.allocation().allocatedUnits().minus(flooredTotal)).isEqualTo(Units.ofMicro(2L));
        }

        @Test
        @DisplayName("payouts total $499,999.98 and the $0.02 goes to the rounding account")
        void payoutsAndResidual() {
            assertThat(result.allocation().totalPayout()).isEqualTo(Money.ofCents(49_999_998L));
            assertThat(result.allocation().roundingResidual()).isEqualTo(Money.ofCents(2L));
            assertThat(result.allocation().subCentDust()).isEqualTo(BigInteger.ZERO);
        }

        @Test
        @DisplayName("conservation holds: $499,999.98 + $0.02 = the exact $500,000.00 of allocated units")
        void conservation() {
            assertThat(result.allocation().conservationHolds(result.navPerUnit())).isTrue();
            assertThat(result.allocation().totalPayout().plus(result.allocation().roundingResidual()))
                    .isEqualTo(Money.ofDollars(500_000));
        }

        @Test
        @DisplayName("C asked to leave entirely, received 62.5%, and keeps 3,750.453132 units")
        void investorCKeepsAboveTheMinimum() {
            assertThat(result.closingFund().holdingOf("C")).isEqualTo(Units.ofMicro(3_750_453_132L));
            assertThat(result.closingFund().holdingOf("C").valueFloor(result.navPerUnit()))
                    .isEqualTo(Money.ofCents(3_750_453L));
            assertThat(result.allocation().compulsoryCandidates()).isEmpty();
        }
    }

    @Nested
    @DisplayName("funding")
    class FundingFigures {

        @Test
        @DisplayName("no cash is drawn, because cash is exactly at the $200,000 buffer")
        void noCashDrawn() {
            assertThat(result.funding().cashDrawn()).isEqualTo(Money.ZERO);
        }

        @Test
        @DisplayName("all $300,000 of T-bills are sold for $298,500")
        void tbillSale() {
            FundingTrade tbill = tradeFor(AssetClass.TBILL);
            assertThat(tbill.marketValueSold()).isEqualTo(Money.ofDollars(300_000));
            assertThat(tbill.proceeds()).isEqualTo(Money.ofCents(29_850_000L));
            assertThat(tbill.haircutCost()).isEqualTo(Money.ofDollars(1_500));
        }

        @Test
        @DisplayName("$207,731.94 of loans are sold for exactly the $201,499.98 still needed")
        void loanSale() {
            FundingTrade loan = tradeFor(AssetClass.LIQUID_LOAN);
            assertThat(loan.marketValueSold()).isEqualTo(Money.ofCents(20_773_194L));
            assertThat(loan.proceeds()).isEqualTo(Money.ofCents(20_149_998L));
            assertThat(loan.haircutCost()).isEqualTo(Money.ofCents(623_196L));
        }

        @Test
        @DisplayName("the haircut cost of the period is $7,731.96")
        void haircutCost() {
            assertThat(result.funding().haircutCost()).isEqualTo(Money.ofCents(773_196L));
        }

        @Test
        @DisplayName("the sales raise exactly the payouts, to the cent")
        void raisedExactlyWhatWasNeeded() {
            assertThat(result.funding().raised()).isEqualTo(result.allocation().totalPayout());
            assertThat(result.funding().excessProceeds()).isEqualTo(Money.ZERO);
        }

        @Test
        @DisplayName("cash closes at the $200,000 buffer, never below it")
        void bufferRespected() {
            assertThat(result.closingFund().sleeve().cash()).isEqualTo(Money.ofDollars(200_000));
        }

        @Test
        @DisplayName("the sleeve closes with no T-bills and $292,268.06 of loans")
        void closingSleeve() {
            assertThat(result.closingFund().sleeve().marketValueOf(AssetClass.TBILL)).isEqualTo(Money.ZERO);
            assertThat(result.closingFund().sleeve().marketValueOf(AssetClass.LIQUID_LOAN))
                    .isEqualTo(Money.ofCents(29_226_806L));
        }
    }

    @Nested
    @DisplayName("dilution")
    class DilutionFigures {

        @Test
        @DisplayName("$7,731.96 of cost, about 1.55% of the amount redeemed")
        void costAsShareOfRedemptions() {
            assertThat(result.dilution().haircutCost()).isEqualTo(Money.ofCents(773_196L));
            assertThat(result.dilution().redemptionsPaid()).isEqualTo(Money.ofCents(49_999_998L));
            assertThat(result.dilution().costAsShareOfPaid().toPercentString(2)).isEqualTo("1.54");
        }

        @Test
        @DisplayName("the cost was borne by the 950,000 units that stayed")
        void borneByRemainingInvestors() {
            assertThat(result.dilution().remainingUnits()).isEqualTo(Units.ofWhole(950_000));
        }
    }

    @Nested
    @DisplayName("register")
    class RegisterFigures {

        @Test
        @DisplayName("units outstanding fall by exactly the 50,000 units allocated")
        void unitsOutstanding() {
            assertThat(result.closingFund().unitsOutstanding()).isEqualTo(Units.ofWhole(950_000));
            assertThat(result.closingFund().sumOfHoldings())
                    .isEqualTo(result.closingFund().unitsOutstanding());
        }

        @Test
        @DisplayName("A keeps 75,000.312496 units and B keeps 41,250.234372")
        void remainingHoldings() {
            assertThat(result.closingFund().holdingOf("A")).isEqualTo(Units.ofMicro(75_000_312_496L));
            assertThat(result.closingFund().holdingOf("B")).isEqualTo(Units.ofMicro(41_250_234_372L));
            assertThat(result.closingFund().holdingOf("Z")).isEqualTo(Units.ofWhole(829_999));
        }
    }

    @Test
    @DisplayName("running the same inputs twice produces the same digests (I8)")
    void determinism() {
        PeriodResult again = DealingPeriodEngine.run(Fixtures.workedExample());
        assertThat(again.inputDigest()).isEqualTo(result.inputDigest());
        assertThat(again.resultDigest()).isEqualTo(result.resultDigest());
    }

    private static Allocation allocationFor(String requestId) {
        return result.allocation().allocations().stream()
                .filter(allocation -> allocation.requestId().equals(requestId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no allocation for " + requestId));
    }

    private static FundingTrade tradeFor(AssetClass assetClass) {
        return result.funding().trades().stream()
                .filter(trade -> trade.assetClass() == assetClass)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no funding trade for " + assetClass));
    }
}
