package io.sovereign.domain.money;

/**
 * A fraction held as an integer with six decimal places, so 5% is 50,000 and 100% is 1,000,000.
 * Caps, buffers, haircuts and fill fractions are all rates.
 */
public record Rate(long raw) implements Comparable<Rate> {

    public static final long SCALE = 1_000_000L;
    public static final Rate ZERO = new Rate(0L);
    public static final Rate ONE = new Rate(SCALE);

    public Rate {
        if (raw < 0) {
            throw new IllegalArgumentException("Rate may not be negative: " + raw);
        }
    }

    public static Rate ofRaw(long raw) {
        return new Rate(raw);
    }

    /** {@code Rate.ofPercent(5)} is 5%. */
    public static Rate ofPercent(long percent) {
        return new Rate(Math.multiplyExact(percent, SCALE / 100L));
    }

    /** {@code Rate.ofBasisPoints(50)} is 0.50%. */
    public static Rate ofBasisPoints(long basisPoints) {
        return new Rate(Math.multiplyExact(basisPoints, SCALE / 10_000L));
    }

    /** Scales a policy haircut by a stress multiplier, capped at 100%. */
    public Rate scaledBy(Rate multiplier) {
        long scaled = Rounding.mulDivFloor(raw, multiplier.raw, SCALE);
        return new Rate(Math.min(scaled, SCALE));
    }

    public boolean isZero() {
        return raw == 0L;
    }

    public boolean isLessThan(Rate other) {
        return raw < other.raw;
    }

    @Override
    public int compareTo(Rate other) {
        return Long.compare(raw, other.raw);
    }

    public String toPlainString() {
        return raw / SCALE + "." + String.format("%06d", raw % SCALE);
    }

    /** Percentage rendering for statements, e.g. {@code 62.4992%}. */
    public String toPercentString(int decimals) {
        long percentScale = SCALE / 100L;
        long whole = raw / percentScale;
        long fraction = raw % percentScale;
        if (decimals == 0) {
            return Long.toString(whole);
        }
        String padded = String.format("%04d", fraction);
        return whole + "." + (decimals >= padded.length() ? padded : padded.substring(0, decimals));
    }

    @Override
    public String toString() {
        return toPercentString(4) + "%";
    }
}
