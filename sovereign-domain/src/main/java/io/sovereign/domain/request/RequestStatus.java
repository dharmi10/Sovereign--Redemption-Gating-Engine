package io.sovereign.domain.request;

/**
 * The lifecycle of a redemption request, as tabled in §6. {@code SETTLED}, {@code REJECTED} and
 * {@code UNFILLED} are terminal; no code path leaves them.
 */
public enum RequestStatus {
    REQUESTED,
    ACCEPTED,
    REJECTED,
    ALLOCATED,
    UNFILLED,
    FUNDED,
    PAYMENT_INSTRUCTED,
    SETTLED,
    FAILED,
    HELD;

    public boolean isTerminal() {
        return this == SETTLED || this == REJECTED || this == UNFILLED;
    }
}
