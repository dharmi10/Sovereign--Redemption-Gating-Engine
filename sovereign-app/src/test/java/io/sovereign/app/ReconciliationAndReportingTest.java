package io.sovereign.app;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.recon.BreakType;
import io.sovereign.app.recon.ReconciliationBreak;
import io.sovereign.app.recon.ReconciliationService;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.CounterfactualDiff;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.recon.ConservationChecks;
import io.sovereign.domain.statement.AllocationStatement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The reconciliation checks of §7, the break classification, and the three reporting
 * differentiators: the per-investor statement, the dilution report and the counterfactual replay.
 */
@DisplayName("reconciliation and reporting")
class ReconciliationAndReportingTest extends PostgresIntegrationTest {

    @Test
    @DisplayName("every §7 check passes on a clean period, and a failure blocks CLOSED")
    void checksGateTheClose() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);
        settleAllPayments();

        // No transfer agent file yet, so register-versus-TA cannot pass and the period must not
        // close. A fund that closes a period it cannot reconcile has no idea what it owns.
        var refused = runner.run(PERIOD_ID, PAYMENT_DATE);
        assertThat(refused.reconciliationFailed()).isTrue();
        assertThat(refused.failedChecks()).contains(ReconciliationService.REGISTER_VS_TA);
        assertThat(refused.stateAfter()).isEqualTo(io.sovereign.domain.period.PeriodState.SETTLING);
        assertThat(reconciliation.checksFor(PERIOD_ID))
                .as("the evidence survives the refused close")
                .isNotEmpty();

        uploadMatchingPositionFile();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        List<CheckResult> checks = reconciliation.checksFor(PERIOD_ID);
        assertThat(checks).extracting(CheckResult::name).contains(
                ConservationChecks.UNIT_CONSERVATION_FUND,
                ConservationChecks.UNIT_CONSERVATION_INVESTOR,
                ConservationChecks.CASH_CONSERVATION,
                ConservationChecks.PAYOUT_CONSERVATION,
                ConservationChecks.CAPACITY_RESPECTED,
                ConservationChecks.BUFFER_RESPECTED,
                ReconciliationService.LIABILITY,
                ReconciliationService.REGISTER_VS_TA,
                ReconciliationService.CASH_VS_RAIL,
                ReconciliationService.PROJECTION_REBUILD);
        assertThat(checks).allSatisfy(check ->
                assertThat(check.passed()).as("check %s: %s", check.name(), check.detail()).isTrue());
    }

    @Test
    @DisplayName("a quantity difference against the TA file raises a QUANTITY_BREAK")
    void quantityBreakAgainstTransferAgent() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);
        settleAllPayments();

        // The agent's file disagrees with Sovereign by one micro-unit on A.
        Map<String, Units> positions = new TreeMap<>();
        queries.result(PERIOD_ID).closingFund().investorsInIdOrder()
                .forEach(investor -> positions.put(investor.id(), investor.holding()));
        positions.put("A", Units.ofMicro(positions.get("A").microUnits() + 1L));
        transferAgent.uploadPositionFile(FUND_ID, DEALING_DATE, positions);

        assertThat(runner.run(PERIOD_ID, PAYMENT_DATE).reconciliationFailed()).isTrue();

        List<ReconciliationBreak> breaks = reconciliation.breaksFor(PERIOD_ID);
        assertThat(breaks).hasSize(1);
        ReconciliationBreak raised = breaks.get(0);
        assertThat(raised.type()).isEqualTo(BreakType.QUANTITY_BREAK);
        assertThat(raised.source()).isEqualTo(ReconciliationBreak.REGISTER_VS_TA);
        assertThat(raised.investorId()).contains("A");
        assertThat(raised.difference())
                .as("one micro-unit, in Sovereign's favour")
                .isEqualTo(-1L);
        assertThat(raised.status()).isEqualTo(ReconciliationBreak.Status.OPEN);
        assertThat(raised.firstSeenDate()).isEqualTo(DEALING_DATE);
    }

    @Test
    @DisplayName("an investor the TA does not have raises MISSING_AT_TA, and clears when it appears")
    void missingAtTransferAgentThenCleared() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);
        settleAllPayments();

        Map<String, Units> positions = new TreeMap<>();
        queries.result(PERIOD_ID).closingFund().investorsInIdOrder()
                .forEach(investor -> positions.put(investor.id(), investor.holding()));
        positions.remove("C");
        transferAgent.uploadPositionFile(FUND_ID, DEALING_DATE, positions);

        assertThat(runner.run(PERIOD_ID, PAYMENT_DATE).reconciliationFailed()).isTrue();

        assertThat(reconciliation.breaksFor(PERIOD_ID))
                .singleElement()
                .satisfies(raised -> {
                    assertThat(raised.type()).isEqualTo(BreakType.MISSING_AT_TA);
                    assertThat(raised.investorId()).contains("C");
                });

        // The agent sends a corrected file. The break clears and keeps its identity, because the
        // break id is a hash of the period, the source and the investor rather than a fresh uuid.
        String breakId = reconciliation.breaksFor(PERIOD_ID).get(0).breakId();
        uploadMatchingPositionFile();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        List<ReconciliationBreak> after = reconciliation.breaksFor(PERIOD_ID);
        assertThat(after).singleElement().satisfies(raised -> {
            assertThat(raised.breakId()).isEqualTo(breakId);
            assertThat(raised.status()).isEqualTo(ReconciliationBreak.Status.CLEARED);
        });
    }

    @Test
    @DisplayName("an extra investor in the TA file raises MISSING_INTERNAL")
    void missingInternally() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);
        settleAllPayments();

        Map<String, Units> positions = new TreeMap<>();
        queries.result(PERIOD_ID).closingFund().investorsInIdOrder()
                .forEach(investor -> positions.put(investor.id(), investor.holding()));
        positions.put("GHOST", Units.ofWhole(5_000));
        transferAgent.uploadPositionFile(FUND_ID, DEALING_DATE, positions);

        assertThat(runner.run(PERIOD_ID, PAYMENT_DATE).reconciliationFailed()).isTrue();

        assertThat(reconciliation.breaksFor(PERIOD_ID))
                .singleElement()
                .satisfies(raised -> {
                    assertThat(raised.type()).isEqualTo(BreakType.MISSING_INTERNAL);
                    assertThat(raised.investorId()).contains("GHOST");
                    assertThat(raised.externalValue()).isEqualTo(Units.ofWhole(5_000).microUnits());
                });
    }

    @Test
    @DisplayName("a payment instructed but not confirmed is a TIMING break, not a quantity break")
    void timingBreakAgainstRail() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);
        uploadMatchingPositionFile();

        // Payments are instructed but no callback has arrived, so the cash ledger and the rail
        // disagree for a reason that will resolve itself.
        List<CheckResult> checks = reconciliation.runAll(PERIOD_ID);

        assertThat(checks).filteredOn(check -> check.name().equals(ReconciliationService.CASH_VS_RAIL))
                .singleElement()
                .satisfies(check -> assertThat(check.passed())
                        .as("a timing difference is not a failure")
                        .isTrue());

        assertThat(reconciliation.breaksFor(PERIOD_ID))
                .isNotEmpty()
                .allSatisfy(raised -> assertThat(raised.type()).isEqualTo(BreakType.TIMING));

        // Once the rail confirms, the timing breaks clear.
        settleAllPayments();
        reconciliation.runAll(PERIOD_ID);

        assertThat(reconciliation.breaksFor(PERIOD_ID))
                .allSatisfy(raised -> assertThat(raised.status())
                        .isEqualTo(ReconciliationBreak.Status.CLEARED));
    }

    @Test
    @DisplayName("the statement explains C's 62.4992% fill in plain English, deterministically")
    void perInvestorStatement() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        AllocationStatement statement = queries.statement(PERIOD_ID, "C");

        assertThat(statement.requestedUnits()).isEqualTo(Units.ofWhole(10_001));
        assertThat(statement.allocatedUnits()).isEqualTo(Units.ofMicro(6_250_546_868L));
        assertThat(statement.payout()).isEqualTo(Money.ofCents(6_250_546L));
        assertThat(statement.remainderUnits()).isEqualTo(Units.ofMicro(3_750_453_132L));
        assertThat(statement.fillFraction()).isEqualTo(Rate.ofRaw(624_992));

        String narrative = statement.narrative();
        assertThat(narrative)
                .contains("You requested 10001.000000 units")
                .contains("Demand this period was 80001.000000 units")
                .contains("capacity of 50000.000000 units")
                .contains("filled at 62.4992%")
                .contains("You received 6250.546868 units at $10.000000")
                .contains("a payment of $62505.46")
                .contains("were cancelled from the request; you may resubmit next period");

        // The same period produces byte-identical text, because the template is deterministic and
        // no language model is anywhere near it.
        assertThat(queries.statement(PERIOD_ID, "C").narrative()).isEqualTo(narrative);
    }

    @Test
    @DisplayName("an investor with no request in the period has no statement")
    void statementForAnInvestorWhoDidNotRequest() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        assertThatThrownBy(() -> queries.statement(PERIOD_ID, "Z"))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.REQUEST_NOT_FOUND);
    }

    @Test
    @DisplayName("the dilution report attributes $7,731.96 of cost to the investors who stayed")
    void dilutionReport() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        var dilution = queries.dilution(PERIOD_ID);

        assertThat(dilution.haircutCost()).isEqualTo(Money.ofCents(773_196L));
        assertThat(dilution.redemptionsPaid()).isEqualTo(Money.ofCents(49_999_998L));
        assertThat(dilution.costAsShareOfPaid().toPercentString(2)).isEqualTo("1.54");
        assertThat(dilution.remainingUnits()).isEqualTo(Units.ofWhole(950_000));
        // $7,731.96 over 950,000 units is $0.008138 per unit: the permanent reduction in NAV per
        // unit borne by everyone who stayed in the fund.
        assertThat(dilution.navPerUnitImpact())
                .as("the cost spread over the units that remain")
                .isEqualTo(8_138L);
        assertThat(dilution.navPerUnitImpactString()).isEqualTo("0.008138");
    }

    @Test
    @DisplayName("counterfactual: a 7% cap would have filled every request at about 87.5%")
    void counterfactualAtASevenPercentCap() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        // Publish the alternative policy and ask the question a board actually asks.
        policies.publish(Policy.builder(7).redemptionCap(Rate.ofPercent(7)).build());

        CounterfactualDiff diff = queries.counterfactual(PERIOD_ID, 7);

        assertThat(diff.baseVersion()).isEqualTo(1);
        assertThat(diff.otherVersion()).isEqualTo(7);
        assertThat(diff.period().baseFillFraction().toPercentString(4)).isEqualTo("62.4992");
        assertThat(diff.period().otherFillFraction().toPercentString(4)).isEqualTo("87.4989");

        assertThat(diff.period().capacityDeltaCents())
                .as("a 7% cap raises capacity from $500,000 to $700,000")
                .isEqualTo(20_000_000L);
        assertThat(diff.period().otherCapacity()).isEqualTo(Money.ofDollars(700_000));
        assertThat(diff.period().baseGateState())
                .isEqualTo(io.sovereign.domain.gate.GateState.PRORATED_BY_CAP);

        // Every investor is paid more, the fund sells more loans, and the haircut cost rises.
        assertThat(diff.perInvestor()).hasSize(3);
        assertThat(diff.perInvestor()).allSatisfy(row -> {
            assertThat(row.allocatedUnitsDelta()).isPositive();
            assertThat(row.payoutDeltaCents()).isPositive();
        });
        assertThat(diff.period().haircutCostDeltaCents())
                .as("funding $200,000 more from the sleeve costs more in haircuts")
                .isPositive();
        assertThat(diff.period().otherCoverageRatio().raw())
                .as("and leaves the fund less able to meet next period's cap")
                .isLessThan(diff.period().baseCoverageRatio().raw());
    }

    @Test
    @DisplayName("counterfactual and replay write nothing: the stored result is untouched")
    void counterfactualIsReadOnly() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        long eventsBefore = events.count();
        String digestBefore = periodRepository.findDigests(PERIOD_ID).orElseThrow().resultDigest();

        policies.publish(Policy.builder(9).redemptionCap(Rate.ofPercent(10)).build());
        long eventsAfterPublish = events.count();

        queries.counterfactual(PERIOD_ID, 9);
        queries.replay(PERIOD_ID);
        queries.result(PERIOD_ID);

        assertThat(events.count())
                .as("replaying and asking what-if appends nothing")
                .isEqualTo(eventsAfterPublish);
        assertThat(periodRepository.findDigests(PERIOD_ID).orElseThrow().resultDigest())
                .isEqualTo(digestBefore);
        assertThat(eventsAfterPublish).isGreaterThan(eventsBefore);
    }

    @Test
    @DisplayName("only a closed period can be replayed or compared")
    void replayRequiresAClosedPeriod() {
        setUpWorkedExample();
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runner.run(PERIOD_ID, PAYMENT_DATE);

        assertThatThrownBy(() -> queries.replay(PERIOD_ID))
                .isInstanceOf(SovereignException.class)
                .extracting(e -> ((SovereignException) e).problem())
                .isEqualTo(SovereignProblem.PERIOD_NOT_CLOSED);
    }
}
