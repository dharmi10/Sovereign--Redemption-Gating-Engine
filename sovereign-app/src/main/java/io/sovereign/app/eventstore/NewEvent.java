package io.sovereign.app.eventstore;

import io.sovereign.domain.digest.CanonicalJson;

/**
 * An event on its way into the store.
 *
 * @param streamId       {@code period:2026Q4}, {@code request:<id>}, {@code fund:<id>}
 * @param type           the event name
 * @param payload        canonical JSON, built by the domain's own writer so a library upgrade
 *                       cannot change what is stored or hashed
 * @param policyVersion  the policy the causing command was pinned to
 * @param causationId    the command that caused this event
 * @param idempotencyKey unique per event; a second append of the same key is collapsed to one
 */
public record NewEvent(
        String streamId,
        EventType type,
        String payload,
        int policyVersion,
        String causationId,
        String idempotencyKey) {

    public NewEvent {
        if (streamId == null || streamId.isBlank()) {
            throw new IllegalArgumentException("every event needs a stream id");
        }
        if (payload == null || payload.isBlank()) {
            throw new IllegalArgumentException("every event needs a payload");
        }
    }

    public static String periodStream(String periodId) {
        return "period:" + periodId;
    }

    public static String requestStream(String requestId) {
        return "request:" + requestId;
    }

    public static String fundStream(String fundId) {
        return "fund:" + fundId;
    }

    public static String policyStream(int version) {
        return "policy:" + version;
    }

    /** A builder-free convenience for the common case of one event in one stream. */
    public static NewEvent of(String streamId, EventType type, CanonicalJson.Obj payload,
                              int policyVersion, String causationId) {
        return new NewEvent(streamId, type, payload.render(), policyVersion, causationId,
                streamId + "|" + type.name() + "|" + causationId);
    }

    /** The same, with the caller choosing the idempotency key explicitly. */
    public static NewEvent keyed(String streamId, EventType type, CanonicalJson.Obj payload,
                                 int policyVersion, String causationId, String idempotencyKey) {
        return new NewEvent(streamId, type, payload.render(), policyVersion, causationId, idempotencyKey);
    }
}
