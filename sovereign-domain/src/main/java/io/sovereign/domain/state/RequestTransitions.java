package io.sovereign.domain.state;

import io.sovereign.domain.request.RequestStatus;

/**
 * The redemption request state machine of §6, as a total function over (state, event).
 *
 * <p>The outer {@code switch} is exhaustive over {@link RequestStatus}, so adding a state to the
 * enum breaks compilation here until the new state's transitions are stated. That is the point of
 * modelling it this way rather than with a table of strings.
 *
 * <p>Two rules in here carry the weight of the whole no-double-payment claim:
 * {@code SETTLED} accepts nothing, and a duplicate {@code PaymentSettled} on an already-settled
 * request is reported as idempotent rather than as an error, so a rail that confirms twice is
 * harmless (T16).
 */
public final class RequestTransitions {

    private RequestTransitions() {
    }

    /** The outcome of offering an event to a request. */
    public sealed interface Outcome {

        /** The event moves the request to a new state. */
        record Moved(RequestStatus to) implements Outcome {
        }

        /**
         * The request is already in the state this event would produce. The event is dropped and
         * logged; no second event is appended.
         */
        record AlreadyApplied(RequestStatus state) implements Outcome {
        }
    }

    /**
     * @throws IllegalTransitionException when the event is neither a legal transition nor a
     *                                    duplicate of one already applied
     */
    public static Outcome apply(RequestStatus from, RequestEventType event) {
        return switch (from) {
            case REQUESTED -> switch (event) {
                case RequestAccepted -> moved(RequestStatus.ACCEPTED);
                case RequestRejected -> moved(RequestStatus.REJECTED);
                case RedemptionRequested -> already(RequestStatus.REQUESTED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case ACCEPTED -> switch (event) {
                // A non-zero allocation cancels units on the register and makes the investor a
                // creditor for the payout; a zero allocation ends the request without payment.
                case AllocationComputed -> moved(RequestStatus.ALLOCATED);
                case AllocationComputedZero -> moved(RequestStatus.UNFILLED);
                case RequestAccepted -> already(RequestStatus.ACCEPTED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case ALLOCATED -> switch (event) {
                // Only once every funding trade of the period has settled.
                case PeriodFunded -> moved(RequestStatus.FUNDED);
                case AllocationComputed -> already(RequestStatus.ALLOCATED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case FUNDED -> switch (event) {
                case PaymentInstructed -> moved(RequestStatus.PAYMENT_INSTRUCTED);
                case PeriodFunded -> already(RequestStatus.FUNDED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case PAYMENT_INSTRUCTED -> switch (event) {
                case PaymentSettled -> moved(RequestStatus.SETTLED);
                case PaymentFailed -> moved(RequestStatus.FAILED);
                // Re-instructing with the same deterministic id after a crash is a no-op.
                case PaymentInstructed -> already(RequestStatus.PAYMENT_INSTRUCTED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case FAILED -> switch (event) {
                // A retry reuses the same instruction id and increments the retry count.
                case PaymentInstructed -> moved(RequestStatus.PAYMENT_INSTRUCTED);
                case PaymentHeld -> moved(RequestStatus.HELD);
                case PaymentFailed -> already(RequestStatus.FAILED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case HELD -> switch (event) {
                // A held payment needs manual resolution, which re-instructs it.
                case PaymentInstructed -> moved(RequestStatus.PAYMENT_INSTRUCTED);
                case PaymentHeld -> already(RequestStatus.HELD);
                default -> throw new IllegalTransitionException(from, event);
            };

            // SETTLED is terminal. No code path transitions out of it, and a second settlement
            // callback for the same instruction is ignored and logged.
            case SETTLED -> switch (event) {
                case PaymentSettled -> already(RequestStatus.SETTLED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case REJECTED -> switch (event) {
                case RequestRejected -> already(RequestStatus.REJECTED);
                default -> throw new IllegalTransitionException(from, event);
            };

            case UNFILLED -> switch (event) {
                case AllocationComputedZero -> already(RequestStatus.UNFILLED);
                default -> throw new IllegalTransitionException(from, event);
            };
        };
    }

    /** Whether the event would be accepted at all, without applying it. */
    public static boolean isLegal(RequestStatus from, RequestEventType event) {
        try {
            apply(from, event);
            return true;
        } catch (IllegalTransitionException e) {
            return false;
        }
    }

    private static Outcome moved(RequestStatus to) {
        return new Outcome.Moved(to);
    }

    private static Outcome already(RequestStatus state) {
        return new Outcome.AlreadyApplied(state);
    }
}
