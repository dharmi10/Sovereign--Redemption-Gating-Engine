package io.sovereign.domain.state;

import io.sovereign.domain.period.PeriodState;

/**
 * The dealing period state machine of §6, and the rule that makes {@code run} resumable: each
 * state names exactly one next step, so {@code run} reads the current state and continues from
 * there rather than tracking progress in memory.
 */
public final class PeriodTransitions {

    /** The events that move a dealing period. */
    public enum Event {
        PeriodOpened,
        PeriodCutOff,
        NavStruck,
        PeriodAllocated,
        FundingStarted,
        FundingComplete,
        PeriodClosed
    }

    private PeriodTransitions() {
    }

    public static PeriodState apply(PeriodState from, Event event) {
        return switch (from) {
            case OPEN -> switch (event) {
                case PeriodCutOff -> PeriodState.CUT_OFF;
                case PeriodOpened -> PeriodState.OPEN;
                default -> throw new IllegalTransitionException(from, event);
            };
            case CUT_OFF -> switch (event) {
                case NavStruck -> PeriodState.PRICED;
                case PeriodCutOff -> PeriodState.CUT_OFF;
                default -> throw new IllegalTransitionException(from, event);
            };
            case PRICED -> switch (event) {
                case PeriodAllocated -> PeriodState.ALLOCATED;
                // A corrected NAV is accepted while the period is still only priced.
                case NavStruck -> PeriodState.PRICED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case ALLOCATED -> switch (event) {
                case FundingStarted -> PeriodState.FUNDING;
                case PeriodAllocated -> PeriodState.ALLOCATED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case FUNDING -> switch (event) {
                // Only once every funding trade has settled.
                case FundingComplete -> PeriodState.SETTLING;
                case FundingStarted -> PeriodState.FUNDING;
                default -> throw new IllegalTransitionException(from, event);
            };
            case SETTLING -> switch (event) {
                // Blocked unless every reconciliation check passed.
                case PeriodClosed -> PeriodState.CLOSED;
                case FundingComplete -> PeriodState.SETTLING;
                default -> throw new IllegalTransitionException(from, event);
            };
            case CLOSED -> switch (event) {
                case PeriodClosed -> PeriodState.CLOSED;
                default -> throw new IllegalTransitionException(from, event);
            };
        };
    }

    /**
     * Whether a corrected NAV may still be accepted. §5 step 3: before allocation yes, after
     * allocation the answer is {@code NAV_LOCKED} (T06).
     */
    public static boolean navIsLocked(PeriodState state) {
        return state.isAtLeast(PeriodState.ALLOCATED);
    }
}
