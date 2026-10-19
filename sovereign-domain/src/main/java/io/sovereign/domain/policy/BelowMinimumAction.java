package io.sovereign.domain.policy;

/**
 * What to do when pro-ration would leave an investor holding less than the minimum. Rejecting the
 * request at that point would punish the investor for other investors' demand, and forcing a full
 * exit would breach the cap, so neither is an option.
 */
public enum BelowMinimumAction {

    /** Fill as computed, and flag the investor for priority compulsory redemption next period. */
    FLAG_COMPULSORY,

    /** Carry the whole request forward instead, so the investor exits in one piece later. */
    DEFER_TO_FULL_EXIT
}
