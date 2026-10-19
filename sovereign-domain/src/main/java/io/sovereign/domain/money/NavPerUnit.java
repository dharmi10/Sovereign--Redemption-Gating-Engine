package io.sovereign.domain.money;

/**
 * Net asset value per unit, held as micro-dollars per unit (6 decimal places). Struck by the fund
 * administrator for a dealing date, and locked once allocation has run.
 */
public record NavPerUnit(long raw) implements Comparable<NavPerUnit> {

    public static final long SCALE = 1_000_000L;

    public NavPerUnit {
        if (raw <= 0) {
            throw new IllegalArgumentException("NAV per unit must be positive: " + raw);
        }
    }

    public static NavPerUnit ofMicro(long raw) {
        return new NavPerUnit(raw);
    }

    public static NavPerUnit ofDollars(long dollars) {
        return new NavPerUnit(Math.multiplyExact(dollars, SCALE));
    }

    /**
     * NAV per unit struck from a fund-level NAV and the units outstanding, floored to the
     * micro-dollar. The administrator strikes this in practice; Sovereign derives it in the
     * simulator, where no administrator exists.
     */
    public static NavPerUnit strike(Money nav, Units unitsOutstanding) {
        if (!unitsOutstanding.isPositive()) {
            throw new IllegalArgumentException("cannot strike a NAV per unit with no units outstanding");
        }
        return new NavPerUnit(Rounding.mulDivFloor(nav.cents(), Units.VALUE_DIVISOR, unitsOutstanding.microUnits()));
    }

    @Override
    public int compareTo(NavPerUnit other) {
        return Long.compare(raw, other.raw);
    }

    public String toPlainString() {
        return raw / SCALE + "." + String.format("%06d", raw % SCALE);
    }

    @Override
    public String toString() {
        return "$" + toPlainString();
    }
}
