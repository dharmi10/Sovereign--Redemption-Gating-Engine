package io.sovereign.app.api;

import io.sovereign.app.command.PeriodCommands;
import io.sovereign.app.command.PeriodRunner;
import io.sovereign.app.command.RequestCommands;
import io.sovereign.app.command.RunOutcome;
import io.sovereign.app.query.PeriodQueryService;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.period.ReplayOutcome;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;

/**
 * The dealing-period endpoints: the request window, the NAV strike, the resumable run, and the
 * read side — result, statements, dilution, replay and counterfactual.
 */
@RestController
@RequestMapping("/periods")
public class PeriodController {

    private final PeriodCommands commands;
    private final PeriodRunner runner;
    private final RequestCommands requests;
    private final PeriodQueryService queries;
    private final Idempotent idempotent;

    public PeriodController(PeriodCommands commands, PeriodRunner runner, RequestCommands requests,
                            PeriodQueryService queries, Idempotent idempotent) {
        this.commands = commands;
        this.runner = runner;
        this.requests = requests;
        this.queries = queries;
        this.idempotent = idempotent;
    }

    @GetMapping("/{periodId}")
    public FundController.PeriodView read(@PathVariable String periodId) {
        return FundController.PeriodView.of(commands.require(periodId));
    }

    /** Submits a redemption or a subscription against this period. */
    @PostMapping("/{periodId}/requests")
    public ApiDtos.SubmitRequestView submit(
            @PathVariable String periodId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.SubmitRequestBody body) {

        return idempotent.execute(idempotencyKey, "POST /periods/" + periodId + "/requests", body,
                ApiDtos.SubmitRequestView.class, () -> submitNow(periodId, idempotencyKey, body)).body();
    }

    private ApiDtos.SubmitRequestView submitNow(String periodId, String idempotencyKey,
                                                ApiDtos.SubmitRequestBody body) {
        Instant receivedAt = body.receivedAt() == null ? Instant.now() : body.receivedAt();

        if ("SUBSCRIPTION".equalsIgnoreCase(body.type())) {
            if (body.cashCents() == null) {
                throw new SovereignException(SovereignProblem.INVALID_REQUEST,
                        "a subscription needs cashCents");
            }
            var subscription = requests.submitSubscription(periodId, idempotencyKey,
                    body.investorId(), Money.ofCents(body.cashCents()));
            return new ApiDtos.SubmitRequestView(subscription.requestId(), periodId,
                    "CASH_RECEIVED", null, ApiDtos.UnitsView.of(Units.ZERO), false);
        }

        if (body.unitsMicro() == null) {
            throw new SovereignException(SovereignProblem.INVALID_REQUEST,
                    "a redemption needs unitsMicro");
        }
        if (body.unitsMicro() <= 0) {
            throw new SovereignException(SovereignProblem.NON_POSITIVE_UNITS,
                    "a redemption must request more than zero units");
        }

        RequestCommands.RedemptionOutcome outcome = requests.submitRedemption(
                periodId, idempotencyKey, body.investorId(), Units.ofMicro(body.unitsMicro()), receivedAt);

        return new ApiDtos.SubmitRequestView(
                outcome.requestId(),
                outcome.periodId(),
                outcome.status().name(),
                outcome.rejectReason().map(Enum::name).orElse(null),
                ApiDtos.UnitsView.of(outcome.requestedUnits()),
                outcome.rolledToNextPeriod());
    }

    @PostMapping("/{periodId}/cutoff")
    public FundController.PeriodView cutoff(
            @PathVariable String periodId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        return idempotent.execute(idempotencyKey, "POST /periods/" + periodId + "/cutoff",
                periodId, FundController.PeriodView.class,
                () -> FundController.PeriodView.of(commands.cutoff(periodId))).body();
    }

    @PostMapping("/{periodId}/nav")
    public FundController.PeriodView strikeNav(
            @PathVariable String periodId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.StrikeNavRequest body) {

        return idempotent.execute(idempotencyKey, "POST /periods/" + periodId + "/nav", body,
                FundController.PeriodView.class,
                () -> FundController.PeriodView.of(commands.strikeNav(periodId,
                        Money.ofCents(body.strikeNavCents()),
                        NavPerUnit.ofMicro(body.navPerUnitMicro())))).body();
    }

    /**
     * Runs or resumes the period. Idempotent by construction rather than by key: it reads the
     * period's state and executes only the step that state calls for.
     *
     * @param asOf the business date settlement is evaluated against; defaults to the payment date,
     *             never to the system clock, so a run is reproducible
     */
    @PostMapping("/{periodId}/run")
    public ApiDtos.RunView run(
            @PathVariable String periodId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {

        LocalDate effectiveAsOf = asOf != null ? asOf : commands.require(periodId).paymentDate();
        RunOutcome outcome = runner.run(periodId, effectiveAsOf);

        // The runner's transaction has committed by now, so the failed checks and any breaks they
        // raised are durable. Throwing here, outside that boundary, turns the outcome into the
        // stable error code without discarding the evidence that explains it.
        if (outcome.reconciliationFailed()) {
            throw new SovereignException(SovereignProblem.RECONCILIATION_FAILED,
                    "period " + periodId + " cannot close: " + outcome.stoppedBecause())
                    .with("periodId", periodId)
                    .with("failedChecks", outcome.failedChecks())
                    .with("state", outcome.stateAfter().name());
        }

        return new ApiDtos.RunView(outcome.periodId(), outcome.stateBefore().name(),
                outcome.stateAfter().name(), outcome.stepsExecuted(), outcome.stoppedBecause(),
                outcome.noOp());
    }

    @GetMapping("/{periodId}/result")
    public ApiDtos.PeriodResultView result(@PathVariable String periodId) {
        return ApiDtos.PeriodResultView.of(queries.result(periodId));
    }

    @GetMapping("/{periodId}/statements/{investorId}")
    public ApiDtos.StatementView statement(@PathVariable String periodId,
                                           @PathVariable String investorId) {
        return ApiDtos.StatementView.of(queries.statement(periodId, investorId));
    }

    @GetMapping("/{periodId}/dilution")
    public ApiDtos.DilutionView dilution(@PathVariable String periodId) {
        return ApiDtos.DilutionView.of(queries.dilution(periodId));
    }

    /**
     * Replays the period, or — with {@code policyVersion} — re-runs the same recorded inputs under
     * a different policy and diffs the two. Neither writes anything.
     */
    @PostMapping("/{periodId}/replay")
    public Object replay(@PathVariable String periodId,
                         @RequestParam(required = false) Integer policyVersion) {

        if (policyVersion != null) {
            return ApiDtos.CounterfactualView.of(queries.counterfactual(periodId, policyVersion));
        }
        ReplayOutcome outcome = queries.replay(periodId);
        return new ApiDtos.ReplayView(outcome.verdict(), outcome.expectedInputDigest(),
                outcome.actualInputDigest(), outcome.expectedResultDigest(),
                outcome.actualResultDigest(), outcome.differences());
    }
}
