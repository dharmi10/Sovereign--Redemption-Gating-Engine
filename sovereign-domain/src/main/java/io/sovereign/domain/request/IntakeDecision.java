package io.sovereign.domain.request;

import java.util.Optional;

/**
 * The outcome of validating one request at intake: accepted, or rejected with a stable reason
 * code. A sealed interface rather than a nullable reason, so a caller cannot forget a branch.
 */
public sealed interface IntakeDecision {

    /** The request the decision is about, whichever way it went. */
    RedemptionRequest request();

    record Accepted(RedemptionRequest request) implements IntakeDecision {
    }

    record Rejected(RedemptionRequest request, RejectReason reason) implements IntakeDecision {
    }

    static IntakeDecision accept(RedemptionRequest request) {
        return new Accepted(request);
    }

    static IntakeDecision reject(RedemptionRequest request, RejectReason reason) {
        return new Rejected(request, reason);
    }

    default boolean isAccepted() {
        return this instanceof Accepted;
    }

    default Optional<RejectReason> rejectReason() {
        return this instanceof Rejected rejected ? Optional.of(rejected.reason()) : Optional.empty();
    }
}
