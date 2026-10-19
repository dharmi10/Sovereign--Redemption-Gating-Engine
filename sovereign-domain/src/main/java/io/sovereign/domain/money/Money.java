package io.sovereign.domain.money;

/**
 * An amount of USD held as an integer number of cents. Never negative: a holding, a sleeve
 * position and a payout are all quantities the fund either has or owes, and a negative one is a
 * modelling error rather than a value worth representing.
 */
public record Money(long cents) implements Comparable<Money> {

    public static final long SCALE = 100L;
    public static final Money ZERO = new Money(0L);

    public Money {
        if (cents < 0) {
            throw new IllegalArgumentException("Money may not be negative: " + cents + " cents");
        }
    }

    public static Money ofCents(long cents) {
        return new Money(cents);
    }

    /** Convenience for fixtures and tests; business code works in cents. */
    public static Money ofDollars(long dollars) {
        return new Money(Math.multiplyExact(dollars, SCALE));
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(cents, other.cents));
    }

    /** Throws if the result would be negative; use {@link #minusOrZero} where a floor is intended. */
    public Money minus(Money other) {
        return new Money(Math.subtractExact(cents, other.cents));
    }

    public Money minusOrZero(Money other) {
        return cents <= other.cents ? ZERO : new Money(cents - other.cents);
    }

    public Money min(Money other) {
        return cents <= other.cents ? this : other;
    }

    public Money max(Money other) {
        return cents >= other.cents ? this : other;
    }

    public boolean isZero() {
        return cents == 0L;
    }

    public boolean isPositive() {
        return cents > 0L;
    }

    public boolean isLessThan(Money other) {
        return cents < other.cents;
    }

    public boolean isGreaterThan(Money other) {
        return cents > other.cents;
    }

    /** {@code floor(this * rate)}. Used for the redemption cap. */
    public Money multiplyFloor(Rate rate) {
        return new Money(Rounding.mulDivFloor(cents, rate.raw(), Rate.SCALE));
    }

    /** {@code ceil(this * rate)}. Used for the cash buffer, which rounds against the fund. */
    public Money multiplyCeil(Rate rate) {
        return new Money(Rounding.mulDivCeil(cents, rate.raw(), Rate.SCALE));
    }

    /**
     * Sale proceeds after a haircut: {@code floor(this * (1 - haircut))}. The fund never books
     * more proceeds than the sale could realise, so this floors.
     */
    public Money afterHaircutFloor(Rate haircut) {
        return new Money(Rounding.mulDivFloor(cents, Rate.SCALE - haircut.raw(), Rate.SCALE));
    }

    /**
     * The market value that must be sold at this haircut to realise {@code this} in proceeds:
     * {@code ceil(this / (1 - haircut))}. Ceiling, so the sale always covers the need.
     */
    public Money grossUpForHaircutCeil(Rate haircut) {
        long net = Rate.SCALE - haircut.raw();
        if (net <= 0) {
            throw new ArithmeticException("a haircut of 100% or more can never raise cash");
        }
        return new Money(Rounding.mulDivCeil(cents, Rate.SCALE, net));
    }

    /**
     * How many units this amount of cash buys at {@code navPerUnit}, floored to the micro-unit so
     * the fund never issues or cancels a unit it has not been paid for.
     */
    public Units toUnitsFloor(NavPerUnit navPerUnit) {
        return new Units(Rounding.mulDivFloor(cents, Units.SCALE * NavPerUnit.SCALE / SCALE, navPerUnit.raw()));
    }

    /** The fraction {@code this / other}, as a {@link Rate}, floored. */
    public Rate ratioFloor(Money other) {
        return new Rate(Rounding.mulDivFloor(cents, Rate.SCALE, other.cents));
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, other.cents);
    }

    /** Fixed-point decimal rendering, for statements, CSV and canonical display. */
    public String toPlainString() {
        return cents / SCALE + "." + String.format("%02d", cents % SCALE);
    }

    @Override
    public String toString() {
        return "$" + toPlainString();
    }
}
