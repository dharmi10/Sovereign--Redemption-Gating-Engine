package io.sovereign.domain;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Rounding;
import io.sovereign.domain.money.Units;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The value objects of §4, including the rounding directions and the cases that must throw.
 *
 * <p>Every rounding step in Sovereign is named and directional, and the direction always favours
 * the fund: the cap floors, the buffer ceilings, proceeds floor, sale sizing ceilings. These tests
 * pin each one, because a single flipped direction is how a fund pays out more than it holds.
 */
@DisplayName("money, units, NAV and rates")
class MoneyArithmeticTest {

    @Nested
    @DisplayName("Money")
    class MoneyTests {

        @Test
        @DisplayName("is held in cents and renders as a fixed-point decimal")
        void representation() {
            assertThat(Money.ofCents(24_999_687L).toPlainString()).isEqualTo("249996.87");
            assertThat(Money.ofCents(5L).toPlainString()).isEqualTo("0.05");
            assertThat(Money.ofCents(100L).toPlainString()).isEqualTo("1.00");
            assertThat(Money.ZERO.toPlainString()).isEqualTo("0.00");
            assertThat(Money.ofDollars(249_996L).cents()).isEqualTo(24_999_600L);
            assertThat(Money.ofCents(24_999_687L)).hasToString("$249996.87");
        }

        @Test
        @DisplayName("cannot be negative, because a holding the fund owes is not a negative balance")
        void negativeIsUnrepresentable() {
            assertThatThrownBy(() -> Money.ofCents(-1L))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("may not be negative");
        }

