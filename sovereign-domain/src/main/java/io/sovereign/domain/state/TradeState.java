package io.sovereign.domain.state;

/**
 * A funding trade's lifecycle. A period cannot reach {@code SETTLING} while any of its trades is
 * unsettled: the fund pays investors out of cash it has actually received, never out of a sale it
 * merely expects to settle (T05).
 */
public enum TradeState {
    PROPOSED,
    EXECUTED,
    SETTLED,
    FAILED;

    public boolean isSettled() {
        return this == SETTLED;
    }
}
