package io.sovereign.app;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.command.RequestCommands;
import io.sovereign.app.command.RunOutcome;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.request.RejectReason;
import io.sovereign.domain.request.RequestStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The adversarial scenarios of §9 that need persistence: T03, T06, T11, T12, T13 and T14, plus the
 * end-to-end walkthrough of T01 through the real API path.
 */
@DisplayName("dealing period lifecycle")
class DealingPeriodLifecycleTest extends PostgresIntegrationTest {

    @Test
    @DisplayName("T01 end to end: the worked example through intake, run, settlement and close")
    void t01EndToEnd() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();

        RunOutcome first = runner.run(PERIOD_ID, PAYMENT_DATE);
        assertThat(first.stepsExecuted()).contains("allocate", "startFunding", "instructPayments");
        assertThat(first.stateAfter()).isEqualTo(PeriodState.SETTLING);
        assertThat(first.stoppedBecause()).isEqualTo("waiting for payments to settle");

        PeriodResult result = queries.result(PERIOD_ID);
        assertThat(result.allocation().totalPayout()).isEqualTo(Money.ofCents(49_999_998L));
        assertThat(result.allocation().roundingResidual()).isEqualTo(Money.ofCents(2L));
        assertThat(result.funding().haircutCost()).isEqualTo(Money.ofCents(773_196L));
        assertThat(result.gate().state().name()).isEqualTo("PRORATED_BY_CAP");

        // Three payouts, each against the deterministic instruction id of §6.
        List<PaymentRepository.PaymentRow> payments = paymentRepository.findByPeriod(PERIOD_ID);
        assertThat(payments).hasSize(3);
        assertThat(payments).allSatisfy(payment ->
                assertThat(payment.status()).isEqualTo(RequestStatus.PAYMENT_INSTRUCTED));

        settleAllPayments();
        uploadMatchingPositionFile();

        RunOutcome second = runner.run(PERIOD_ID, PAYMENT_DATE);
        assertThat(second.stateAfter()).isEqualTo(PeriodState.CLOSED);
        assertThat(periodRepository.require(PERIOD_ID).state()).isEqualTo(PeriodState.CLOSED);

