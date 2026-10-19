package io.sovereign.domain.allocation;

/**
 * What happened to the part of a request that capacity could not fill.
 */
public enum RemainderDisposition {

    /** Nothing was left unfilled. */
    NONE,

    /** Cancelled under {@code PRO_RATA_CANCEL}; the investor must resubmit next period. */
    CANCELLED,

    /** Queued under {@code PRO_RATA_CARRY_FORWARD}; filled ahead of new requests next period. */
    CARRIED_FORWARD
}
