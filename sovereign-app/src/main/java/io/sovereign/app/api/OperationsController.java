package io.sovereign.app.api;

import io.sovereign.app.command.RailCallbackCommands;
import io.sovereign.app.recon.ReconciliationBreak;
import io.sovereign.app.recon.ReconciliationService;
import io.sovereign.app.ta.SimulatedTransferAgent;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.recon.CheckResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The operational endpoints: payment rail callbacks, transfer agent position files, and the
 * reconciliation read model.
 */
@RestController
public class OperationsController {

    private final RailCallbackCommands rail;
    private final SimulatedTransferAgent transferAgent;
    private final ReconciliationService reconciliation;
    private final Idempotent idempotent;

    public OperationsController(RailCallbackCommands rail, SimulatedTransferAgent transferAgent,
                                ReconciliationService reconciliation, Idempotent idempotent) {
        this.rail = rail;
        this.transferAgent = transferAgent;
        this.reconciliation = reconciliation;
        this.idempotent = idempotent;
    }

    /**
     * A settlement or failure callback from the payment rail.
     *
     * <p>Deliberately not wrapped in the idempotency helper. The rail is an external system that
     * will send the same confirmation twice without asking permission, and the protection against
     * that lives in the state machine and the conditional update, not in a header the rail does
     * not send (T16).
     */
    @PostMapping("/rail/callbacks")
    public CallbackView callback(@Valid @RequestBody ApiDtos.RailCallbackRequest request) {
        RailCallbackCommands.CallbackOutcome outcome = switch (request.outcome().toUpperCase()) {
            case "SETTLED" -> rail.settled(request.instructionId());
            case "FAILED" -> rail.failed(request.instructionId(),
                    request.reason() == null ? "rail reported a failure" : request.reason());
            case "RETRY" -> rail.retry(request.instructionId());
            default -> throw new SovereignException(SovereignProblem.INVALID_REQUEST,
                    "outcome must be SETTLED, FAILED or RETRY, was " + request.outcome());
        };

        return new CallbackView(outcome.instructionId(), outcome.status().name(),
                outcome.applied(), outcome.note());
    }

    /** Receives a transfer agent position file for a dealing date. */
    @PostMapping("/ta/position-files")
    public PositionFileView uploadPositionFile(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.TaPositionFileRequest request) {

        return idempotent.execute(idempotencyKey, "POST /ta/position-files", request,
                PositionFileView.class, () -> {
                    Map<String, Units> positions = new LinkedHashMap<>();
                    if (request.positions() != null) {
                        request.positions().forEach(position ->
                                positions.put(position.investorId(), Units.ofMicro(position.unitsMicro())));
                    }
                    transferAgent.uploadPositionFile(request.fundId(), request.asOf(), positions);
                    return new PositionFileView(request.fundId(), request.asOf().toString(),
                            positions.size());
                }).body();
    }

    @GetMapping("/reconciliations/{periodId}")
    public ApiDtos.ReconciliationView reconciliation(@PathVariable String periodId) {
        List<CheckResult> checks = reconciliation.checksFor(periodId);
        List<ReconciliationBreak> breaks = reconciliation.breaksFor(periodId);

        return new ApiDtos.ReconciliationView(
                periodId,
                !checks.isEmpty() && checks.stream().allMatch(CheckResult::passed),
                checks.stream().map(ApiDtos.CheckView::of).toList(),
                breaks.stream().map(OperationsController::toView).toList());
    }

    /** Re-runs every check for a period without closing it, for an operator investigating. */
    @PostMapping("/reconciliations/{periodId}")
    public ApiDtos.ReconciliationView runReconciliation(@PathVariable String periodId) {
        List<CheckResult> checks = reconciliation.runAll(periodId);
        return new ApiDtos.ReconciliationView(
                periodId,
                checks.stream().allMatch(CheckResult::passed),
                checks.stream().map(ApiDtos.CheckView::of).toList(),
                reconciliation.breaksFor(periodId).stream().map(OperationsController::toView).toList());
    }

    private static ApiDtos.BreakView toView(ReconciliationBreak raised) {
        return new ApiDtos.BreakView(
                raised.breakId(), raised.type().name(), raised.source(),
                raised.investorId().orElse(null), raised.reference().orElse(null),
                raised.internalValue(), raised.externalValue(), raised.difference(),
                raised.status().name(), raised.firstSeenDate(), raised.ageDays());
    }

    public record CallbackView(String instructionId, String status, boolean applied, String note) {
    }

    public record PositionFileView(String fundId, String asOf, int positions) {
    }
}
