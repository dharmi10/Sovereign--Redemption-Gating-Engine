package io.sovereign.domain.gate;

/**
 * What the gate did to this period's redemptions.
 */
public enum GateState {

    /** Demand was within capacity; every request filled. */
    OPEN,

    /** Demand exceeded capacity and capacity was the cap: the fund chose to limit redemptions. */
    PRORATED_BY_CAP,

    /** Demand exceeded capacity and capacity was the sleeve: the fund could not reach its own cap. */
    LIMITED_BY_LIQUIDITY,

    /** Redemptions are not being processed at all. Reserved for board action, never automatic. */
    SUSPENDED
}
