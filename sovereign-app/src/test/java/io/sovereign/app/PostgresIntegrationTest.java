package io.sovereign.app;

import io.sovereign.app.command.FundCommands;
import io.sovereign.app.command.PeriodCommands;
import io.sovereign.app.command.PeriodRunner;
import io.sovereign.app.command.PolicyCommands;
import io.sovereign.app.command.RailCallbackCommands;
import io.sovereign.app.command.RequestCommands;
import io.sovereign.app.config.FaultInjector;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.projection.FundRepository;
import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.app.query.PeriodQueryService;
import io.sovereign.app.rail.SimulatedPaymentRail;
import io.sovereign.app.recon.ReconciliationService;
import io.sovereign.app.ta.SimulatedTransferAgent;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The shared base for every integration test: a real Postgres, Flyway migrations applied by the
 * application exactly as they are in production, and a clean database before each test.
 *
 * <p>Postgres is deliberately real rather than an in-memory substitute. Half of what Sovereign
 * relies on for correctness lives in the database — the append-only trigger, the policy
 * immutability trigger, the unique constraints that enforce idempotency and optimistic
 * concurrency, {@code jsonb} — and none of that exists in H2.
 *
 * <p>Where that Postgres comes from depends on the environment. If {@code SOVEREIGN_TEST_DB_URL}
 * is set the suite uses it, which is how CI runs (a service container) and how a developer runs
 * against {@code docker compose up db}. Otherwise Testcontainers starts one. Supporting both is
 * not belt and braces: Testcontainers talks to the Docker daemon through docker-java, which does
 * not work against every Docker Desktop build, and a test suite that cannot run on a developer's
 * machine is a test suite that stops being run.
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
public abstract class PostgresIntegrationTest {

    private static final String EXTERNAL_URL = System.getenv("SOVEREIGN_TEST_DB_URL");
    private static final String EXTERNAL_USER =
            System.getenv().getOrDefault("SOVEREIGN_TEST_DB_USER", "sovereign");
    private static final String EXTERNAL_PASSWORD =
            System.getenv().getOrDefault("SOVEREIGN_TEST_DB_PASSWORD", "sovereign");

    static final PostgreSQLContainer<?> POSTGRES = EXTERNAL_URL != null ? null
            : new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("sovereign")
                    .withUsername("sovereign")
                    .withPassword("sovereign");

