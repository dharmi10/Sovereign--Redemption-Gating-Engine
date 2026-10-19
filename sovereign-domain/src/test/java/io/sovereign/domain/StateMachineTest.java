package io.sovereign.domain;

import io.sovereign.domain.period.BusinessDays;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.state.IllegalTransitionException;
import io.sovereign.domain.state.PeriodTransitions;
import io.sovereign.domain.state.RequestEventType;
import io.sovereign.domain.state.RequestTransitions;
import io.sovereign.domain.state.SubscriptionState;
import io.sovereign.domain.state.SubscriptionTransitions;
import io.sovereign.domain.state.TradeState;
import io.sovereign.domain.state.TradeTransitions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The four state machines of §6, and the business-day arithmetic settlement dates depend on.
 *
 * <p>The transitions are exhaustive switches, so the compiler already rejects an unhandled state.
 * What these tests add is the other half: that a legal state refuses an illegal event, and that a
 * duplicate of an event already applied is reported as such rather than throwing — which is what
 * makes the system tolerant of a payment rail that confirms twice.
 */
@DisplayName("state machines")
class StateMachineTest {

    @Nested
    @DisplayName("redemption request")
    class RequestMachine {

        @Test
        @DisplayName("the happy path: requested to settled")
        void happyPath() {
            assertThat(moved(RequestStatus.REQUESTED, RequestEventType.RequestAccepted))
                    .isEqualTo(RequestStatus.ACCEPTED);
            assertThat(moved(RequestStatus.ACCEPTED, RequestEventType.AllocationComputed))
                    .isEqualTo(RequestStatus.ALLOCATED);
            assertThat(moved(RequestStatus.ALLOCATED, RequestEventType.PeriodFunded))
                    .isEqualTo(RequestStatus.FUNDED);
            assertThat(moved(RequestStatus.FUNDED, RequestEventType.PaymentInstructed))
                    .isEqualTo(RequestStatus.PAYMENT_INSTRUCTED);
            assertThat(moved(RequestStatus.PAYMENT_INSTRUCTED, RequestEventType.PaymentSettled))
                    .isEqualTo(RequestStatus.SETTLED);
        }

        @Test
        @DisplayName("a rejected request and a zero allocation are both terminal")
        void terminalPaths() {
            assertThat(moved(RequestStatus.REQUESTED, RequestEventType.RequestRejected))
                    .isEqualTo(RequestStatus.REJECTED);
            assertThat(moved(RequestStatus.ACCEPTED, RequestEventType.AllocationComputedZero))
                    .isEqualTo(RequestStatus.UNFILLED);
            assertThat(RequestStatus.REJECTED.isTerminal()).isTrue();
            assertThat(RequestStatus.UNFILLED.isTerminal()).isTrue();
            assertThat(RequestStatus.SETTLED.isTerminal()).isTrue();
            assertThat(RequestStatus.FAILED.isTerminal()).isFalse();
        }

        @Test
        @DisplayName("a failure can be retried under the same instruction, or held")
        void failureAndRetry() {
            assertThat(moved(RequestStatus.PAYMENT_INSTRUCTED, RequestEventType.PaymentFailed))
                    .isEqualTo(RequestStatus.FAILED);
            assertThat(moved(RequestStatus.FAILED, RequestEventType.PaymentInstructed))
                    .isEqualTo(RequestStatus.PAYMENT_INSTRUCTED);
            assertThat(moved(RequestStatus.FAILED, RequestEventType.PaymentHeld))
                    .isEqualTo(RequestStatus.HELD);
            assertThat(moved(RequestStatus.HELD, RequestEventType.PaymentInstructed))
                    .isEqualTo(RequestStatus.PAYMENT_INSTRUCTED);
        }

