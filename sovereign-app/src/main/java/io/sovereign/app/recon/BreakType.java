package io.sovereign.app.recon;

/**
 * The break classification of §7. The type is what tells an operations team whether to chase the
 * transfer agent, chase the bank, or simply wait.
 */
public enum BreakType {

    /** Both sides have the record; the values differ beyond tolerance. */
    QUANTITY_BREAK,

    /** Sovereign has a position the agent's file does not. */
    MISSING_AT_TA,

    /** The agent's file has a position Sovereign does not. */
    MISSING_INTERNAL,

    /**
     * The difference is fully explained by something instructed but not yet settled. Auto-clears
     * when it settles, and ages by business day until then — which is the point: a timing break
     * that stops aging has stopped being a timing break.
     */
    TIMING
}