    static {
        if (POSTGRES != null) {
            // Started once per JVM and reused by every subclass; a container per test class would
            // add minutes to the build for no extra isolation, since each test truncates first.
            POSTGRES.start();
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        if (POSTGRES != null) {
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        } else {
            registry.add("spring.datasource.url", () -> EXTERNAL_URL);
            registry.add("spring.datasource.username", () -> EXTERNAL_USER);
            registry.add("spring.datasource.password", () -> EXTERNAL_PASSWORD);
        }
    }

    protected static final String FUND_ID = "northbank-pc-1";
    protected static final String PERIOD_ID = "2026Q4";
    protected static final LocalDate DEALING_DATE = LocalDate.of(2026, 12, 31);
    protected static final LocalDate PAYMENT_DATE = LocalDate.of(2027, 1, 5);
    protected static final Instant CUTOFF = Instant.parse("2026-12-24T17:00:00Z");

    @Autowired protected JdbcClient jdbc;
    @Autowired protected EventStore events;
    @Autowired protected PolicyCommands policies;
    @Autowired protected FundCommands funds;
    @Autowired protected PeriodCommands periods;
    @Autowired protected RequestCommands requests;
    @Autowired protected PeriodRunner runner;
    @Autowired protected RailCallbackCommands railCallbacks;
    @Autowired protected PeriodQueryService queries;
    @Autowired protected ReconciliationService reconciliation;
    @Autowired protected SimulatedPaymentRail rail;
    @Autowired protected SimulatedTransferAgent transferAgent;
    @Autowired protected FaultInjector faults;
    @Autowired protected PeriodRepository periodRepository;
    @Autowired protected RequestRepository requestRepository;
    @Autowired protected PaymentRepository paymentRepository;
    @Autowired protected FundRepository fundRepository;

    @BeforeEach
    void resetState() {
        // Truncation order follows the foreign keys. The events table is append-only to the
        // application role, but the test role owns it and may truncate, which is the only reason
        // this works — and the reason the trigger test asserts the application cannot.
        jdbc.sql("""
                truncate table reconciliation_breaks, reconciliation_checks, payments,
                               funding_trades, period_results, redemption_requests,
                               subscription_requests, carried_forward_remainders,
                               compulsory_candidates, dealing_periods, holdings,
                               sleeve_positions, funds, policies, events, idempotency_records
                restart identity cascade
                """).update();

        rail.reset();
        transferAgent.reset();
        faults.reset();
    }

    // --- fixtures -----------------------------------------------------------------------------

    /** The §5 worked example, as Northbank stands before 2026Q4. */
    protected Fund workedExampleFund() {
        Sleeve sleeve = Sleeve.of(
                SleevePosition.of(AssetClass.CASH, Money.ofDollars(200_000), Rate.ZERO),
                SleevePosition.of(AssetClass.TBILL, Money.ofDollars(300_000), Rate.ofBasisPoints(50)),
                SleevePosition.of(AssetClass.LIQUID_LOAN, Money.ofDollars(500_000), Rate.ofPercent(3)));

        return Fund.of(FUND_ID, Money.ofDollars(9_000_000), sleeve, List.of(
                Investor.of("A", Units.ofWhole(100_000)),
                Investor.of("B", Units.ofWhole(60_000)),
                Investor.of("C", Units.ofWhole(10_001)),
                Investor.of("Z", Units.ofWhole(829_999))));
    }

    /** Publishes the default policy, registers the fund and opens 2026Q4. */
    protected void setUpWorkedExample() {
        setUpWorkedExample(Policy.defaults());
    }

    protected void setUpWorkedExample(Policy policy) {
        policies.publish(policy);
        funds.register(workedExampleFund(), policy.version());
        periods.open(PERIOD_ID, FUND_ID, DEALING_DATE, CUTOFF, PAYMENT_DATE, policy.version());
    }

    /** Submits the three requests of the worked example, before cutoff. */
    protected void submitWorkedExampleRequests() {
        Instant beforeCutoff = CUTOFF.minusSeconds(3600);
        requests.submitRedemption(PERIOD_ID, "REQ-A", "A", Units.ofWhole(40_000), beforeCutoff);
        requests.submitRedemption(PERIOD_ID, "REQ-B", "B", Units.ofWhole(30_000), beforeCutoff);
        requests.submitRedemption(PERIOD_ID, "REQ-C", "C", Units.ofWhole(10_001), beforeCutoff);
    }

    /** Cuts off and strikes the worked example's NAV: $10,000,000 and $10.000000 per unit. */
    protected void cutoffAndStrikeNav() {
        periods.cutoff(PERIOD_ID);
        periods.strikeNav(PERIOD_ID, Money.ofDollars(10_000_000), NavPerUnit.ofDollars(10));
    }

    /** Drives the period all the way to CLOSED, settling trades and payments on the way. */
    protected void runToClose() {
        runner.run(PERIOD_ID, PAYMENT_DATE);
        settleAllPayments();
        uploadMatchingPositionFile();
        io.sovereign.app.command.RunOutcome outcome = runner.run(PERIOD_ID, PAYMENT_DATE);
        if (outcome.reconciliationFailed()) {
            throw new AssertionError("the period could not close: " + outcome.stoppedBecause());
        }
    }

    protected void settleAllPayments() {
        paymentRepository.findByPeriod(PERIOD_ID)
                .forEach(payment -> railCallbacks.settled(payment.instructionId()));
    }

    /** A transfer agent file that agrees with Sovereign's register, so no break is raised. */
    protected void uploadMatchingPositionFile() {
        java.util.Map<String, Units> positions = new java.util.TreeMap<>();
        queries.result(PERIOD_ID).closingFund().investorsInIdOrder()
                .forEach(investor -> positions.put(investor.id(), investor.holding()));
        transferAgent.uploadPositionFile(FUND_ID, DEALING_DATE, positions);
    }
}
