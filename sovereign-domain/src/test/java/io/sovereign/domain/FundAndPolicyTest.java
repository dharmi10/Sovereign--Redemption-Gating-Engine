package io.sovereign.domain;

import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.SubscriptionIssuance;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.BelowMinimumAction;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.request.SubscriptionRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The fund model and the policy: construction, the invariants their constructors enforce, and the
 * register operations the engine performs on them.
 */
@DisplayName("fund model and policy")
class FundAndPolicyTest {

    @Nested
    @DisplayName("policy")
    class Policies {

        @Test
        @DisplayName("the §4 defaults")
        void defaults() {
            Policy policy = Policy.defaults();

            assertThat(policy.version()).isEqualTo(1);
            assertThat(policy.redemptionCap()).isEqualTo(Rate.ofPercent(5));
            assertThat(policy.cashBuffer()).isEqualTo(Rate.ofPercent(2));
            assertThat(policy.waterfall())
                    .containsExactly(AssetClass.CASH, AssetClass.TBILL, AssetClass.LIQUID_LOAN);
            assertThat(policy.haircutFor(AssetClass.CASH)).isEqualTo(Rate.ZERO);
            assertThat(policy.haircutFor(AssetClass.TBILL)).isEqualTo(Rate.ofBasisPoints(50));
            assertThat(policy.haircutFor(AssetClass.LIQUID_LOAN)).isEqualTo(Rate.ofPercent(3));
            assertThat(policy.fairnessMode()).isEqualTo(FairnessMode.PRO_RATA_CANCEL);
            assertThat(policy.minimumHolding()).isEqualTo(Money.ofDollars(25_000));
            assertThat(policy.belowMinimumAfterProration()).isEqualTo(BelowMinimumAction.FLAG_COMPULSORY);
            assertThat(policy.coverageWarn()).isEqualTo(Rate.ONE);
            assertThat(policy.coverageGate()).isEqualTo(Rate.ofRaw(500_000L));
            assertThat(policy.maxPaymentRetries()).isEqualTo(3);
            assertThat(policy.carriesForward()).isFalse();
        }

        @Test
        @DisplayName("every field can be set, and carry-forward mode is reported")
        void builder() {
            Policy policy = Policy.builder(4)
                    .redemptionCap(Rate.ofPercent(7))
                    .cashBuffer(Rate.ofPercent(3))
                    .waterfall(List.of(AssetClass.CASH, AssetClass.LIQUID_LOAN, AssetClass.TBILL))
                    .haircut(AssetClass.TBILL, Rate.ofBasisPoints(75))
                    .fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD)
                    .minimumHolding(Money.ofDollars(50_000))
                    .belowMinimumAfterProration(BelowMinimumAction.DEFER_TO_FULL_EXIT)
                    .coverageWarn(Rate.ofRaw(1_200_000L))
                    .coverageGate(Rate.ofRaw(600_000L))
                    .maxPaymentRetries(5)
                    .build();

            assertThat(policy.version()).isEqualTo(4);
            assertThat(policy.redemptionCap()).isEqualTo(Rate.ofPercent(7));
            assertThat(policy.cashBuffer()).isEqualTo(Rate.ofPercent(3));
            assertThat(policy.waterfall())
                    .containsExactly(AssetClass.CASH, AssetClass.LIQUID_LOAN, AssetClass.TBILL);
            assertThat(policy.haircutFor(AssetClass.TBILL)).isEqualTo(Rate.ofBasisPoints(75));
            assertThat(policy.carriesForward()).isTrue();
            assertThat(policy.minimumHolding()).isEqualTo(Money.ofDollars(50_000));
            assertThat(policy.belowMinimumAfterProration()).isEqualTo(BelowMinimumAction.DEFER_TO_FULL_EXIT);
            assertThat(policy.maxPaymentRetries()).isEqualTo(5);
        }

