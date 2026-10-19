package io.sovereign.app.config;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Throws after a named step, so restart recovery can be proved rather than asserted (T10).
 *
 * <p>Active only in the {@code test} profile. The claim this exists to support is that re-invoking
 * {@code run} after a crash produces the same events, which the idempotency keys then collapse to
 * one — and that claim is worth nothing unless something actually crashes mid-period.
 */
@Component
@Profile("test")
public class FaultInjector {

    /** The steps a fault can be armed against; names match the orchestrator's own step names. */
    public static final String AFTER_ALLOCATION = "AllocationComputed";
    public static final String AFTER_FUNDING_PROPOSED = "FundingTradeProposed";
    public static final String AFTER_PAYMENT_INSTRUCTED = "PaymentInstructed";
    public static final String AFTER_RECONCILIATION = "ReconciliationRun";

    private final Set<String> armed = ConcurrentHashMap.newKeySet();
    private final Set<String> fired = ConcurrentHashMap.newKeySet();

    /** Arms a one-shot fault: the next time this step completes, the command aborts. */
    public void armAfter(String step) {
        armed.add(step);
    }

    /**
     * Called by the orchestrator after each step. Throws once if armed, then disarms, so the
     * retry gets through and the test can compare its digest with an uninterrupted run.
     */
    public void checkpoint(String step) {
        if (armed.remove(step)) {
            fired.add(step);
            throw new InjectedFault(step);
        }
    }

    public boolean hasFired(String step) {
        return fired.contains(step);
    }

    public void reset() {
        armed.clear();
        fired.clear();
    }

    /** The deliberate crash. Never caught by the orchestrator; it propagates and rolls back. */
    public static class InjectedFault extends RuntimeException {
        public InjectedFault(String step) {
            super("fault injected after step " + step);
        }
    }
}
