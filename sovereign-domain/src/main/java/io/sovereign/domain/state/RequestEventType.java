package io.sovereign.domain.state;

/**
 * The events that move a redemption request through §6's table. Named exactly as the events are
 * named in the event store, so a log line and a transition table read the same.
 */
public enum RequestEventType {
    RedemptionRequested,
    RequestAccepted,
    RequestRejected,
    AllocationComputed,
    AllocationComputedZero,
    PeriodFunded,
    PaymentInstructed,
    PaymentSettled,
    PaymentFailed,
    PaymentHeld
}
