package io.sovereign.app.rail;

import io.sovereign.domain.money.Money;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-process payment rail. Deduplicates on the instruction id and can be configured to fail a
 * given instruction a set number of times before succeeding, which is what T09 needs.
 *
 * <p>This is a production bean, not a test double. Sovereign has no real bank integration by
 * design (ADR 0010), so the simulator is the rail; the interface is what a real one would
 * eventually implement.
 */
@Component
public class SimulatedPaymentRail implements PaymentRail {

    private final Map<String, Money> submitted = new ConcurrentHashMap<>();
    private final Map<String, Money> settled = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> failuresRemaining = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> submissionCounts = new ConcurrentHashMap<>();

    @Override
    public Acknowledgement submit(String instructionId, String investorId, Money amount) {
        submissionCounts.computeIfAbsent(instructionId, key -> new AtomicInteger()).incrementAndGet();

        AtomicInteger failures = failuresRemaining.get(instructionId);
        if (failures != null && failures.get() > 0) {
            failures.decrementAndGet();
            return Acknowledgement.REJECTED;
        }

        Money existing = submitted.putIfAbsent(instructionId, amount);
        if (existing != null) {
            // A real rail answers a repeated end-to-end reference this way rather than paying
            // again. Sovereign's deterministic ids are what make this branch reachable.
            return Acknowledgement.DUPLICATE;
        }
        return Acknowledgement.ACCEPTED;
    }

    @Override
    public boolean knows(String instructionId) {
        return submitted.containsKey(instructionId);
    }

    @Override
    public Money settledAmount(String instructionId) {
        return settled.getOrDefault(instructionId, Money.ZERO);
    }

    /** The rail confirms settlement. Called by the callback endpoint. */
    public void confirmSettled(String instructionId) {
        Money amount = submitted.get(instructionId);
        if (amount != null) {
            settled.putIfAbsent(instructionId, amount);
        }
    }

    /** Arranges for the next {@code count} submissions of this instruction to be rejected. */
    public void failNextTimes(String instructionId, int count) {
        failuresRemaining.put(instructionId, new AtomicInteger(count));
    }

    /** How many times an instruction has been presented, which proves a retry reused its id. */
    public int submissionCount(String instructionId) {
        AtomicInteger count = submissionCounts.get(instructionId);
        return count == null ? 0 : count.get();
    }

    /** Clears all state; used between scenarios. */
    public void reset() {
        submitted.clear();
        settled.clear();
        failuresRemaining.clear();
        submissionCounts.clear();
    }
}
