package io.sovereign.domain.money;

import java.math.BigInteger;

/**
 * Every multiplication and division in the domain passes through here. Each call names its
 * direction explicitly, so no rounding step in Sovereign is implicit or accidental.
 *
 * <p>Intermediates are {@link BigInteger} because the products involved (micro-units times
 * micro-dollars) overflow {@code long} long before the result does.
 */
public final class Rounding {

    private Rounding() {
    }

    /** {@code floor(value * numerator / denominator)}. */
    public static long mulDivFloor(long value, long numerator, long denominator) {
        requirePositiveDenominator(denominator);
        BigInteger product = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator));
        return toLongExact(floorDiv(product, BigInteger.valueOf(denominator)));
    }

    /** {@code ceil(value * numerator / denominator)}. */
    public static long mulDivCeil(long value, long numerator, long denominator) {
        requirePositiveDenominator(denominator);
        BigInteger product = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator));
        return toLongExact(ceilDiv(product, BigInteger.valueOf(denominator)));
    }

    /**
     * The fractional part of {@code value * numerator / denominator}, expressed as the numerator
     * of a fraction over {@code denominator}. Used by largest-remainder allocation, which must
     * compare remainders exactly rather than through a lossy {@code double}.
     */
    public static BigInteger mulDivRemainder(long value, long numerator, long denominator) {
        requirePositiveDenominator(denominator);
        BigInteger product = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator));
        BigInteger d = BigInteger.valueOf(denominator);
        return product.subtract(floorDiv(product, d).multiply(d));
    }

    private static BigInteger floorDiv(BigInteger numerator, BigInteger denominator) {
        BigInteger[] qr = numerator.divideAndRemainder(denominator);
        if (qr[1].signum() < 0) {
            return qr[0].subtract(BigInteger.ONE);
        }
        return qr[0];
    }

    private static BigInteger ceilDiv(BigInteger numerator, BigInteger denominator) {
        BigInteger[] qr = numerator.divideAndRemainder(denominator);
        if (qr[1].signum() > 0) {
            return qr[0].add(BigInteger.ONE);
        }
        return qr[0];
    }

    private static long toLongExact(BigInteger value) {
        if (value.bitLength() > 63) {
            throw new ArithmeticException("money or unit arithmetic overflowed a long: " + value);
        }
        return value.longValueExact();
    }

    private static void requirePositiveDenominator(long denominator) {
        if (denominator <= 0) {
            throw new ArithmeticException("denominator must be positive, was " + denominator);
        }
    }
}
