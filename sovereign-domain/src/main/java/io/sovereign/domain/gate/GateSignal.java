package io.sovereign.domain.gate;

/**
 * A forward-looking warning about next period, recorded on this period's result. A signal never
 * changes what this period paid; it changes what next period is allowed to do.
 */
public enum GateSignal {

    /** Coverage for next period is at or above {@code coverageWarn}. Nothing to report. */
    NONE,

    /** Coverage is below {@code coverageWarn}: the fund cannot meet a full cap next period. */
    WARN,

    /**
     * Coverage is below {@code coverageGate}. Next period's capacity is limited to the fundable
     * amount and the gate goes to the board for review.
     */
    GATED_NEXT
}
