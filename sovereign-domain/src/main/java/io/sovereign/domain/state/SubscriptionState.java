package io.sovereign.domain.state;

/**
 * A subscription's lifecycle. Cash that has not arrived by the dealing date cancels the
 * subscription rather than issuing units against a promise.
 */
public enum SubscriptionState {
    REQUESTED,
    ACCEPTED,
    CASH_RECEIVED,
    UNITS_ISSUED,
    CANCELLED;

    public boolean isTerminal() {
        return this == UNITS_ISSUED || this == CANCELLED;
    }
}
