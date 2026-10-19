package io.sovereign.domain.state;

/**
 * The subscription state machine of §6.
 */
public final class SubscriptionTransitions {

    /** The events that move a subscription. */
    public enum Event {
        SubscriptionRequested,
        SubscriptionAccepted,
        SubscriptionCashReceived,
        SubscriptionUnitsIssued,
        SubscriptionCancelled
    }

    private SubscriptionTransitions() {
    }

    public static SubscriptionState apply(SubscriptionState from, Event event) {
        return switch (from) {
            case REQUESTED -> switch (event) {
                case SubscriptionAccepted -> SubscriptionState.ACCEPTED;
                case SubscriptionCancelled -> SubscriptionState.CANCELLED;
                case SubscriptionRequested -> SubscriptionState.REQUESTED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case ACCEPTED -> switch (event) {
                case SubscriptionCashReceived -> SubscriptionState.CASH_RECEIVED;
                // Cash that never arrived by the dealing date cancels the subscription.
                case SubscriptionCancelled -> SubscriptionState.CANCELLED;
                case SubscriptionAccepted -> SubscriptionState.ACCEPTED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case CASH_RECEIVED -> switch (event) {
                case SubscriptionUnitsIssued -> SubscriptionState.UNITS_ISSUED;
                case SubscriptionCashReceived -> SubscriptionState.CASH_RECEIVED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case UNITS_ISSUED -> switch (event) {
                case SubscriptionUnitsIssued -> SubscriptionState.UNITS_ISSUED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case CANCELLED -> switch (event) {
                case SubscriptionCancelled -> SubscriptionState.CANCELLED;
                default -> throw new IllegalTransitionException(from, event);
            };
        };
    }
}