        @Test
        @DisplayName("a haircut map can be supplied wholesale")
        void haircutMap() {
            Map<AssetClass, Rate> haircuts = new EnumMap<>(AssetClass.class);
            haircuts.put(AssetClass.CASH, Rate.ZERO);
            haircuts.put(AssetClass.TBILL, Rate.ofPercent(1));
            haircuts.put(AssetClass.LIQUID_LOAN, Rate.ofPercent(5));

            Policy policy = Policy.builder(2).haircuts(haircuts).build();

            assertThat(policy.haircutFor(AssetClass.LIQUID_LOAN)).isEqualTo(Rate.ofPercent(5));
            assertThat(policy.haircuts())
                    .as("the stored map is immutable, so a published policy cannot be edited")
                    .isUnmodifiable();
        }

        @Test
        @DisplayName("a multiplier widens every haircut at once, as a stress scenario does")
        void haircutMultiplier() {
            Policy stressed = Policy.builder(3)
                    .haircutMultiplier(Rate.ofRaw(2_000_000L))
                    .build();

            assertThat(stressed.haircutFor(AssetClass.CASH)).isEqualTo(Rate.ZERO);
            assertThat(stressed.haircutFor(AssetClass.TBILL)).isEqualTo(Rate.ofPercent(1));
            assertThat(stressed.haircutFor(AssetClass.LIQUID_LOAN)).isEqualTo(Rate.ofPercent(6));
        }

        @Test
        @DisplayName("toBuilder copies every field to a new version, which is how a variant is published")
        void toBuilderCopiesEverything() {
            Policy original = Policy.builder(1)
                    .redemptionCap(Rate.ofPercent(7))
                    .cashBuffer(Rate.ofPercent(3))
                    .waterfall(List.of(AssetClass.TBILL, AssetClass.CASH, AssetClass.LIQUID_LOAN))
                    .haircut(AssetClass.TBILL, Rate.ofBasisPoints(75))
                    .fairnessMode(FairnessMode.PRO_RATA_CARRY_FORWARD)
                    .minimumHolding(Money.ofDollars(40_000))
                    .belowMinimumAfterProration(BelowMinimumAction.DEFER_TO_FULL_EXIT)
                    .coverageWarn(Rate.ofRaw(1_100_000L))
                    .coverageGate(Rate.ofRaw(400_000L))
                    .maxPaymentRetries(7)
                    .build();

            Policy copy = original.toBuilder(2).build();

            assertThat(copy.version()).isEqualTo(2);
            assertThat(copy.redemptionCap()).isEqualTo(original.redemptionCap());
            assertThat(copy.cashBuffer()).isEqualTo(original.cashBuffer());
            assertThat(copy.waterfall()).isEqualTo(original.waterfall());
            assertThat(copy.haircuts()).isEqualTo(original.haircuts());
            assertThat(copy.fairnessMode()).isEqualTo(original.fairnessMode());
            assertThat(copy.minimumHolding()).isEqualTo(original.minimumHolding());
            assertThat(copy.belowMinimumAfterProration())
                    .isEqualTo(original.belowMinimumAfterProration());
            assertThat(copy.coverageWarn()).isEqualTo(original.coverageWarn());
            assertThat(copy.coverageGate()).isEqualTo(original.coverageGate());
            assertThat(copy.maxPaymentRetries()).isEqualTo(original.maxPaymentRetries());
        }

