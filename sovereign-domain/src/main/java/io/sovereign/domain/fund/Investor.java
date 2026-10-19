package io.sovereign.domain.fund;

import io.sovereign.domain.money.Units;

/**
 * An investor and the units they hold. Investor ids are compared as strings and sort ascending;
 * that ordering is the documented tie-break in largest-remainder allocation, so it is part of the
 * engine's determinism rather than a display detail.
 */
public record Investor(String id, Units holding) implements Comparable<Investor> {

    public Investor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("investor id may not be blank");
        }
    }

    public static Investor of(String id, Units holding) {
        return new Investor(id, holding);
    }

    public Investor withHolding(Units newHolding) {
        return new Investor(id, newHolding);
    }

    public Investor minus(Units redeemed) {
        return new Investor(id, holding.minus(redeemed));
    }

    public Investor plus(Units issued) {
        return new Investor(id, holding.plus(issued));
    }

    @Override
    public int compareTo(Investor other) {
        return id.compareTo(other.id);
    }
}
