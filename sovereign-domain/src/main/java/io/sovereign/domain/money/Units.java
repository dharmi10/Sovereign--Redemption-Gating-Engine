package io.sovereign.domain.money;

import java.math.BigInteger;

/**
 * A number of fund units held as an integer number of micro-units (6 decimal places). Redemptions
 * are always requested in units, never in cash, because the NAV they deal at is not yet known at
 * request time.
 */
public record Units(long microUnits) implements Comparable<Units> {

    public static final long SCALE = 1_000_000L;
    public static final Units ZERO = new Units(0L);

    /** The divisor turning micro-units times micro-dollars-per-unit into cents. */
    public static final long VALUE_DIVISOR = SCALE * NavPerUnit.SCALE / Money.SCALE;

    public Units {
        if (microUnits < 0) {
            throw new IllegalArgumentException("Units may not be negative: " + microUnits + " micro-units");
        }
    }

    public static Units ofMicro(long microUnits) {
        return new Units(microUnits);
    }

    /** Convenience for fixtures and tests; business code works in micro-units. */
    public static Units ofWhole(long units) {
        return new Units(Math.multiplyExact(units, SCALE));
    }

    public Units plus(Units other) {
        return new Units(Math.addExact(microUnits, other.microUnits));
    }

    public Units minus(Units other) {
        return new Units(Math.subtractExact(microUnits, other.microUnits));
    }

    public Units minusOrZero(Units other) {
        return microUnits <= other.microUnits ? ZERO : new Units(microUnits - other.microUnits);
    }

    public Units min(Units other) {
        return microUnits <= other.microUnits ? this : other;
    }

    public boolean isZero() {
        return microUnits == 0L;
    }

    public boolean isPositive() {
        return microUnits > 0L;
    }

    public boolean isLessThan(Units other) {
        return microUnits < other.microUnits;
    }

    public boolean isGreaterThan(Units other) {
        return microUnits > other.microUnits;
    }

    /**
     * The cash value of these units at {@code navPerUnit}, floored to the cent. A payout uses this,
     * so the sub-cent remainder it discards is booked to the fund rounding account.
     */
    public Money valueFloor(NavPerUnit navPerUnit) {
        return new Money(Rounding.mulDivFloor(microUnits, navPerUnit.raw(), VALUE_DIVISOR));
    }

    /**
     * The exact cash value of these units, as a numerator over {@link #VALUE_DIVISOR}. No rounding
     * happens here, which is what lets the conservation invariant compare a sum of floored payouts
     * plus the rounding residual against the exact value and demand equality rather than closeness.
     */
    public BigInteger exactValueNumerator(NavPerUnit navPerUnit) {
        return BigInteger.valueOf(microUnits).multiply(BigInteger.valueOf(navPerUnit.raw()));
    }

    /** {@code floor(this * numerator / denominator)}, for pro-rata shares. */
    public Units proRataFloor(long numerator, long denominator) {
        return new Units(Rounding.mulDivFloor(microUnits, numerator, denominator));
    }

    /** The exact fractional remainder discarded by {@link #proRataFloor}, for largest-remainder. */
    public BigInteger proRataRemainder(long numerator, long denominator) {
        return Rounding.mulDivRemainder(microUnits, numerator, denominator);
    }

    @Override
    public int compareTo(Units other) {
        return Long.compare(microUnits, other.microUnits);
    }

    public String toPlainString() {
        return microUnits / SCALE + "." + String.format("%06d", microUnits % SCALE);
    }

    @Override
    public String toString() {
        return toPlainString();
    }
}
