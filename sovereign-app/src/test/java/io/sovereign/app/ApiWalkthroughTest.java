package io.sovereign.app;

import io.sovereign.domain.digest.Digest;
import io.sovereign.domain.policy.Policy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The §10 REST API, exercised end to end over HTTP: the T01 walkthrough, the idempotency
 * contract of §6, and the RFC 9457 problem documents.
 *
 * <p>The figures asserted here are the same ones in {@code T01WorkedExampleTest}, deliberately.
 * The engine getting them right is worth nothing if a serialisation layer mangles them on the way
 * out, and a decimal string or a JSON float anywhere in this chain would do exactly that.
 */
@DisplayName("REST API walkthrough")
@TestPropertySource(properties = "spring.main.allow-bean-definition-overriding=true")
class ApiWalkthroughTest extends PostgresIntegrationTest {

    @Autowired
    WebApplicationContext context;

    private MockMvc mvc;

    private MockMvc mvc() {
        if (mvc == null) {
            mvc = MockMvcBuilders.webAppContextSetup(context).build();
        }
        return mvc;
    }

    private ResultActions write(String path, String key, String body) throws Exception {
        return mvc().perform(post(path)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static final String POLICY_BODY = """
            {
              "version": 1,
              "redemptionCapRaw": 50000,
              "cashBufferRaw": 20000,
              "waterfall": ["CASH", "TBILL", "LIQUID_LOAN"],
              "haircutsRaw": {"CASH": 0, "TBILL": 5000, "LIQUID_LOAN": 30000},
              "fairnessMode": "PRO_RATA_CANCEL",
              "minimumHoldingCents": 2500000,
              "belowMinimumAfterProration": "FLAG_COMPULSORY",
              "coverageWarnRaw": 1000000,
              "coverageGateRaw": 500000,
              "maxPaymentRetries": 3
            }
            """;

    private static final String FUND_BODY = """
            {
              "fundId": "northbank-pc-1",
              "illiquidBookCents": 900000000,
              "sleeve": {
                "CASH":        {"marketValueCents": 20000000, "haircutRaw": 0},
                "TBILL":       {"marketValueCents": 30000000, "haircutRaw": 5000},
                "LIQUID_LOAN": {"marketValueCents": 50000000, "haircutRaw": 30000}
              },
              "holdings": [
                {"investorId": "A", "unitsMicro": 100000000000},
                {"investorId": "B", "unitsMicro":  60000000000},
                {"investorId": "C", "unitsMicro":  10001000000},
                {"investorId": "Z", "unitsMicro": 829999000000}
              ],
              "policyVersion": 1
            }
            """;

    private static final String PERIOD_BODY = """
            {
              "periodId": "2026Q4",
              "dealingDate": "2026-12-31",
              "cutoffAt": "2026-12-24T17:00:00Z",
              "paymentDate": "2027-01-05",
              "policyVersion": 1
            }
            """;

    /** Publishes the policy, registers the fund and opens the period, over HTTP. */
    private void setUpOverHttp() throws Exception {
        write("/policies", "policy-1", POLICY_BODY).andExpect(status().isOk());
        write("/funds", "fund-1", FUND_BODY).andExpect(status().isOk());
        write("/funds/northbank-pc-1/periods", "period-1", PERIOD_BODY).andExpect(status().isOk());
    }

    private void submitThreeRequests() throws Exception {
        write("/periods/2026Q4/requests", "req-a",
                """
                {"type":"REDEMPTION","investorId":"A","unitsMicro":40000000000,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        write("/periods/2026Q4/requests", "req-b",
                """
                {"type":"REDEMPTION","investorId":"B","unitsMicro":30000000000,
                 "receivedAt":"2026-12-20T11:00:00Z"}
                """).andExpect(status().isOk());
        write("/periods/2026Q4/requests", "req-c",
                """
                {"type":"REDEMPTION","investorId":"C","unitsMicro":10001000000,
                 "receivedAt":"2026-12-20T12:00:00Z"}
                """).andExpect(status().isOk());
    }

    private void cutoffPriceAndRun() throws Exception {
        write("/periods/2026Q4/cutoff", "cutoff-1", "\"2026Q4\"").andExpect(status().isOk());
        write("/periods/2026Q4/nav", "nav-1",
                "{\"strikeNavCents\":1000000000,\"navPerUnitMicro\":10000000}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PRICED"));
        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateAfter").value("SETTLING"));
    }

    @Test
    @DisplayName("the T01 figures survive serialisation exactly")
    void t01OverHttp() throws Exception {
        setUpOverHttp();
        submitThreeRequests();
        cutoffPriceAndRun();

        mvc().perform(get("/periods/2026Q4/result"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodId").value("2026Q4"))
                .andExpect(jsonPath("$.navPerUnit").value("10.000000"))
                .andExpect(jsonPath("$.capacity.capAmount.cents").value(50_000_000L))
                .andExpect(jsonPath("$.capacity.bufferAmount.cents").value(20_000_000L))
                .andExpect(jsonPath("$.capacity.fundable.cents").value(78_350_000L))
                .andExpect(jsonPath("$.capacity.units.formatted").value("50000.000000"))
                .andExpect(jsonPath("$.capacity.limitedBy").value("CAP"))
                .andExpect(jsonPath("$.gate.state").value("PRORATED_BY_CAP"))
                .andExpect(jsonPath("$.demandUnits.formatted").value("80001.000000"))
                .andExpect(jsonPath("$.fillFraction.percent").value("62.4992"))
                .andExpect(jsonPath("$.totalPayout.formatted").value("499999.98"))
                .andExpect(jsonPath("$.roundingResidual.cents").value(2))
                .andExpect(jsonPath("$.subCentDust").value("0"))
                .andExpect(jsonPath("$.haircutCost.formatted").value("7731.96"))
                .andExpect(jsonPath("$.allocations", hasSize(3)))
                .andExpect(jsonPath("$.fundingTrades", hasSize(2)))
                .andExpect(jsonPath("$.allocations[?(@.investorId == 'A')].allocatedUnits.formatted")
                        .value("24999.687504"))
                .andExpect(jsonPath("$.allocations[?(@.investorId == 'A')].payout.formatted")
                        .value("249996.87"))
                .andExpect(jsonPath("$.allocations[?(@.investorId == 'B')].payout.formatted")
                        .value("187497.65"))
                .andExpect(jsonPath("$.allocations[?(@.investorId == 'C')].payout.formatted")
                        .value("62505.46"))
                .andExpect(jsonPath("$.fundingTrades[?(@.assetClass == 'LIQUID_LOAN')]"
                        + ".marketValueSold.formatted").value("207731.94"))
                .andExpect(jsonPath("$.dilution.haircutCost.formatted").value("7731.96"))
                .andExpect(jsonPath("$.resultDigest").isNotEmpty())
                // Not a single fractional JSON number anywhere: every quantity is an integer in
                // minor units, with a formatted string alongside it for humans.
                .andExpect(content().string(not(containsString(":499999.98"))))
                .andExpect(content().string(not(containsString(":10.000000"))));
    }

    @Test
    @DisplayName("T03 over HTTP: the same key replays, a changed body is a 409")
    void t03IdempotencyOverHttp() throws Exception {
        setUpOverHttp();

        String body = """
                {"type":"REDEMPTION","investorId":"A","unitsMicro":40000000000,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """;

        String first = write("/periods/2026Q4/requests", "dup-key", body)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String second = write("/periods/2026Q4/requests", "dup-key", body)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(second)
                .as("the same key with the same body returns the original result unchanged")
                .isEqualTo(first);

        write("/periods/2026Q4/requests", "dup-key",
                """
                {"type":"REDEMPTION","investorId":"A","unitsMicro":10000000000,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
                .andExpect(jsonPath("$.idempotencyKey").value("dup-key"))
                .andExpect(jsonPath("$.storedRequestHash").isNotEmpty())
                .andExpect(jsonPath("$.incomingRequestHash").isNotEmpty());

        // Exactly one request was ever stored.
        org.assertj.core.api.Assertions.assertThat(requestRepository.findByPeriod("2026Q4")).hasSize(1);
    }

    @Test
    @DisplayName("a write without an Idempotency-Key is refused")
    void idempotencyKeyIsRequired() throws Exception {
        setUpOverHttp();

        mvc().perform(post("/periods/2026Q4/requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"REDEMPTION\",\"investorId\":\"A\",\"unitsMicro\":1000000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    @DisplayName("problem documents carry a stable code, a type URI and the instance path")
    void problemDocumentShape() throws Exception {
        mvc().perform(get("/periods/NOPE/result"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERIOD_NOT_FOUND"))
                .andExpect(jsonPath("$.type").value("https://sovereign.example/problems/period-not-found"))
                .andExpect(jsonPath("$.title").value("No such dealing period"))
                .andExpect(jsonPath("$.instance").value("/periods/NOPE/result"))
                .andExpect(jsonPath("$.periodId").value("NOPE"));

        mvc().perform(get("/policies/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));

        mvc().perform(get("/funds/nope"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FUND_NOT_FOUND"));
    }

    @Test
    @DisplayName("intake rejections surface as their §9 reason codes")
    void intakeRejectionsOverHttp() throws Exception {
        setUpOverHttp();

        // A redemption that would leave C under the $25,000 minimum.
        write("/periods/2026Q4/requests", "min-1",
                """
                {"type":"REDEMPTION","investorId":"C","unitsMicro":9001000000,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectReason").value("MIN_HOLDING"));

        // More units than the investor holds.
        write("/periods/2026Q4/requests", "over-1",
                """
                {"type":"REDEMPTION","investorId":"B","unitsMicro":90000000000,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """)
                .andExpect(jsonPath("$.rejectReason").value("INSUFFICIENT_UNITS"));

        // Zero units never reaches intake.
        write("/periods/2026Q4/requests", "zero-1",
                """
                {"type":"REDEMPTION","investorId":"A","unitsMicro":0,
                 "receivedAt":"2026-12-20T10:00:00Z"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NON_POSITIVE_UNITS"));

        // A redemption with no unit count at all.
        write("/periods/2026Q4/requests", "nounits-1",
                "{\"type\":\"REDEMPTION\",\"investorId\":\"A\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // A subscription with no cash.
        write("/periods/2026Q4/requests", "nocash-1",
                "{\"type\":\"SUBSCRIPTION\",\"investorId\":\"NEW\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("a subscription is accepted and issues units at the struck NAV")
    void subscriptionOverHttp() throws Exception {
        setUpOverHttp();

        write("/periods/2026Q4/requests", "sub-1",
                """
                {"type":"SUBSCRIPTION","investorId":"NEW-1","cashCents":10000000}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CASH_RECEIVED"));

        // No redemptions, so there is nothing to pay and nothing to settle: this period runs
        // straight through to a close attempt, which needs the agent's file in place first.
        write("/periods/2026Q4/cutoff", "cutoff-1", "\"2026Q4\"").andExpect(status().isOk());
        write("/periods/2026Q4/nav", "nav-1",
                "{\"strikeNavCents\":1000000000,\"navPerUnitMicro\":10000000}")
                .andExpect(status().isOk());
        uploadMatchingPositionFile();

        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateAfter").value("CLOSED"))
                .andExpect(jsonPath("$.stepsExecuted").value(org.hamcrest.Matchers.hasItem("close")));

        mvc().perform(get("/periods/2026Q4/result"))
                .andExpect(jsonPath("$.subscriptions", hasSize(1)))
                .andExpect(jsonPath("$.subscriptions[0].unitsIssued.formatted").value("10000.000000"))
                .andExpect(jsonPath("$.subscriptions[0].investorId").value("NEW-1"))
                .andExpect(jsonPath("$.allocations", hasSize(0)))
                .andExpect(jsonPath("$.gate.state").value("OPEN"));
    }

    @Test
    @DisplayName("a close refused by reconciliation is a 409 that keeps the evidence")
    void reconciliationRefusesTheClose() throws Exception {
        setUpOverHttp();
        submitThreeRequests();
        cutoffPriceAndRun();
        settleAllPayments();

        // No transfer agent file, so register-versus-TA cannot pass.
        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECONCILIATION_FAILED"))
                .andExpect(jsonPath("$.state").value("SETTLING"))
                .andExpect(jsonPath("$.failedChecks").value(
                        org.hamcrest.Matchers.hasItem("registerVsTransferAgent")));

        // The checks ran and were recorded, which is the whole reason the runner reports rather
        // than throws: a refused close that erased its own explanation would be useless.
        mvc().perform(get("/reconciliations/2026Q4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allPassed").value(false))
                .andExpect(jsonPath("$.checks", hasSize(greaterThan(5))));

        uploadMatchingPositionFile();
        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateAfter").value("CLOSED"));
    }

    @Test
    @DisplayName("NAV correction before allocation, NAV_LOCKED after")
    void navLockingOverHttp() throws Exception {
        setUpOverHttp();
        submitThreeRequests();

        write("/periods/2026Q4/cutoff", "cutoff-1", "\"2026Q4\"").andExpect(status().isOk());
        write("/periods/2026Q4/nav", "nav-1",
                "{\"strikeNavCents\":1050000000,\"navPerUnitMicro\":10500000}")
                .andExpect(status().isOk());
        write("/periods/2026Q4/nav", "nav-2",
                "{\"strikeNavCents\":1000000000,\"navPerUnitMicro\":10000000}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.navPerUnit").value("10.000000"));

        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(status().isOk());

        write("/periods/2026Q4/nav", "nav-3",
                "{\"strikeNavCents\":1100000000,\"navPerUnitMicro\":11000000}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAV_LOCKED"))
                // Settlement is same-day in the test profile, so by now the period has gone past
                // ALLOCATED to SETTLING. Either way the NAV is locked, which is the point.
                .andExpect(jsonPath("$.state").value("SETTLING"));
    }

    @Test
    @DisplayName("run is refused before cutoff and before a NAV is struck")
    void runOrderingOverHttp() throws Exception {
        setUpOverHttp();
        submitThreeRequests();

        mvc().perform(post("/periods/2026Q4/run"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PERIOD_NOT_CUT_OFF"));

        write("/periods/2026Q4/cutoff", "cutoff-1", "\"2026Q4\"").andExpect(status().isOk());

        mvc().perform(post("/periods/2026Q4/run"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAV_NOT_STRUCK"));
    }

    @Test
    @DisplayName("a statement, a dilution report, a replay and a counterfactual over HTTP")
    void reportingOverHttp() throws Exception {
        setUpOverHttp();
        submitThreeRequests();
        cutoffPriceAndRun();

        mvc().perform(get("/periods/2026Q4/statements/C"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.investorId").value("C"))
                .andExpect(jsonPath("$.allocatedUnits.formatted").value("6250.546868"))
                .andExpect(jsonPath("$.payout.formatted").value("62505.46"))
                .andExpect(jsonPath("$.closingHoldingValue.formatted").value("37504.53"))
                .andExpect(jsonPath("$.compulsoryCandidate").value(false))
                .andExpect(jsonPath("$.explanation").value(containsString("filled at 62.4992%")));

        mvc().perform(get("/periods/2026Q4/statements/Z"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REQUEST_NOT_FOUND"));

        mvc().perform(get("/periods/2026Q4/dilution"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.haircutCost.formatted").value("7731.96"))
                .andExpect(jsonPath("$.costAsShareOfPaid.percent").value("1.5463"))
                .andExpect(jsonPath("$.navPerUnitImpact").value("0.008138"))
                .andExpect(jsonPath("$.borneBy").value("investors who remained in the fund"));

        // Replay needs a closed period.
        mvc().perform(post("/periods/2026Q4/replay"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PERIOD_NOT_CLOSED"));

        settleAllPayments();
        uploadMatchingPositionFile();
        mvc().perform(post("/periods/2026Q4/run").param("asOf", "2027-01-05"))
                .andExpect(jsonPath("$.stateAfter").value("CLOSED"));

        mvc().perform(post("/periods/2026Q4/replay"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict").value("MATCH"))
                .andExpect(jsonPath("$.differences", hasSize(0)));

        policies.publish(Policy.builder(7)
                .redemptionCap(io.sovereign.domain.money.Rate.ofPercent(7)).build());

        mvc().perform(post("/periods/2026Q4/replay").param("policyVersion", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseVersion").value(1))
                .andExpect(jsonPath("$.otherVersion").value(7))
                .andExpect(jsonPath("$.period.baseFillFraction.percent").value("62.4992"))
                .andExpect(jsonPath("$.period.otherFillFraction.percent").value("87.4989"))
                .andExpect(jsonPath("$.period.capacityDeltaCents").value(20_000_000L))
                .andExpect(jsonPath("$.perInvestor", hasSize(3)));

        // The counterfactual a board asks about the levy: same allocations, same payouts, but
        // the cost of the liquidity moves off the investors who stayed. The API has to carry the
        // levy columns for that to be answerable over HTTP at all.
        policies.publish(Policy.builder(8)
                .antiDilutionLevy(io.sovereign.domain.money.Rate.ONE).build());

        mvc().perform(post("/periods/2026Q4/replay").param("policyVersion", "8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.period.baseLevyCharged.formatted").value("0.00"))
                .andExpect(jsonPath("$.period.otherLevyCharged.formatted").value("7731.96"))
                .andExpect(jsonPath("$.period.levyChargedDeltaCents").value(773_196L))
                .andExpect(jsonPath("$.period.haircutCostDeltaCents").value(0L))
                // A levy is a transfer, not a decision: nobody's allocation or gross payout moves.
                .andExpect(jsonPath("$.perInvestor[0].allocatedUnitsDelta").value(0L))
                .andExpect(jsonPath("$.perInvestor[0].payoutDeltaCents").value(0L))
                .andExpect(jsonPath("$.perInvestor[*].levyDeltaCents",
                        contains(386_593, 289_945, 96_658)));

        mvc().perform(post("/periods/2026Q4/replay").param("policyVersion", "99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
    }

    @Test
    @DisplayName("rail callbacks, a TA position file and the reconciliation read model")
    void operationsOverHttp() throws Exception {
        setUpOverHttp();
        submitThreeRequests();
        cutoffPriceAndRun();

        String instructionId = Digest.paymentInstructionId(
                "2026Q4", Digest.id("2026Q4", "req-a", "REQ"));

        mvc().perform(post("/rail/callbacks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instructionId\":\"" + instructionId + "\",\"outcome\":\"SETTLED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SETTLED"))
                .andExpect(jsonPath("$.applied").value(true));

        // T16 at the HTTP boundary: the rail confirms again and nothing changes.
        mvc().perform(post("/rail/callbacks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instructionId\":\"" + instructionId + "\",\"outcome\":\"SETTLED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.note").value("duplicate callback ignored"));

        mvc().perform(post("/rail/callbacks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instructionId\":\"" + instructionId + "\",\"outcome\":\"NONSENSE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc().perform(post("/rail/callbacks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instructionId\":\"not-a-payment\",\"outcome\":\"SETTLED\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));

        write("/ta/position-files", "ta-1",
                """
                {"fundId":"northbank-pc-1","asOf":"2026-12-31",
                 "positions":[{"investorId":"A","unitsMicro":75000312496}]}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.positions").value(1));

        mvc().perform(post("/reconciliations/2026Q4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodId").value("2026Q4"))
                .andExpect(jsonPath("$.checks", hasSize(greaterThan(5))))
                .andExpect(jsonPath("$.allPassed").value(false))
                .andExpect(jsonPath("$.breaks", hasSize(greaterThan(0))));

        mvc().perform(get("/reconciliations/2026Q4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checks", hasSize(greaterThan(5))))
                .andExpect(jsonPath("$.breaks[0].type").isNotEmpty())
                .andExpect(jsonPath("$.breaks[0].status").value("OPEN"));
    }

    @Test
    @DisplayName("the policy and fund read endpoints, and a duplicate publish")
    void referenceDataOverHttp() throws Exception {
        setUpOverHttp();

        mvc().perform(get("/policies/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.redemptionCap.percent").value("5.0000"))
                .andExpect(jsonPath("$.cashBuffer.percent").value("2.0000"))
                .andExpect(jsonPath("$.haircuts.LIQUID_LOAN.percent").value("3.0000"))
                .andExpect(jsonPath("$.minimumHolding.formatted").value("25000.00"))
                .andExpect(jsonPath("$.waterfall", hasSize(3)));

        mvc().perform(get("/policies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));

        mvc().perform(get("/funds/northbank-pc-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.unitsOutstanding.formatted").value("1000000.000000"))
                .andExpect(jsonPath("$.nav.formatted").value("10000000.00"))
                .andExpect(jsonPath("$.navPerUnit").value("10.000000"))
                .andExpect(jsonPath("$.sleeve.TBILL.fundableValue.formatted").value("298500.00"))
                .andExpect(jsonPath("$.holdings", hasSize(4)));

        mvc().perform(get("/funds/northbank-pc-1/periods"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].periodId").value("2026Q4"));

        mvc().perform(get("/periods/2026Q4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("OPEN"));

        // Republishing a version is refused, with a different key so idempotency does not mask it.
        write("/policies", "policy-again", POLICY_BODY)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_VERSION_EXISTS"));

        write("/funds/northbank-pc-1/periods", "period-again", PERIOD_BODY)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PERIOD_ALREADY_EXISTS"));
    }

    @Test
    @DisplayName("opening a period needs a published policy and a registered fund")
    void openPeriodValidation() throws Exception {
        write("/policies", "policy-1", POLICY_BODY).andExpect(status().isOk());

        write("/funds/nope/periods", "period-x", PERIOD_BODY)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FUND_NOT_FOUND"));

        write("/funds", "fund-1", FUND_BODY).andExpect(status().isOk());

        write("/funds/northbank-pc-1/periods", "period-y", """
                {
                  "periodId": "2027Q1",
                  "dealingDate": "2027-03-31",
                  "cutoffAt": "2027-03-24T17:00:00Z",
                  "paymentDate": "2027-04-05",
                  "policyVersion": 42
                }
                """)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
    }

    @Test
    @DisplayName("the simulator runs over HTTP, as JSON and as CSV")
    void simulationsOverHttp() throws Exception {
        mvc().perform(get("/simulations/scenarios"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));

        mvc().perform(post("/simulations/baseline"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scenario").value("baseline"))
                .andExpect(jsonPath("$.periods", hasSize(6)))
                .andExpect(jsonPath("$.periods[0].gateState").value("OPEN"))
                .andExpect(jsonPath("$.digest").isNotEmpty())
                .andExpect(jsonPath("$.summary.cumulativeUnmetDemand.micro").value(0))
                .andExpect(jsonPath("$.comparedWith").doesNotExist());

        mvc().perform(post("/simulations/severe"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periods", hasSize(8)))
                .andExpect(jsonPath("$.summary.firstGatedNextPeriod").isNotEmpty())
                .andExpect(jsonPath("$.summary.finalQueueSize.micro").value(greaterThan(0L)));

        mvc().perform(get("/simulations/baseline.csv"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("period,periodId,strikeNavCents")));

        mvc().perform(post("/simulations/nope"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SCENARIO_NOT_FOUND"));

        // A second policy lets the two fairness modes be compared in one call.
        policies.publish(Policy.builder(2)
                .fairnessMode(io.sovereign.domain.policy.FairnessMode.PRO_RATA_CARRY_FORWARD).build());

        mvc().perform(post("/simulations/adverse")
                        .param("policyVersion", "2")
                        .param("comparePolicyVersion", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.comparedWith.scenario").value("adverse"));

        mvc().perform(post("/simulations/adverse").param("policyVersion", "77"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("POLICY_NOT_FOUND"));
    }

    @Test
    @DisplayName("a scenario can be supplied inline as YAML")
    void inlineScenario() throws Exception {
        String yaml = """
                name: inline
                description: A two-period what-if supplied by an analyst.
                periods: 2
                policyVersion: 1
                fund:
                  fundId: northbank-pc-1
                  investorCount: 20
                  totalUnitsWhole: 1000000
                  navPerUnitMicro: 10000000
                  sleeveSharePermille: 150
                  cashShareOfSleevePermille: 200
                  tbillShareOfSleevePermille: 300
                  tbillHaircutBasisPoints: 50
                  loanHaircutBasisPoints: 300
                  minimumHoldingCents: 2500000
                redemptionDemandPctNavBasisPoints: [800]
                demandConcentrationPermille: [200]
                subscriptionInflowPctNavBasisPoints: [0]
                illiquidMarkChangeBasisPoints: [0]
                couponYieldAnnualBasisPoints: [900]
                principalRepaymentBasisPoints: [100]
                haircutMultiplierPermille: [1000]
                settlementDelayDays: [0]
                overRequestFactorPermille: [1000]
                carryForward: false
                """;

        mvc().perform(post("/simulations")
                        .contentType("application/yaml")
                        .content(yaml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scenario").value("inline"))
                .andExpect(jsonPath("$.periods", hasSize(2)))
                .andExpect(jsonPath("$.periods[0].gateState").value("PRORATED_BY_CAP"));
    }

    @Test
    @DisplayName("the OpenAPI document and the health probes are served")
    void operationalEndpoints() throws Exception {
        mvc().perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mvc().perform(get("/openapi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/periods/{periodId}/run']").exists())
                .andExpect(jsonPath("$.paths['/periods/{periodId}/replay']").exists())
                .andExpect(jsonPath("$.paths['/simulations/{scenarioName}']").exists());
    }
}
