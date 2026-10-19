package io.sovereign.domain.policy;

/**
 * How the unfilled part of a pro-rated redemption request is treated.
 *
 * <p>The trade-off is real and unresolved in the industry: cancelling is trivial to audit but
 * rewards an investor who over-requests to inflate their share of the fraction, while carrying
 * forward rewards patience and can build a queue that never clears in a prolonged stress.
 */
public enum FairnessMode {

    /** The unfilled remainder is cancelled; the investor must resubmit next period. */
    PRO_RATA_CANCEL,

    /** The unfilled remainder stays queued and is filled ahead of new requests next period. */
    PRO_RATA_CARRY_FORWARD
}
