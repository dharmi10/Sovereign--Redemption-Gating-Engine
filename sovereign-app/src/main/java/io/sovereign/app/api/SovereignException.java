package io.sovereign.app.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An expected, named failure. Carries a {@link SovereignProblem} code and any extra fields worth
 * putting on the problem document, such as the digest that stopped matching.
 */
public class SovereignException extends RuntimeException {

    private final SovereignProblem problem;
    private final transient Map<String, Object> details = new LinkedHashMap<>();

    public SovereignException(SovereignProblem problem) {
        super(problem.title());
        this.problem = problem;
    }

    public SovereignException(SovereignProblem problem, String detail) {
        super(detail);
        this.problem = problem;
    }

    public SovereignProblem problem() {
        return problem;
    }

    public SovereignException with(String key, Object value) {
        details.put(key, value);
        return this;
    }

    public Map<String, Object> details() {
        return Map.copyOf(details);
    }
}
