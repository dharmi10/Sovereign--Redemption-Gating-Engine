package io.sovereign.domain.request;

/**
 * Priority tiers used only in {@code PRO_RATA_CARRY_FORWARD} mode. Capacity fills a tier
 * completely before the next tier receives anything; whichever tier capacity runs out in is the
 * one that gets pro-rated.
 *
 * <p>Declaration order is priority order, and {@link #ordinal()} is relied on for sorting.
 */
public enum RequestTier {

    /** An investor pushed below the minimum holding by a previous pro-ration. Front of the queue. */
    COMPULSORY,

    /** The unfilled remainder of a request carried forward from an earlier period. */
    CARRIED_FORWARD,

    /** A request first submitted in this period. */
    NEW
}
