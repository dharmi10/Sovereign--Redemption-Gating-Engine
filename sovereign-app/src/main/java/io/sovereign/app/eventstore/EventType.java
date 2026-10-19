package io.sovereign.app.eventstore;

/**
 * Every event Sovereign appends. The names match the §6 state tables exactly, so a row in the
 * event store, a line in a log and a cell in the PRD all read the same.
 */
public enum EventType {

    // Policy and fund setup
    PolicyPublished,
    FundRegistered,

    // Dealing period
    PeriodOpened,
    PeriodCutOff,
    NavStruck,
    PeriodAllocated,
    FundingStarted,
    PeriodFunded,
    PeriodClosed,

    // Redemption requests
    RedemptionRequested,
    RequestAccepted,
    RequestRejected,
    AllocationComputed,

    // Subscriptions
    SubscriptionRequested,
    SubscriptionAccepted,
    SubscriptionCashReceived,
    SubscriptionUnitsIssued,
    SubscriptionCancelled,

    // Funding trades
    FundingTradeProposed,
    FundingTradeExecuted,
    FundingTradeSettled,
    FundingTradeFailed,

    // Payments
    PaymentInstructed,
    PaymentSettled,
    PaymentFailed,
    PaymentHeld,

    // Reconciliation
    ReconciliationRun,
    BreakRaised,
    BreakCleared,

    // Register
    UnitsCancelled,
    UnitsIssued,
    CompulsoryRedemptionFlagged,
    RemainderCarriedForward
}
