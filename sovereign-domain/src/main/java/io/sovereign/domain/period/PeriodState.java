package io.sovereign.domain.period;

/**
 * The dealing period lifecycle of §6. Only a {@code CLOSED} period may be replayed or compared
 * counterfactually, because only then are its inputs final.
 */
public enum PeriodState {
    OPEN,
    CUT_OFF,
    PRICED,
    ALLOCATED,
    FUNDING,
    SETTLING,
    CLOSED;

    public boolean isAtLeast(PeriodState other) {
        return ordinal() >= other.ordinal();
    }

    public boolean isBefore(PeriodState other) {
        return ordinal() < other.ordinal();
    }

    /** The next state in the lifecycle, or this one when already closed. */
    public PeriodState next() {
        PeriodState[] all = values();
        return this == CLOSED ? CLOSED : all[ordinal() + 1];
    }
}
