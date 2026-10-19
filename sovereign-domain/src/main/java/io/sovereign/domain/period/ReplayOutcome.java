package io.sovereign.domain.period;

import java.util.List;
import java.util.Optional;

/**
 * The result of replaying a closed period from its recorded inputs: either both digests match the
 * stored ones, or the first field that differs is named.
 *
 * <p>Naming the first differing field rather than dumping both canonical documents is deliberate.
 * An auditor asking "does this replay?" wants a yes, or one specific discrepancy to chase.
 */
public record ReplayOutcome(
        boolean match,
        String expectedInputDigest,
        String actualInputDigest,
        String expectedResultDigest,
        String actualResultDigest,
        Optional<String> firstDifference,
        List<String> differences) {

    public ReplayOutcome {
        differences = List.copyOf(differences);
    }

    public static ReplayOutcome matched(String inputDigest, String resultDigest) {
        return new ReplayOutcome(true, inputDigest, inputDigest, resultDigest, resultDigest,
                Optional.empty(), List.of());
    }

    public String verdict() {
        return match ? "MATCH" : "MISMATCH";
    }
}
