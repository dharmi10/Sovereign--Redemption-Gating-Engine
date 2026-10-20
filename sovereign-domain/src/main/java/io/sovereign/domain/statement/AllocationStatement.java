package io.sovereign.domain.statement;

import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;

import java.util.List;

/**
 * What one investor needs to know about one period: the structured numbers, and a plain-English
 * explanation of why they received what they received.
 *
 * <p>This is the wealth-channel artefact. An advisor has to explain to a client why they got 62% of
 * what they asked for, and "the fund was oversubscribed" is not an answer a client accepts. The
 * narrative is produced by a deterministic template from these fields — never by a language model —
 * so the same period always yields the same words, and every number in the sentence is one an
 * auditor can trace to the period result.
 */
public record AllocationStatement(
        String periodId,
        String investorId,
        NavPerUnit navPerUnit,
        Units requestedUnits,
        Units allocatedUnits,
        Money payout,
        Money levy,
        Money netPayout,
        Units remainderUnits,
        RemainderDisposition disposition,
        Units demandUnits,
        Units capacityUnits,
        Rate capRate,
        Rate fillFraction,
        io.sovereign.domain.gate.GateState gateState,
        Units closingHolding,
        Money closingHoldingValue,
        boolean compulsoryCandidate,
        List<String> notes) {

    public AllocationStatement {
        notes = List.copyOf(notes);
    }

    /** The rendered explanation. See {@link StatementRenderer} for the template. */
    public String narrative() {
        return StatementRenderer.render(this);
    }
}
