package io.sovereign.domain.state;

/**
 * The funding trade state machine of §6. A failed trade is re-attempted under the same trade id,
 * so a retry cannot double the sale.
 */
public final class TradeTransitions {

    /** The events that move a funding trade. */
    public enum Event {
        FundingTradeProposed,
        FundingTradeExecuted,
        FundingTradeSettled,
        FundingTradeFailed
    }

    private TradeTransitions() {
    }

    public static TradeState apply(TradeState from, Event event) {
        return switch (from) {
            case PROPOSED -> switch (event) {
                case FundingTradeExecuted -> TradeState.EXECUTED;
                case FundingTradeFailed -> TradeState.FAILED;
                case FundingTradeProposed -> TradeState.PROPOSED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case EXECUTED -> switch (event) {
                case FundingTradeSettled -> TradeState.SETTLED;
                case FundingTradeFailed -> TradeState.FAILED;
                case FundingTradeExecuted -> TradeState.EXECUTED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case FAILED -> switch (event) {
                // Re-attempted with the same trade id, so the sale is proposed again, not doubled.
                case FundingTradeProposed -> TradeState.PROPOSED;
                case FundingTradeExecuted -> TradeState.EXECUTED;
                case FundingTradeFailed -> TradeState.FAILED;
                default -> throw new IllegalTransitionException(from, event);
            };
            case SETTLED -> switch (event) {
                case FundingTradeSettled -> TradeState.SETTLED;
                default -> throw new IllegalTransitionException(from, event);
            };
        };
    }
}