        @Test
        @DisplayName("an unpublishable policy is rejected at construction")
        void validation() {
            assertThatThrownBy(() -> Policy.builder(0).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("version must be at least 1");

            assertThatThrownBy(() -> Policy.builder(1).redemptionCap(Rate.ofRaw(Rate.SCALE + 1)).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("cap may not exceed 100%");

            assertThatThrownBy(() -> Policy.builder(1).cashBuffer(Rate.ofRaw(Rate.SCALE + 1)).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("buffer may not exceed 100%");

            assertThatThrownBy(() -> Policy.builder(1).waterfall(List.of()).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("may not be empty");

            assertThatThrownBy(() -> Policy.builder(1)
                    .waterfall(List.of(AssetClass.CASH, AssetClass.CASH)).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("may not repeat an asset class");

            assertThatThrownBy(() -> Policy.builder(1).maxPaymentRetries(-1).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("maxPaymentRetries may not be negative");

            Map<AssetClass, Rate> incomplete = new EnumMap<>(AssetClass.class);
            incomplete.put(AssetClass.CASH, Rate.ZERO);
            assertThatThrownBy(() -> Policy.builder(1).haircuts(incomplete).build())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no haircut configured for");
        }
    }

    @Nested
    @DisplayName("sleeve")
    class Sleeves {

        @Test
        @DisplayName("cash cannot carry a haircut: there is nothing to discount")
        void cashHasNoHaircut() {
            assertThatThrownBy(() -> SleevePosition.of(
                    AssetClass.CASH, Money.ofDollars(100), Rate.ofPercent(1)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("cash cannot carry a haircut");
        }

        @Test
        @DisplayName("a position reports what selling all of it would raise")
        void fundableValue() {
            assertThat(SleevePosition.of(AssetClass.TBILL, Money.ofDollars(300_000),
                    Rate.ofBasisPoints(50)).fundableValue()).isEqualTo(Money.ofCents(29_850_000L));
            assertThat(SleevePosition.of(AssetClass.CASH, Money.ofDollars(1_000), Rate.ZERO)
                    .fundableValue()).isEqualTo(Money.ofDollars(1_000));
        }

        @Test
        @DisplayName("a position can be re-marked and re-haircut without mutation")
        void positionCopies() {
            SleevePosition original = SleevePosition.of(
                    AssetClass.LIQUID_LOAN, Money.ofDollars(500_000), Rate.ofPercent(3));

            assertThat(original.withMarketValue(Money.ofDollars(400_000)).marketValue())
                    .isEqualTo(Money.ofDollars(400_000));
            assertThat(original.withHaircut(Rate.ofPercent(6)).haircut()).isEqualTo(Rate.ofPercent(6));
            assertThat(original.marketValue())
                    .as("the original is untouched")
                    .isEqualTo(Money.ofDollars(500_000));
        }

        @Test
        @DisplayName("an empty sleeve reads as zero everywhere rather than throwing")
        void emptySleeve() {
            Sleeve empty = Sleeve.empty();

            assertThat(empty.cash()).isEqualTo(Money.ZERO);
            assertThat(empty.marketValueOf(AssetClass.TBILL)).isEqualTo(Money.ZERO);
            assertThat(empty.haircutOf(AssetClass.LIQUID_LOAN)).isEqualTo(Rate.ZERO);
            assertThat(empty.totalMarketValue()).isEqualTo(Money.ZERO);
            assertThat(empty.inOrder()).isEmpty();
        }

        @Test
        @DisplayName("positions are iterated in asset-class order, never in hash order")
        void deterministicOrder() {
            Sleeve sleeve = Fixtures.workedExampleSleeve();

            assertThat(sleeve.inOrder()).extracting(SleevePosition::assetClass)
                    .containsExactly(AssetClass.CASH, AssetClass.TBILL, AssetClass.LIQUID_LOAN);
            assertThat(sleeve.totalMarketValue()).isEqualTo(Money.ofDollars(1_000_000));
        }

        @Test
        @DisplayName("a duplicate position is a construction error")
        void duplicatePosition() {
            assertThatThrownBy(() -> Sleeve.of(
                    SleevePosition.of(AssetClass.CASH, Money.ofDollars(1), Rate.ZERO),
                    SleevePosition.of(AssetClass.CASH, Money.ofDollars(2), Rate.ZERO)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("duplicate sleeve position");
        }

        @Test
        @DisplayName("cash moves in and out, and a position can be replaced, keeping the haircut")
        void cashMovements() {
            Sleeve sleeve = Fixtures.workedExampleSleeve();

            assertThat(sleeve.plusCash(Money.ofDollars(50_000)).cash())
                    .isEqualTo(Money.ofDollars(250_000));
            assertThat(sleeve.minusCash(Money.ofDollars(50_000)).cash())
                    .isEqualTo(Money.ofDollars(150_000));
            assertThat(sleeve.withPosition(AssetClass.TBILL, Money.ofDollars(100_000)))
                    .satisfies(updated -> {
                        assertThat(updated.marketValueOf(AssetClass.TBILL))
                                .isEqualTo(Money.ofDollars(100_000));
                        assertThat(updated.haircutOf(AssetClass.TBILL))
                                .as("replacing the value keeps the haircut")
                                .isEqualTo(Rate.ofBasisPoints(50));
                    });

            assertThatThrownBy(() -> sleeve.minusCash(Money.ofDollars(500_000)))
                    .as("a sleeve position below zero is a modelling error, not a balance")
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("a haircut multiplier widens every position's haircut")
        void haircutMultiplier() {
            Sleeve stressed = Fixtures.workedExampleSleeve()
                    .withHaircutMultiplier(Rate.ofRaw(2_000_000L));

            assertThat(stressed.haircutOf(AssetClass.CASH)).isEqualTo(Rate.ZERO);
            assertThat(stressed.haircutOf(AssetClass.TBILL)).isEqualTo(Rate.ofPercent(1));
            assertThat(stressed.haircutOf(AssetClass.LIQUID_LOAN)).isEqualTo(Rate.ofPercent(6));
        }
    }

    @Nested
    @DisplayName("fund and investors")
    class Funds {

        @Test
        @DisplayName("units outstanding are derived from the holdings, not supplied")
        void unitsAreDerived() {
            Fund fund = Fixtures.workedExampleFund();

            assertThat(fund.unitsOutstanding()).isEqualTo(Units.ofWhole(1_000_000));
            assertThat(fund.sumOfHoldings()).isEqualTo(fund.unitsOutstanding());
            assertThat(fund.nav()).isEqualTo(Money.ofDollars(10_000_000));
            assertThat(fund.navPerUnit()).isEqualTo(NavPerUnit.ofDollars(10));
        }

        @Test
        @DisplayName("investors are iterated in id order, whatever order they were supplied in")
        void deterministicOrder() {
            Fund fund = Fund.of("f", Money.ofDollars(100), Sleeve.empty(), List.of(
                    Investor.of("zeta", Units.ofWhole(1)),
                    Investor.of("alpha", Units.ofWhole(2)),
                    Investor.of("mid", Units.ofWhole(3))));

            assertThat(fund.investorsInIdOrder()).extracting(Investor::id)
                    .containsExactly("alpha", "mid", "zeta");
            assertThat(fund.holdings()).isUnmodifiable();
        }

        @Test
        @DisplayName("a duplicate investor and a blank id are construction errors")
        void validation() {
            assertThatThrownBy(() -> Fund.of("f", Money.ZERO, Sleeve.empty(), List.of(
                    Investor.of("A", Units.ofWhole(1)),
                    Investor.of("A", Units.ofWhole(2)))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("duplicate investor");

            assertThatThrownBy(() -> Fund.of(" ", Money.ZERO, Sleeve.empty(), List.of()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("fund id may not be blank");

            assertThatThrownBy(() -> Investor.of("", Units.ZERO))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("investor id may not be blank");
        }

        @Test
        @DisplayName("an unknown investor is an error to look up but reads as zero to query")
        void unknownInvestor() {
            Fund fund = Fixtures.workedExampleFund();

            assertThat(fund.hasInvestor("A")).isTrue();
            assertThat(fund.hasInvestor("NOBODY")).isFalse();
            assertThat(fund.holdingOf("NOBODY")).isEqualTo(Units.ZERO);
            assertThat(fund.investor("A").holding()).isEqualTo(Units.ofWhole(100_000));
            assertThatThrownBy(() -> fund.investor("NOBODY"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("unknown investor");
        }

        @Test
        @DisplayName("cancelling units reduces the holding and the fund total together")
        void cancelUnits() {
            Fund after = Fixtures.workedExampleFund().cancelUnits("A", Units.ofWhole(40_000));

            assertThat(after.holdingOf("A")).isEqualTo(Units.ofWhole(60_000));
            assertThat(after.unitsOutstanding()).isEqualTo(Units.ofWhole(960_000));
            assertThat(after.sumOfHoldings()).isEqualTo(after.unitsOutstanding());
        }

        @Test
        @DisplayName("issuing units creates the holding when the investor is new")
        void issueUnits() {
            Fund after = Fixtures.workedExampleFund()
                    .issueUnits("NEW", Units.ofWhole(5_000))
                    .issueUnits("A", Units.ofWhole(1_000));

            assertThat(after.holdingOf("NEW")).isEqualTo(Units.ofWhole(5_000));
            assertThat(after.holdingOf("A")).isEqualTo(Units.ofWhole(101_000));
            assertThat(after.unitsOutstanding()).isEqualTo(Units.ofWhole(1_006_000));
            assertThat(after.sumOfHoldings()).isEqualTo(after.unitsOutstanding());
        }

        @Test
        @DisplayName("a zero movement is a no-op, not a rewrite of the register")
        void zeroMovements() {
            Fund fund = Fixtures.workedExampleFund();

            assertThat(fund.cancelUnits("A", Units.ZERO)).isSameAs(fund);
            assertThat(fund.issueUnits("A", Units.ZERO)).isSameAs(fund);
        }

        @Test
        @DisplayName("the sleeve and the loan book can be replaced without touching the register")
        void replaceValuations() {
            Fund fund = Fixtures.workedExampleFund();

            Fund reMarked = fund.withIlliquidBookValue(Money.ofDollars(8_000_000));
            assertThat(reMarked.illiquidBookValue()).isEqualTo(Money.ofDollars(8_000_000));
            assertThat(reMarked.nav()).isEqualTo(Money.ofDollars(9_000_000));
            assertThat(reMarked.unitsOutstanding()).isEqualTo(fund.unitsOutstanding());

            Fund drained = fund.withSleeve(Sleeve.empty());
            assertThat(drained.nav()).isEqualTo(Money.ofDollars(9_000_000));
            assertThat(drained.sleeve().cash()).isEqualTo(Money.ZERO);
        }

        @Test
        @DisplayName("investor arithmetic and ordering")
        void investorHelpers() {
            Investor investor = Investor.of("A", Units.ofWhole(100));

            assertThat(investor.plus(Units.ofWhole(50)).holding()).isEqualTo(Units.ofWhole(150));
            assertThat(investor.minus(Units.ofWhole(40)).holding()).isEqualTo(Units.ofWhole(60));
            assertThat(investor.withHolding(Units.ofWhole(7)).holding()).isEqualTo(Units.ofWhole(7));
            assertThat(investor.compareTo(Investor.of("B", Units.ZERO))).isNegative();
        }
    }

    @Nested
    @DisplayName("requests and period inputs")
    class Requests {

        @Test
        @DisplayName("a redemption request carries its tier, full-exit flag and client id")
        void redemptionCopies() {
            RedemptionRequest request = RedemptionRequest.of("R1", "A", Units.ofWhole(100), 7L);

            assertThat(request.clientRequestId()).isEqualTo("R1");
            assertThat(request.receivedSequence()).isEqualTo(7L);
            assertThat(request.tier()).isEqualTo(RequestTier.NEW);
            assertThat(request.fullExit()).isFalse();

            assertThat(request.asFullExit().fullExit()).isTrue();
            assertThat(request.inTier(RequestTier.COMPULSORY).tier()).isEqualTo(RequestTier.COMPULSORY);
            assertThat(request.withRequestedUnits(Units.ofWhole(50)).requestedUnits())
                    .isEqualTo(Units.ofWhole(50));
            assertThat(request.requestedUnits())
                    .as("the original is untouched")
                    .isEqualTo(Units.ofWhole(100));
        }

        @Test
        @DisplayName("blank ids are rejected")
        void redemptionValidation() {
            assertThatThrownBy(() -> new RedemptionRequest(
                    " ", "c", "A", Units.ofWhole(1), 0L, RequestTier.NEW, false))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("request id may not be blank");

            assertThatThrownBy(() -> new RedemptionRequest(
                    "R", "c", " ", Units.ofWhole(1), 0L, RequestTier.NEW, false))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("investor id may not be blank");
        }

        @Test
        @DisplayName("a subscription must bring cash, and sorts by request id")
        void subscriptionValidation() {
            SubscriptionRequest subscription =
                    SubscriptionRequest.of("S1", "A", Money.ofDollars(100));

            assertThat(subscription.cash()).isEqualTo(Money.ofDollars(100));
            assertThat(subscription.clientRequestId()).isEqualTo("S1");
            assertThat(subscription.compareTo(SubscriptionRequest.of("S2", "A", Money.ofDollars(1))))
                    .isNegative();

            assertThatThrownBy(() -> SubscriptionRequest.of("S", "A", Money.ZERO))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("more than zero cash");
            assertThatThrownBy(() -> SubscriptionRequest.of(" ", "A", Money.ofDollars(1)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("request id may not be blank");
            assertThatThrownBy(() -> SubscriptionRequest.of("S", " ", Money.ofDollars(1)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("investor id may not be blank");
        }

        @Test
        @DisplayName("issuances sort by request id")
        void issuanceOrdering() {
            SubscriptionIssuance first = new SubscriptionIssuance(
                    "S1", "A", Money.ofDollars(100), Units.ofWhole(10));
            SubscriptionIssuance second = new SubscriptionIssuance(
                    "S2", "B", Money.ofDollars(100), Units.ofWhole(10));

            assertThat(first.compareTo(second)).isNegative();
        }

        @Test
        @DisplayName("period inputs sort their books on the way in, so no caller controls order")
        void inputsSortTheirBooks() {
            PeriodInputs inputs = Fixtures.withRequestsAndSubscriptions(
                    List.of(
                            RedemptionRequest.of("REQ-C", "C", Units.ofWhole(1), 3L),
                            RedemptionRequest.of("REQ-A", "A", Units.ofWhole(1), 1L)),
                    List.of(
                            SubscriptionRequest.of("SUB-B", "NEW-B", Money.ofDollars(1)),
                            SubscriptionRequest.of("SUB-A", "NEW-A", Money.ofDollars(1))));

            assertThat(inputs.redemptions()).extracting(RedemptionRequest::requestId)
                    .containsExactly("REQ-A", "REQ-C");
            assertThat(inputs.subscriptions()).extracting(SubscriptionRequest::requestId)
                    .containsExactly("SUB-A", "SUB-B");
        }

        @Test
        @DisplayName("a blank period id is rejected")
        void inputsValidation() {
            assertThatThrownBy(() -> PeriodInputs.of(" ", Fixtures.DEALING_DATE,
                    Fixtures.workedExampleFund(), List.of(), List.of(), Policy.defaults()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("period id may not be blank");
        }

        @Test
        @DisplayName("underPolicy swaps the policy and leaves everything else alone")
        void underPolicy() {
            PeriodInputs base = Fixtures.workedExample();
            Policy other = Policy.builder(9).redemptionCap(Rate.ofPercent(9)).build();
            PeriodInputs swapped = base.underPolicy(other);

            assertThat(swapped.policy()).isEqualTo(other);
            assertThat(swapped.periodId()).isEqualTo(base.periodId());
            assertThat(swapped.strikeNav()).isEqualTo(base.strikeNav());
            assertThat(swapped.navPerUnit()).isEqualTo(base.navPerUnit());
            assertThat(swapped.redemptions()).isEqualTo(base.redemptions());
            assertThat(swapped.openingFund()).isEqualTo(base.openingFund());
        }
    }
}
