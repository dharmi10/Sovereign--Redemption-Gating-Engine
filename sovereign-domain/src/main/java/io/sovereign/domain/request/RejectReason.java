package io.sovereign.domain.request;

/**
 * Why a request was refused at intake. These codes are stable: they appear in events, in the API's
 * RFC 9457 problem details and in tests, so renaming one is a breaking change.
 */
public enum RejectReason {

    /** The investor is not on the register. */
    UNKNOWN_INVESTOR,

    /** Requested units exceed the holding less units already reserved by other pending requests. */
    INSUFFICIENT_UNITS,

    /** A partial redemption that would leave the remaining holding below the minimum. */
    MIN_HOLDING,

    /** Received after the cutoff; the request belongs to the next period, not this one. */
    AFTER_CUTOFF,

    /** Units requested were zero or negative. */
    NON_POSITIVE_UNITS
}
