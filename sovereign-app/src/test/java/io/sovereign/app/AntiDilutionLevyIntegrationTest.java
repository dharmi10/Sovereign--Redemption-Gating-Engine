package io.sovereign.app;

import io.sovereign.app.projection.PaymentRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.recon.CheckResult;
import io.sovereign.domain.request.RequestStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The anti-dilution levy end to end: published as a policy version, applied by the engine,
 * withheld from the payment rail, and reconciled at period close.
 *
 * <p>The domain tests already prove the arithmetic. What has to be proved here is the thing only
 * the application can get wrong: that the rail is instructed for the <em>net</em> amount while the
 * gross payout stays on the request row, and that the liability and cash checks of §7 agree with
 * both. A levy that reached the rail would overpay the investor and leave the fund short.
 */
class AntiDilutionLevyIntegrationTest extends PostgresIntegrationTest {

    /** T01's policy with the levy fully on, published as version 2. */
    private static Policy levyPolicy() {
        return Policy.builder(2).antiDilutionLevy(Rate.ONE).build();
    }

    @Test
    @DisplayName("the levy is withheld from the rail, and the period still closes clean")
    void levyIsWithheldFromThePayments() {
        setUpWorkedExample(levyPolicy());
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        PeriodResult result = queries.result(PERIOD_ID);

        assertThat(result.allocation().levyCharged())
                .as("the whole realised haircut cost is recharged")
                .isEqualTo(Money.ofCents(773_196));
        assertThat(result.allocation().totalNetPayout()).isEqualTo(Money.ofCents(49_226_802));

        // The register keeps the gross payout; the rail only ever saw the net. Request ids are
        // derived hashes, so both sides are keyed by investor.
        Map<String, Money> gross = Map.of(
                "A", Money.ofCents(24_999_687),
                "B", Money.ofCents(18_749_765),
                "C", Money.ofCents(6_250_546));
        Map<String, Money> net = Map.of(
                "A", Money.ofCents(24_613_094),
                "B", Money.ofCents(18_459_820),
                "C", Money.ofCents(6_153_888));

        for (RequestRepository.RedemptionRow row : requestRepository.findByPeriod(PERIOD_ID)) {
            assertThat(row.payout())
                    .as("gross payout for %s", row.investorId())
                    .contains(gross.get(row.investorId()));
            assertThat(row.netPayout())
                    .as("net payout for %s", row.investorId())
                    .isEqualTo(net.get(row.investorId()));
            assertThat(row.levy()).isEqualTo(
                    gross.get(row.investorId()).minus(net.get(row.investorId())));
            assertThat(row.status()).isEqualTo(RequestStatus.SETTLED);
        }

        List<PaymentRepository.PaymentRow> payments = paymentRepository.findByPeriod(PERIOD_ID);
        assertThat(payments).hasSize(3);
        assertThat(payments).allSatisfy(payment ->
                assertThat(payment.amount())
                        .as("payment for %s is net of the levy", payment.investorId())
                        .isEqualTo(net.get(payment.investorId())));

        Money paid = payments.stream()
                .map(payment -> rail.settledAmount(payment.instructionId()))
                .reduce(Money.ZERO, Money::plus);
        assertThat(paid)
                .as("the rail moved the net amount and not a cent more")
                .isEqualTo(Money.ofCents(49_226_802));
    }

    @Test
    @DisplayName("every close-time check passes with a levy, liability and cash included")
    void reconciliationAgreesWithTheLevy() {
        setUpWorkedExample(levyPolicy());
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        List<CheckResult> checks = reconciliation.runAll(PERIOD_ID);
        assertThat(checks).extracting(CheckResult::passed).containsOnly(true);
        assertThat(checks).as("the full §7 table ran").hasSizeGreaterThanOrEqualTo(9);

        // Cash closes $7,731.96 above where it would without a levy: the fund raised the gross
        // payout and kept the levy.
        assertThat(fundRepository.require(FUND_ID).sleeve()
                .marketValueOf(io.sovereign.domain.policy.AssetClass.CASH))
                .isEqualTo(Money.ofCents(20_773_196));
    }

    @Test
    @DisplayName("a published levy policy round-trips through the database unchanged")
    void thePolicyRoundTrips() {
        policies.publish(levyPolicy());

        Policy stored = policies.read(2);
        assertThat(stored.antiDilutionLevy()).isEqualTo(Rate.ONE);
        assertThat(stored.chargesAntiDilutionLevy()).isTrue();
        assertThat(stored).isEqualTo(levyPolicy());

        // And the default version still reads back with the levy off.
        policies.publish(Policy.defaults());
        assertThat(policies.read(1).antiDilutionLevy()).isEqualTo(Rate.ZERO);
    }

    @Test
    @DisplayName("the statement an advisor sends explains the levy in plain English")
    void theStatementExplainsTheLevy() {
        setUpWorkedExample(levyPolicy());
        submitWorkedExampleRequests();
        cutoffAndStrikeNav();
        runToClose();

        assertThat(queries.statement(PERIOD_ID, "C").narrative())
                .contains("anti-dilution levy of $966.58")
                .contains("the payment to you is $61538.88");
    }
}