        @Test
        @DisplayName("SETTLED accepts nothing, and a duplicate settlement is reported as applied already")
        void settledIsTerminal() {
            RequestTransitions.Outcome duplicate =
                    RequestTransitions.apply(RequestStatus.SETTLED, RequestEventType.PaymentSettled);

            assertThat(duplicate)
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class)
                    .extracting(outcome -> ((RequestTransitions.Outcome.AlreadyApplied) outcome).state())
                    .isEqualTo(RequestStatus.SETTLED);

            // Everything else is refused outright. This is the guarantee that nothing can move a
            // payment out of SETTLED, however confused an upstream system becomes.
            assertThatThrownBy(() ->
                    RequestTransitions.apply(RequestStatus.SETTLED, RequestEventType.PaymentFailed))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThatThrownBy(() ->
                    RequestTransitions.apply(RequestStatus.SETTLED, RequestEventType.PaymentInstructed))
                    .isInstanceOf(IllegalTransitionException.class);
        }

        @Test
        @DisplayName("re-delivering an event already applied is idempotent in every state")
        void idempotentRedelivery() {
            assertThat(RequestTransitions.apply(RequestStatus.REQUESTED, RequestEventType.RedemptionRequested))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.ACCEPTED, RequestEventType.RequestAccepted))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.ALLOCATED, RequestEventType.AllocationComputed))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.FUNDED, RequestEventType.PeriodFunded))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(
                    RequestStatus.PAYMENT_INSTRUCTED, RequestEventType.PaymentInstructed))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.FAILED, RequestEventType.PaymentFailed))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.HELD, RequestEventType.PaymentHeld))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(RequestStatus.REJECTED, RequestEventType.RequestRejected))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
            assertThat(RequestTransitions.apply(
                    RequestStatus.UNFILLED, RequestEventType.AllocationComputedZero))
                    .isInstanceOf(RequestTransitions.Outcome.AlreadyApplied.class);
        }

        @Test
        @DisplayName("a request cannot skip allocation on its way to payment")
        void noShortcuts() {
            assertThatThrownBy(() ->
                    RequestTransitions.apply(RequestStatus.REQUESTED, RequestEventType.PaymentSettled))
                    .isInstanceOf(IllegalTransitionException.class)
                    .hasMessageContaining("cannot apply");
            assertThatThrownBy(() ->
                    RequestTransitions.apply(RequestStatus.ACCEPTED, RequestEventType.PaymentInstructed))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThatThrownBy(() ->
                    RequestTransitions.apply(RequestStatus.ALLOCATED, RequestEventType.PaymentSettled))
                    .isInstanceOf(IllegalTransitionException.class);
        }

        @Test
        @DisplayName("isLegal answers without applying, and the exception carries both sides")
        void isLegalAndExceptionDetail() {
            assertThat(RequestTransitions.isLegal(RequestStatus.FUNDED, RequestEventType.PaymentInstructed))
                    .isTrue();
            assertThat(RequestTransitions.isLegal(RequestStatus.REQUESTED, RequestEventType.PaymentSettled))
                    .isFalse();

            IllegalTransitionException thrown = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalTransitionException.class,
                    () -> RequestTransitions.apply(RequestStatus.REQUESTED, RequestEventType.PaymentSettled));
            assertThat(thrown.from()).isEqualTo(RequestStatus.REQUESTED);
            assertThat(thrown.event()).isEqualTo(RequestEventType.PaymentSettled);
        }

        private RequestStatus moved(RequestStatus from, RequestEventType event) {
            RequestTransitions.Outcome outcome = RequestTransitions.apply(from, event);
            assertThat(outcome).isInstanceOf(RequestTransitions.Outcome.Moved.class);
            return ((RequestTransitions.Outcome.Moved) outcome).to();
        }
    }

    @Nested
    @DisplayName("funding trade")
    class TradeMachine {

        @Test
        @DisplayName("proposed to executed to settled")
        void happyPath() {
            assertThat(TradeTransitions.apply(TradeState.PROPOSED, TradeTransitions.Event.FundingTradeExecuted))
                    .isEqualTo(TradeState.EXECUTED);
            assertThat(TradeTransitions.apply(TradeState.EXECUTED, TradeTransitions.Event.FundingTradeSettled))
                    .isEqualTo(TradeState.SETTLED);
            assertThat(TradeState.SETTLED.isSettled()).isTrue();
            assertThat(TradeState.EXECUTED.isSettled()).isFalse();
        }

        @Test
        @DisplayName("a failed trade is re-proposed under the same id rather than doubled")
        void failureAndRetry() {
            assertThat(TradeTransitions.apply(TradeState.PROPOSED, TradeTransitions.Event.FundingTradeFailed))
                    .isEqualTo(TradeState.FAILED);
            assertThat(TradeTransitions.apply(TradeState.FAILED, TradeTransitions.Event.FundingTradeProposed))
                    .isEqualTo(TradeState.PROPOSED);
            assertThat(TradeTransitions.apply(TradeState.FAILED, TradeTransitions.Event.FundingTradeExecuted))
                    .isEqualTo(TradeState.EXECUTED);
            assertThat(TradeTransitions.apply(TradeState.EXECUTED, TradeTransitions.Event.FundingTradeFailed))
                    .isEqualTo(TradeState.FAILED);
        }

        @Test
        @DisplayName("a settled trade cannot be unsettled, and re-delivery is idempotent")
        void settledIsTerminal() {
            assertThat(TradeTransitions.apply(TradeState.SETTLED, TradeTransitions.Event.FundingTradeSettled))
                    .isEqualTo(TradeState.SETTLED);
            assertThatThrownBy(() -> TradeTransitions.apply(
                    TradeState.SETTLED, TradeTransitions.Event.FundingTradeFailed))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThat(TradeTransitions.apply(TradeState.PROPOSED, TradeTransitions.Event.FundingTradeProposed))
                    .isEqualTo(TradeState.PROPOSED);
            assertThatThrownBy(() -> TradeTransitions.apply(
                    TradeState.PROPOSED, TradeTransitions.Event.FundingTradeSettled))
                    .as("a trade cannot settle without being executed")
                    .isInstanceOf(IllegalTransitionException.class);
        }
    }

    @Nested
    @DisplayName("subscription")
    class SubscriptionMachine {

        @Test
        @DisplayName("requested to units issued")
        void happyPath() {
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.REQUESTED, SubscriptionTransitions.Event.SubscriptionAccepted))
                    .isEqualTo(SubscriptionState.ACCEPTED);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.ACCEPTED, SubscriptionTransitions.Event.SubscriptionCashReceived))
                    .isEqualTo(SubscriptionState.CASH_RECEIVED);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.CASH_RECEIVED, SubscriptionTransitions.Event.SubscriptionUnitsIssued))
                    .isEqualTo(SubscriptionState.UNITS_ISSUED);
            assertThat(SubscriptionState.UNITS_ISSUED.isTerminal()).isTrue();
        }

        @Test
        @DisplayName("cash that never arrives cancels the subscription rather than issuing units")
        void cancellation() {
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.ACCEPTED, SubscriptionTransitions.Event.SubscriptionCancelled))
                    .isEqualTo(SubscriptionState.CANCELLED);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.REQUESTED, SubscriptionTransitions.Event.SubscriptionCancelled))
                    .isEqualTo(SubscriptionState.CANCELLED);
            assertThat(SubscriptionState.CANCELLED.isTerminal()).isTrue();

            assertThatThrownBy(() -> SubscriptionTransitions.apply(
                    SubscriptionState.CASH_RECEIVED, SubscriptionTransitions.Event.SubscriptionCancelled))
                    .as("cash already received cannot be un-received")
                    .isInstanceOf(IllegalTransitionException.class);
        }

        @Test
        @DisplayName("units cannot be issued before the cash arrives")
        void noIssuanceWithoutCash() {
            assertThatThrownBy(() -> SubscriptionTransitions.apply(
                    SubscriptionState.ACCEPTED, SubscriptionTransitions.Event.SubscriptionUnitsIssued))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.UNITS_ISSUED, SubscriptionTransitions.Event.SubscriptionUnitsIssued))
                    .isEqualTo(SubscriptionState.UNITS_ISSUED);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.CANCELLED, SubscriptionTransitions.Event.SubscriptionCancelled))
                    .isEqualTo(SubscriptionState.CANCELLED);
            assertThat(SubscriptionTransitions.apply(
                    SubscriptionState.REQUESTED, SubscriptionTransitions.Event.SubscriptionRequested))
                    .isEqualTo(SubscriptionState.REQUESTED);
        }
    }

    @Nested
    @DisplayName("dealing period")
    class PeriodMachine {

        @Test
        @DisplayName("open to closed, one step at a time")
        void happyPath() {
            assertThat(PeriodTransitions.apply(PeriodState.OPEN, PeriodTransitions.Event.PeriodCutOff))
                    .isEqualTo(PeriodState.CUT_OFF);
            assertThat(PeriodTransitions.apply(PeriodState.CUT_OFF, PeriodTransitions.Event.NavStruck))
                    .isEqualTo(PeriodState.PRICED);
            assertThat(PeriodTransitions.apply(PeriodState.PRICED, PeriodTransitions.Event.PeriodAllocated))
                    .isEqualTo(PeriodState.ALLOCATED);
            assertThat(PeriodTransitions.apply(PeriodState.ALLOCATED, PeriodTransitions.Event.FundingStarted))
                    .isEqualTo(PeriodState.FUNDING);
            assertThat(PeriodTransitions.apply(PeriodState.FUNDING, PeriodTransitions.Event.FundingComplete))
                    .isEqualTo(PeriodState.SETTLING);
            assertThat(PeriodTransitions.apply(PeriodState.SETTLING, PeriodTransitions.Event.PeriodClosed))
                    .isEqualTo(PeriodState.CLOSED);
        }

        @Test
        @DisplayName("a corrected NAV is accepted while priced, and locked once allocated")
        void navLocking() {
            assertThat(PeriodTransitions.apply(PeriodState.PRICED, PeriodTransitions.Event.NavStruck))
                    .isEqualTo(PeriodState.PRICED);

            assertThat(PeriodTransitions.navIsLocked(PeriodState.OPEN)).isFalse();
            assertThat(PeriodTransitions.navIsLocked(PeriodState.CUT_OFF)).isFalse();
            assertThat(PeriodTransitions.navIsLocked(PeriodState.PRICED)).isFalse();
            assertThat(PeriodTransitions.navIsLocked(PeriodState.ALLOCATED)).isTrue();
            assertThat(PeriodTransitions.navIsLocked(PeriodState.FUNDING)).isTrue();
            assertThat(PeriodTransitions.navIsLocked(PeriodState.CLOSED)).isTrue();
        }

        @Test
        @DisplayName("a period cannot skip steps, and a closed period cannot reopen")
        void noShortcuts() {
            assertThatThrownBy(() ->
                    PeriodTransitions.apply(PeriodState.OPEN, PeriodTransitions.Event.PeriodClosed))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThatThrownBy(() ->
                    PeriodTransitions.apply(PeriodState.CUT_OFF, PeriodTransitions.Event.PeriodAllocated))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThatThrownBy(() ->
                    PeriodTransitions.apply(PeriodState.CLOSED, PeriodTransitions.Event.PeriodOpened))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThat(PeriodTransitions.apply(PeriodState.CLOSED, PeriodTransitions.Event.PeriodClosed))
                    .isEqualTo(PeriodState.CLOSED);
        }

        @Test
        @DisplayName("re-delivery of the event that produced a state is idempotent")
        void idempotentRedelivery() {
            assertThat(PeriodTransitions.apply(PeriodState.OPEN, PeriodTransitions.Event.PeriodOpened))
                    .isEqualTo(PeriodState.OPEN);
            assertThat(PeriodTransitions.apply(PeriodState.CUT_OFF, PeriodTransitions.Event.PeriodCutOff))
                    .isEqualTo(PeriodState.CUT_OFF);
            assertThat(PeriodTransitions.apply(PeriodState.ALLOCATED, PeriodTransitions.Event.PeriodAllocated))
                    .isEqualTo(PeriodState.ALLOCATED);
            assertThat(PeriodTransitions.apply(PeriodState.FUNDING, PeriodTransitions.Event.FundingStarted))
                    .isEqualTo(PeriodState.FUNDING);
            assertThat(PeriodTransitions.apply(PeriodState.SETTLING, PeriodTransitions.Event.FundingComplete))
                    .isEqualTo(PeriodState.SETTLING);
        }

        @ParameterizedTest
        @EnumSource(PeriodState.class)
        @DisplayName("the ordering helpers agree with the declaration order")
        void ordering(PeriodState state) {
            assertThat(state.isAtLeast(PeriodState.OPEN)).isTrue();
            assertThat(state.isBefore(PeriodState.OPEN)).isFalse();
            assertThat(state.isAtLeast(state)).isTrue();
            assertThat(state.isBefore(state)).isFalse();
            if (state != PeriodState.CLOSED) {
                assertThat(state.isBefore(PeriodState.CLOSED)).isTrue();
                assertThat(state.next().isAtLeast(state)).isTrue();
            } else {
                assertThat(state.next()).isEqualTo(PeriodState.CLOSED);
            }
        }
    }

    @Nested
    @DisplayName("business days")
    class BusinessDayArithmetic {

        @Test
        @DisplayName("weekends are not business days")
        void weekends() {
            assertThat(BusinessDays.isBusinessDay(LocalDate.of(2027, 1, 8))).isTrue();   // Friday
            assertThat(BusinessDays.isBusinessDay(LocalDate.of(2027, 1, 9))).isFalse();  // Saturday
            assertThat(BusinessDays.isBusinessDay(LocalDate.of(2027, 1, 10))).isFalse(); // Sunday
            assertThat(BusinessDays.isBusinessDay(LocalDate.of(2027, 1, 11))).isTrue();  // Monday
        }

        @Test
        @DisplayName("three business days from a Thursday lands on the following Tuesday")
        void addsAcrossAWeekend() {
            LocalDate thursday = LocalDate.of(2027, 1, 7);
            assertThat(BusinessDays.add(thursday, 3)).isEqualTo(LocalDate.of(2027, 1, 12));
            assertThat(BusinessDays.add(thursday, 1)).isEqualTo(LocalDate.of(2027, 1, 8));
            assertThat(BusinessDays.add(thursday, 2)).isEqualTo(LocalDate.of(2027, 1, 11));
        }

        @Test
        @DisplayName("adding zero days to a weekend rolls forward to the next business day")
        void zeroDaysFromAWeekend() {
            LocalDate saturday = LocalDate.of(2027, 1, 9);
            assertThat(BusinessDays.add(saturday, 0)).isEqualTo(LocalDate.of(2027, 1, 11));
            LocalDate monday = LocalDate.of(2027, 1, 11);
            assertThat(BusinessDays.add(monday, 0))
                    .as("a business day with no delay is itself")
                    .isEqualTo(monday);
        }

        @Test
        @DisplayName("settlement cannot run backwards")
        void negativeIsRejected() {
            assertThatThrownBy(() -> BusinessDays.add(LocalDate.of(2027, 1, 7), -1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("cannot run backwards");
        }

        @Test
        @DisplayName("the gap between two dates counts only business days, and is signed")
        void between() {
            LocalDate thursday = LocalDate.of(2027, 1, 7);
            LocalDate tuesday = LocalDate.of(2027, 1, 12);

            assertThat(BusinessDays.between(thursday, tuesday)).isEqualTo(3);
            assertThat(BusinessDays.between(tuesday, thursday)).isEqualTo(-3);
            assertThat(BusinessDays.between(thursday, thursday)).isZero();
        }
    }
}
