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
        boolean noOp) {

    public RunOutcome {
        stepsExecuted = List.copyOf(stepsExecuted);
    }

    public static RunOutcome noOp(String periodId, PeriodState state, String reason) {
        return new RunOutcome(periodId, state, state, List.of(), reason, true);
    }

    public boolean advanced() {
        return stateAfter != stateBefore;
    }
}
