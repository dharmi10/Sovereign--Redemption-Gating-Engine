package io.sovereign.app.command;

import io.sovereign.domain.period.PeriodState;

import java.util.List;

/**
 * What one invocation of {@code run} did.
 *
 * <p>{@code run} is resumable, so the interesting part of its answer is not the final state but
 * which steps this call executed and why it stopped. "Stayed in FUNDING because a loan sale has
 * not settled" is an operational answer; "FUNDING" on its own is not.
 */
public record RunOutcome(
        String periodId,
        PeriodState stateBefore,
        PeriodState stateAfter,
        List<String> stepsExecuted,
        String stoppedBecause,
        boolean noOp,
        List<String> failedChecks) {

    public RunOutcome {
        stepsExecuted = List.copyOf(stepsExecuted);
        failedChecks = List.copyOf(failedChecks);
    }

    public RunOutcome(String periodId, PeriodState stateBefore, PeriodState stateAfter,
                      List<String> stepsExecuted, String stoppedBecause, boolean noOp) {
        this(periodId, stateBefore, stateAfter, stepsExecuted, stoppedBecause, noOp, List.of());
    }

    public static RunOutcome noOp(String periodId, PeriodState state, String reason) {
        return new RunOutcome(periodId, state, state, List.of(), reason, true, List.of());
    }

    /**
     * True when the period reached settling but a reconciliation check refused the close. The
     * checks and any breaks they raised are committed; this is what the HTTP layer turns into
     * {@code RECONCILIATION_FAILED}.
     */
    public boolean reconciliationFailed() {
        return !failedChecks.isEmpty();
    }

    public boolean advanced() {
        return stateAfter != stateBefore;
    }
}