        @Test
        @DisplayName("subtraction throws rather than going negative; minusOrZero floors instead")
        void subtraction() {
            assertThat(Money.ofCents(500L).minus(Money.ofCents(200L))).isEqualTo(Money.ofCents(300L));
            assertThatThrownBy(() -> Money.ofCents(200L).minus(Money.ofCents(500L)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(Money.ofCents(200L).minusOrZero(Money.ofCents(500L))).isEqualTo(Money.ZERO);
            assertThat(Money.ofCents(500L).minusOrZero(Money.ofCents(200L))).isEqualTo(Money.ofCents(300L));
        }

        @Test
        @DisplayName("addition and multiplication overflow loudly rather than wrapping")
        void overflow() {
            assertThatThrownBy(() -> Money.ofCents(Long.MAX_VALUE).plus(Money.ofCents(1L)))
                    .isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(() -> Money.ofDollars(Long.MAX_VALUE / 10L))
                    .isInstanceOf(ArithmeticException.class);
        }

        @Test
        @DisplayName("the cap floors and the buffer ceilings, both against the fund")
        void capAndBufferRoundOppositeWays() {
            // $1,000,000.01 is chosen so 5% and 2% of it both land mid-cent.
            Money nav = Money.ofCents(100_000_001L);
            assertThat(nav.multiplyFloor(Rate.ofPercent(5))).isEqualTo(Money.ofCents(5_000_000L));
            assertThat(nav.multiplyCeil(Rate.ofPercent(2))).isEqualTo(Money.ofCents(2_000_001L));
        }

        @Test
        @DisplayName("proceeds floor and sale sizing ceilings, so a sale always covers the need")
        void haircutRoundsBothWays() {
            Money needed = Money.ofCents(20_149_998L);
            Rate threePercent = Rate.ofPercent(3);

            Money sell = needed.grossUpForHaircutCeil(threePercent);
            assertThat(sell).isEqualTo(Money.ofCents(20_773_194L));
            assertThat(sell.afterHaircutFloor(threePercent))
                    .as("the grossed-up sale realises at least what was needed")
                    .isGreaterThanOrEqualTo(needed);

            assertThat(Money.ofDollars(300_000).afterHaircutFloor(Rate.ofBasisPoints(50)))
                    .isEqualTo(Money.ofCents(29_850_000L));
            assertThat(Money.ofDollars(500_000).afterHaircutFloor(threePercent))
                    .isEqualTo(Money.ofCents(48_500_000L));
        }

        @Test
        @DisplayName("a haircut of 100% can never raise cash, and says so")
        void totalHaircut() {
            assertThat(Money.ofDollars(1_000).afterHaircutFloor(Rate.ONE)).isEqualTo(Money.ZERO);
            assertThatThrownBy(() -> Money.ofDollars(1_000).grossUpForHaircutCeil(Rate.ONE))
                    .isInstanceOf(ArithmeticException.class)
                    .hasMessageContaining("can never raise cash");
        }

        @Test
        @DisplayName("converts to units by flooring, so the fund never cancels a unit it has not paid for")
        void toUnits() {
            assertThat(Money.ofDollars(500_000).toUnitsFloor(NavPerUnit.ofDollars(10)))
                    .isEqualTo(Units.ofWhole(50_000));
            // $100.00 at $3.000000 per unit is 33.333333... units, floored.
            assertThat(Money.ofDollars(100).toUnitsFloor(NavPerUnit.ofMicro(3_000_000L)))
                    .isEqualTo(Units.ofMicro(33_333_333L));
        }

        @Test
        @DisplayName("min, max and comparisons behave as a total order")
        void ordering() {
            Money small = Money.ofCents(100L);
            Money large = Money.ofCents(200L);

            assertThat(small.min(large)).isEqualTo(small);
            assertThat(large.min(small)).isEqualTo(small);
            assertThat(small.max(large)).isEqualTo(large);
            assertThat(large.max(small)).isEqualTo(large);
            assertThat(small.isLessThan(large)).isTrue();
            assertThat(large.isGreaterThan(small)).isTrue();
            assertThat(small.compareTo(large)).isNegative();
            assertThat(Money.ZERO.isZero()).isTrue();
            assertThat(small.isPositive()).isTrue();
            assertThat(Money.ZERO.isPositive()).isFalse();
        }

        @Test
        @DisplayName("a ratio of two amounts is a floored Rate")
        void ratio() {
            assertThat(Money.ofCents(773_196L).ratioFloor(Money.ofCents(49_999_998L)))
                    .isEqualTo(Rate.ofRaw(15_463L));
            assertThat(Money.ofCents(1L).ratioFloor(Money.ofCents(2L))).isEqualTo(Rate.ofRaw(500_000L));
        }
    }

    @Nested
    @DisplayName("Units")
    class UnitsTests

    {
        @Test
        @DisplayName("is held in micro-units and renders to six places")
        void representation() {
            assertThat(Units.ofMicro(24_999_687_504L).toPlainString()).isEqualTo("24999.687504");
            assertThat(Units.ofWhole(1L).toPlainString()).isEqualTo("1.000000");
            assertThat(Units.ZERO.toPlainString()).isEqualTo("0.000000");
            assertThat(Units.ofMicro(1L)).hasToString("0.000001");
        }

        @Test
        @DisplayName("cannot be negative")
        void negativeIsUnrepresentable() {
            assertThatThrownBy(() -> Units.ofMicro(-1L))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("may not be negative");
        }

        @Test
        @DisplayName("values to the cent by flooring, which is what creates the rounding residual")
        void valueFloor() {
            // 24,999.687504 units at $10.000000 is $249,996.87504, so half a cent is discarded.
            assertThat(Units.ofMicro(24_999_687_504L).valueFloor(NavPerUnit.ofDollars(10)))
                    .isEqualTo(Money.ofCents(24_999_687L));
            assertThat(Units.ofWhole(50_000).valueFloor(NavPerUnit.ofDollars(10)))
                    .isEqualTo(Money.ofDollars(500_000));
        }

        @Test
        @DisplayName("exposes an exact value so conservation can be checked rather than approximated")
        void exactValue() {
            BigInteger exact = Units.ofMicro(24_999_687_504L)
                    .exactValueNumerator(NavPerUnit.ofDollars(10));
            // $249,996.87504, so the payout floors to $249,996.87 and 0.504 of a cent is discarded.
            BigInteger divisor = BigInteger.valueOf(Units.VALUE_DIVISOR);
            BigInteger floored = BigInteger.valueOf(24_999_687L).multiply(divisor);
            BigInteger discarded = exact.subtract(floored);

            assertThat(discarded)
                    .isEqualTo(divisor.multiply(BigInteger.valueOf(504L))
                            .divide(BigInteger.valueOf(1_000L)))
                    .as("whatever a single payout discards, it is less than one cent")
                    .isLessThan(divisor);
        }

        @Test
        @DisplayName("pro-rata floors and reports its exact discarded remainder")
        void proRata() {
            Units requested = Units.ofWhole(40_000);
            long capacity = Units.ofWhole(50_000).microUnits();
            long demand = Units.ofWhole(80_001).microUnits();

            assertThat(requested.proRataFloor(capacity, demand))
                    .isEqualTo(Units.ofMicro(24_999_687_503L));
            assertThat(requested.proRataRemainder(capacity, demand))
                    .as("the remainder is a numerator over the demand, so comparisons are exact")
                    .isGreaterThan(BigInteger.ZERO)
                    .isLessThan(BigInteger.valueOf(demand));
        }

        @Test
        @DisplayName("min, minusOrZero and the predicates")
        void helpers() {
            assertThat(Units.ofWhole(10).min(Units.ofWhole(5))).isEqualTo(Units.ofWhole(5));
            assertThat(Units.ofWhole(5).min(Units.ofWhole(10))).isEqualTo(Units.ofWhole(5));
            assertThat(Units.ofWhole(5).minusOrZero(Units.ofWhole(10))).isEqualTo(Units.ZERO);
            assertThat(Units.ofWhole(10).minusOrZero(Units.ofWhole(4))).isEqualTo(Units.ofWhole(6));
            assertThat(Units.ofWhole(10).plus(Units.ofWhole(5))).isEqualTo(Units.ofWhole(15));
            assertThat(Units.ofWhole(10).isGreaterThan(Units.ofWhole(5))).isTrue();
            assertThat(Units.ofWhole(5).isLessThan(Units.ofWhole(10))).isTrue();
            assertThat(Units.ZERO.isZero()).isTrue();
            assertThat(Units.ofWhole(1).isPositive()).isTrue();
            assertThat(Units.ofWhole(1).compareTo(Units.ofWhole(2))).isNegative();
        }
    }

    @Nested
    @DisplayName("NavPerUnit")
    class NavPerUnitTests {

        @Test
        @DisplayName("must be positive: a fund with a zero NAV per unit cannot deal")
        void mustBePositive() {
            assertThatThrownBy(() -> NavPerUnit.ofMicro(0L))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("must be positive");
            assertThatThrownBy(() -> NavPerUnit.ofMicro(-1L))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("strikes from a fund NAV and units outstanding, floored")
        void strike() {
            assertThat(NavPerUnit.strike(Money.ofDollars(10_000_000), Units.ofWhole(1_000_000)))
                    .isEqualTo(NavPerUnit.ofDollars(10));
            // $100.00 over 3 units is $33.333333... per unit, floored to the micro-dollar.
            assertThat(NavPerUnit.strike(Money.ofDollars(100), Units.ofWhole(3)))
                    .isEqualTo(NavPerUnit.ofMicro(33_333_333L));
        }

        @Test
        @DisplayName("cannot be struck with no units outstanding")
        void cannotStrikeWithoutUnits() {
            assertThatThrownBy(() -> NavPerUnit.strike(Money.ofDollars(100), Units.ZERO))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no units outstanding");
        }

        @Test
        @DisplayName("renders to six places")
        void representation() {
            assertThat(NavPerUnit.ofDollars(10).toPlainString()).isEqualTo("10.000000");
            assertThat(NavPerUnit.ofMicro(9_991_861L).toPlainString()).isEqualTo("9.991861");
            assertThat(NavPerUnit.ofDollars(10)).hasToString("$10.000000");
            assertThat(NavPerUnit.ofDollars(9).compareTo(NavPerUnit.ofDollars(10))).isNegative();
        }
    }

    @Nested
    @DisplayName("Rate")
    class RateTests {

        @Test
        @DisplayName("5% is 50,000 raw, and 50 basis points is 5,000")
        void construction() {
            assertThat(Rate.ofPercent(5).raw()).isEqualTo(50_000L);
            assertThat(Rate.ofBasisPoints(50).raw()).isEqualTo(5_000L);
            assertThat(Rate.ONE.raw()).isEqualTo(Rate.SCALE);
            assertThat(Rate.ZERO.isZero()).isTrue();
        }

        @Test
        @DisplayName("cannot be negative")
        void negativeIsUnrepresentable() {
            assertThatThrownBy(() -> Rate.ofRaw(-1L)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("renders as a percentage to a chosen number of places")
        void percentRendering() {
            assertThat(Rate.ofRaw(624_992L).toPercentString(4)).isEqualTo("62.4992");
            assertThat(Rate.ofRaw(624_992L).toPercentString(2)).isEqualTo("62.49");
            assertThat(Rate.ofRaw(624_992L).toPercentString(0)).isEqualTo("62");
            assertThat(Rate.ofPercent(5).toPercentString(0)).isEqualTo("5");
            assertThat(Rate.ofRaw(15_463L).toPercentString(2)).isEqualTo("1.54");
            assertThat(Rate.ofRaw(624_992L)).hasToString("62.4992%");
            assertThat(Rate.ofPercent(5).toPlainString()).isEqualTo("0.050000");
        }

        @Test
        @DisplayName("a stress multiplier scales a haircut and is capped at 100%")
        void scaling() {
            assertThat(Rate.ofPercent(3).scaledBy(Rate.ofRaw(2_000_000L))).isEqualTo(Rate.ofPercent(6));
            assertThat(Rate.ofPercent(3).scaledBy(Rate.ONE)).isEqualTo(Rate.ofPercent(3));
            assertThat(Rate.ofPercent(60).scaledBy(Rate.ofRaw(5_000_000L)))
                    .as("a haircut cannot exceed the whole position")
                    .isEqualTo(Rate.ONE);
        }

        @Test
        @DisplayName("comparisons")
        void ordering() {
            assertThat(Rate.ofPercent(5).isLessThan(Rate.ofPercent(7))).isTrue();
            assertThat(Rate.ofPercent(7).isLessThan(Rate.ofPercent(5))).isFalse();
            assertThat(Rate.ofPercent(5).compareTo(Rate.ofPercent(7))).isNegative();
        }
    }

    @Nested
    @DisplayName("Rounding")
    class RoundingTests {

        @Test
        @DisplayName("floor and ceiling differ by exactly one when the division is inexact")
        void floorAndCeiling() {
            assertThat(Rounding.mulDivFloor(10L, 1L, 3L)).isEqualTo(3L);
            assertThat(Rounding.mulDivCeil(10L, 1L, 3L)).isEqualTo(4L);
            assertThat(Rounding.mulDivFloor(9L, 1L, 3L)).isEqualTo(3L);
            assertThat(Rounding.mulDivCeil(9L, 1L, 3L))
                    .as("an exact division does not round up")
                    .isEqualTo(3L);
        }

        @Test
        @DisplayName("the remainder is the exact discarded numerator")
        void remainder() {
            assertThat(Rounding.mulDivRemainder(10L, 1L, 3L)).isEqualTo(BigInteger.ONE);
            assertThat(Rounding.mulDivRemainder(9L, 1L, 3L)).isEqualTo(BigInteger.ZERO);
        }

        @Test
        @DisplayName("intermediates use BigInteger, so a product that overflows a long still works")
        void largeIntermediates() {
            // micro-units times micro-dollars overflows a long long before the result does.
            long units = 1_000_000_000_000L;
            long nav = 10_000_000L;
            assertThat(Rounding.mulDivFloor(units, nav, Units.VALUE_DIVISOR))
                    .isEqualTo(1_000_000_000L);
        }

        @Test
        @DisplayName("a result that genuinely does not fit a long throws rather than wrapping")
        void resultOverflow() {
            assertThatThrownBy(() -> Rounding.mulDivFloor(Long.MAX_VALUE, 1_000L, 1L))
                    .isInstanceOf(ArithmeticException.class)
                    .hasMessageContaining("overflowed");
        }

        @Test
        @DisplayName("a non-positive denominator is rejected")
        void badDenominator() {
            assertThatThrownBy(() -> Rounding.mulDivFloor(1L, 1L, 0L))
                    .isInstanceOf(ArithmeticException.class)
                    .hasMessageContaining("denominator must be positive");
            assertThatThrownBy(() -> Rounding.mulDivCeil(1L, 1L, -1L))
                    .isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(() -> Rounding.mulDivRemainder(1L, 1L, 0L))
                    .isInstanceOf(ArithmeticException.class);
        }
    }
}