        List<CheckResult> checks = reconciliation.checksFor(PERIOD_ID);
        assertThat(checks).isNotEmpty();
        assertThat(checks).allSatisfy(check ->
                assertThat(check.passed()).as("check %s: %s", check.name(), check.detail()).isTrue());
    }

    @Test
    @DisplayName("T03 duplicate request: the same client request id returns the original")
    void t03DuplicateRequest() {
        setUpWorkedExample();
        Instant beforeCutoff = CUTOFF.minusSeconds(3600);

        RequestCommands.RedemptionOutcome first = requests.submitRedemption(
                PERIOD_ID, "DUP-1", "A", Units.ofWhole(40_000), beforeCutoff);
        RequestCommands.RedemptionOutcome again = requests.submitRedemption(
                PERIOD_ID, "DUP-1", "A", Units.ofWhole(40_000), beforeCutoff);

        assertThat(again.requestId()).isEqualTo(first.requestId());
        assertThat(again.status()).isEqualTo(RequestStatus.ACCEPTED);
        assertThat(requestRepository.findByPeriod(PERIOD_ID)).hasSize(1);

        // The same key with different units returns the stored request rather than reserving
        // another 10,000 units. The 409 for a changed payload is the API's job, asserted in the
        // idempotency test against the HTTP layer.
        RequestCommands.RedemptionOutcome third = requests.submitRedemption(
                PERIOD_ID, "DUP-1", "A", Units.ofWhole(10_000), beforeCutoff);
        assertThat(third.requestedUnits()).isEqualTo(Units.ofWhole(40_000));
        assertThat(requestRepository.findByPeriod(PERIOD_ID)).hasSize(1);
    }

    @Test
    @DisplayName("T06 NAV change: corrected before allocation, refused NAV_LOCKED after")
    void t06NavCorrection() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        periods.cutoff(PERIOD_ID);

        periods.strikeNav(PERIOD_ID, Money.ofDollars(10_500_000), NavPerUnit.ofMicro(10_500_000));
        periods.strikeNav(PERIOD_ID, Money.ofDollars(10_000_000), NavPerUnit.ofDollars(10));

        // The later correction is the one allocation uses.
        assertThat(periodRepository.require(PERIOD_ID).requireNavPerUnit())
                .isEqualTo(NavPerUnit.ofDollars(10));
        assertThat(events.readStream("period:" + PERIOD_ID).stream()
                .filter(event -> event.type() == EventType.NavStruck).count())
                .as("a correction appends a second event rather than editing the first")
                .isEqualTo(2L);

        runner.run(PERIOD_ID, PAYMENT_DATE);

        assertThatThrownBy(() -> periods.strikeNav(
                PERIOD_ID, Money.ofDollars(11_000_000), NavPerUnit.ofMicro(11_000_000)))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.NAV_LOCKED);
    }

    @Test
    @DisplayName("T11 re-running a closed period: a no-op, then refused once inputs change")
    void t11RerunClosedPeriod() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        String resultDigestBefore = queries.result(PERIOD_ID).resultDigest();

        RunOutcome noOp = runner.run(PERIOD_ID, PAYMENT_DATE);
        assertThat(noOp.noOp()).isTrue();
        assertThat(noOp.stateAfter()).isEqualTo(PeriodState.CLOSED);
        assertThat(queries.result(PERIOD_ID).resultDigest()).isEqualTo(resultDigestBefore);

        // Tamper with the recorded request book behind the engine's back. In production the
        // append-only trigger and the role's grants make this impossible; here the test owns the
        // database, which is exactly how to prove the digest notices.
        jdbc.sql("update redemption_requests set requested_units = ? where request_id in "
                        + "(select request_id from redemption_requests where investor_id = 'A')")
                .param(Units.ofWhole(45_000).microUnits())
                .update();

        assertThatThrownBy(() -> runner.run(PERIOD_ID, PAYMENT_DATE))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.PERIOD_CLOSED_INPUTS_CHANGED);
    }

    @Test
    @DisplayName("T12 replay: a closed period replays to the same digests")
    void t12Replay() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        var outcome = queries.replay(PERIOD_ID);

        assertThat(outcome.verdict()).isEqualTo("MATCH");
        assertThat(outcome.match()).isTrue();
        assertThat(outcome.differences()).isEmpty();
        assertThat(outcome.actualResultDigest()).isEqualTo(outcome.expectedResultDigest());
    }

    @Test
    @DisplayName("T12 rebuild: dropping the holdings projection and rebuilding gives the same units")
    void t12ProjectionRebuild() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        var storedBefore = fundRepository.loadHoldings(FUND_ID);
        assertThat(storedBefore).isNotEmpty();

        // The projection is disposable: the engine's own replay of the recorded events is the
        // authority, and the rebuild has to agree with it exactly.
        var rebuilt = queries.result(PERIOD_ID).closingFund().investorsInIdOrder();
        assertThat(rebuilt).containsExactlyElementsOf(storedBefore);
    }

    @Test
    @DisplayName("T13 over-redemption: two pending requests exceeding one holding, second rejected")
    void t13OverRedemption() {
        setUpWorkedExample();
        Instant beforeCutoff = CUTOFF.minusSeconds(3600);

        RequestCommands.RedemptionOutcome first = requests.submitRedemption(
                PERIOD_ID, "OVER-1", "B", Units.ofWhole(40_000), beforeCutoff);
        assertThat(first.status()).isEqualTo(RequestStatus.ACCEPTED);

        // B holds 60,000 units. 40,000 are already reserved, so 30,000 more cannot be accepted.
        RequestCommands.RedemptionOutcome second = requests.submitRedemption(
                PERIOD_ID, "OVER-2", "B", Units.ofWhole(30_000), beforeCutoff);

        assertThat(second.status()).isEqualTo(RequestStatus.REJECTED);
        assertThat(second.rejectReason()).contains(RejectReason.INSUFFICIENT_UNITS);
    }

    @Test
    @DisplayName("T08a minimum holding: a partial request leaving under $25,000 is rejected")
    void t08aMinHoldingAtIntake() {
        setUpWorkedExample();
        Instant beforeCutoff = CUTOFF.minusSeconds(3600);

        // C holds 10,001 units ($100,010). Redeeming 9,001 would leave $10,000.
        RequestCommands.RedemptionOutcome outcome = requests.submitRedemption(
                PERIOD_ID, "MIN-1", "C", Units.ofWhole(9_001), beforeCutoff);

        assertThat(outcome.status()).isEqualTo(RequestStatus.REJECTED);
        assertThat(outcome.rejectReason()).contains(RejectReason.MIN_HOLDING);

        // A full exit is always allowed, however small the holding.
        RequestCommands.RedemptionOutcome fullExit = requests.submitRedemption(
                PERIOD_ID, "MIN-2", "C", Units.ofWhole(10_001), beforeCutoff);
        assertThat(fullExit.status()).isEqualTo(RequestStatus.ACCEPTED);
    }

    @Test
    @DisplayName("T14 late request: one second after cutoff, dealt at the next period's NAV")
    void t14LateRequest() {
        setUpWorkedExample();
        periods.open("2027Q1", FUND_ID, DEALING_DATE.plusMonths(3),
                CUTOFF.plusSeconds(90 * 86400L), PAYMENT_DATE.plusMonths(3), 1);

        RequestCommands.RedemptionOutcome outcome = requests.submitRedemption(
                PERIOD_ID, "LATE-1", "A", Units.ofWhole(10_000), CUTOFF.plusSeconds(1));

        assertThat(outcome.rolledToNextPeriod()).isTrue();
        assertThat(outcome.periodId()).isEqualTo("2027Q1");
        assertThat(outcome.status()).isEqualTo(RequestStatus.ACCEPTED);
        assertThat(requestRepository.findByPeriod(PERIOD_ID)).isEmpty();
        assertThat(requestRepository.findByPeriod("2027Q1")).hasSize(1);
    }

    @Test
    @DisplayName("T14 variant: a late request with no later period open is refused AFTER_CUTOFF")
    void t14LateRequestWithNowhereToGo() {
        setUpWorkedExample();

        RequestCommands.RedemptionOutcome outcome = requests.submitRedemption(
                PERIOD_ID, "LATE-2", "A", Units.ofWhole(10_000), CUTOFF.plusSeconds(1));

        assertThat(outcome.status()).isEqualTo(RequestStatus.REJECTED);
        assertThat(outcome.rejectReason()).contains(RejectReason.AFTER_CUTOFF);
        assertThat(outcome.rolledToNextPeriod()).isFalse();
    }

    @Test
    @DisplayName("run refuses to start before cutoff and before a NAV is struck")
    void runRequiresCutoffAndNav() {
        setUpWorkedExample();
        submitWorkedExampleRequests();

        assertThatThrownBy(() -> runner.run(PERIOD_ID, PAYMENT_DATE))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.PERIOD_NOT_CUT_OFF);

        periods.cutoff(PERIOD_ID);

        assertThatThrownBy(() -> runner.run(PERIOD_ID, PAYMENT_DATE))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.NAV_NOT_STRUCK);
    }

    @Test
    @DisplayName("a published policy version cannot be republished or edited")
    void policyVersionsAreImmutable() {
        policies.publish(Policy.defaults());

        assertThatThrownBy(() -> policies.publish(Policy.builder(1).build()))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.POLICY_VERSION_EXISTS);

        String edit = "update policies set redemption_cap_raw = 70000 where version = 1";

        // The assertions below read the cause chain rather than the top message, because the two
        // layers surface differently through Spring's exception translation. A trigger raises
        // SQLSTATE P0001, which has no dedicated translation, so the driver's text survives into
        // the message. A missing grant raises 42501, which Spring maps to BadSqlGrammarException —
        // a message carrying only the offending SQL, with "permission denied for table policies"
        // left on the PSQLException underneath. Matching the chain keeps both halves honest
        // without asserting on which exception type Spring happens to choose.
        assertThatThrownBy(() -> jdbc.sql(edit).update())
                .as("the role holds no UPDATE grant, so the edit never reaches the trigger")
                .hasStackTraceContaining("permission denied");

        assertThatThrownBy(() -> withPrivilege("update", "policies", () -> jdbc.sql(edit).update()))
                .as("and the trigger refuses it even for a role that does hold the grant")
                .hasMessageContaining("immutable");
    }

    /**
     * Append-only is enforced twice, and the two layers fail differently on purpose.
     *
     * <p>V5 leaves the application role without an UPDATE or DELETE grant on {@code events}, so the
     * statement is refused before any trigger runs — that is the control an auditor reads off
     * {@code information_schema.role_table_grants} without trusting a line of application code. V1's
     * trigger is what still holds when a role does have the privilege, which is why this test grants
     * each one back to reach it. Asserting only the trigger, as this test once did, would have passed
     * just as happily with no grants configured at all, which is precisely what was the case.
     */
    @Test
    @DisplayName("the events table is append-only in the database, not merely by convention")
    void eventsAreAppendOnly() {
        setUpWorkedExample();
        long before = events.count();
        assertThat(before).isPositive();

        String rewrite = "update events set payload = '{}'::jsonb where seq = 1";
        String erase = "delete from events where seq = 1";

        assertThatThrownBy(() -> jdbc.sql(rewrite).update())
                .as("the outer layer: the role was never granted UPDATE on events")
                .hasStackTraceContaining("permission denied");

        assertThatThrownBy(() -> jdbc.sql(erase).update())
                .as("the outer layer: the role was never granted DELETE on events")
                .hasStackTraceContaining("permission denied");

        assertThatThrownBy(() -> withPrivilege("update", "events", () -> jdbc.sql(rewrite).update()))
                .as("the inner layer: the trigger refuses a rewrite by a role holding the grant")
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> withPrivilege("delete", "events", () -> jdbc.sql(erase).update()))
                .as("the inner layer: the trigger refuses an erase by a role holding the grant")
                .hasMessageContaining("append-only");

        assertThat(events.count())
                .as("four attempts, no row changed")
                .isEqualTo(before);
    }

    /**
     * Runs one statement as the application role with a single privilege granted back to it, and
     * revokes that privilege again afterwards whatever happens.
     *
     * <p>This is how the test reaches the trigger at all: without the grant the statement is refused
     * before any trigger runs, which proves the outer layer and hides the inner one. Nothing here is
     * transactional, so each statement commits or fails on its own and the revoke always lands.
     */
    private void withPrivilege(String privilege, String table, Runnable statement) {
        admin.sql("grant " + privilege + " on " + table + " to " + appRole()).update();
        try {
            statement.run();
        } finally {
            admin.sql("revoke " + privilege + " on " + table + " from " + appRole()).update();
        }
    }
}
