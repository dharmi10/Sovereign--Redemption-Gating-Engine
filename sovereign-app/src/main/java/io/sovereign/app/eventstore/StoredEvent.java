package io.sovereign.app.eventstore;

import java.time.Instant;

/**
 * An event as it sits in the store.
 *
 * <p>{@code recordedAt} is metadata: it is never read by the engine and never enters a digest, so
 * the same period replayed on a different day still produces the same two hashes.
 */
public record StoredEvent(
        long seq,
        String streamId,
        int streamVersion,
        EventType type,
        String payload,
        int policyVersion,
        String causationId,
        String idempotencyKey,
        Instant recordedAt) {
}
