package io.sovereign.app.eventstore;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The only class in Sovereign that issues SQL against {@code events}, which an ArchUnit rule
 * enforces.
 *
 * <p>Appends are optimistically concurrent: a command reads a stream's current version, builds its
 * events, and appends them at {@code expectedVersion + 1}. A concurrent writer loses the
 * {@code (stream_id, stream_version)} unique constraint and retries, which is the whole
 * concurrency control — there is no lock to forget to take.
 *
 * <p>Every append is expected to run inside the caller's transaction, alongside the projection
 * update it belongs with, so there is no window in which events exist but projections do not.
 */
@Repository
public class EventStore {

    private final JdbcClient jdbc;

    public EventStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Appends events to one stream.
     *
     * @param expectedVersion the version the caller believes the stream is at; -1 means "whatever
     *                        it is", for appends that genuinely do not care
     * @return the events as stored, with their sequence numbers
     * @throws ConcurrentAppendException when another writer moved the stream first
     */
    public List<StoredEvent> append(String streamId, int expectedVersion, List<NewEvent> events) {
        if (events.isEmpty()) {
            return List.of();
        }
        int version = expectedVersion >= 0 ? expectedVersion : currentVersion(streamId);
        List<StoredEvent> stored = new ArrayList<>(events.size());

        for (NewEvent event : events) {
            if (!event.streamId().equals(streamId)) {
                throw new IllegalArgumentException(
                        "event for stream " + event.streamId() + " appended to " + streamId);
            }
            // An event already in the store under this key is the signature of a replayed step
            // after a crash. Collapsing to the existing row is exactly what makes `run` resumable.
            Optional<StoredEvent> existing = findByIdempotencyKey(event.idempotencyKey());
            if (existing.isPresent()) {
                stored.add(existing.get());
                continue;
            }
            version++;
            stored.add(insert(event, version));
        }
        return List.copyOf(stored);
    }

    /** Appends without a version expectation, for streams only one command ever writes. */
    public List<StoredEvent> append(String streamId, List<NewEvent> events) {
        return append(streamId, -1, events);
    }

    private StoredEvent insert(NewEvent event, int version) {
        try {
            Long seq = jdbc.sql("""
                            insert into events (
                                stream_id, stream_version, event_type, payload,
                                policy_version, causation_id, idempotency_key)
                            values (?, ?, ?, ?::jsonb, ?, ?, ?)
                            returning seq
                            """)
                    .params(event.streamId(), version, event.type().name(), event.payload(),
                            event.policyVersion(), event.causationId(), event.idempotencyKey())
                    .query(Long.class)
                    .single();

            return new StoredEvent(seq, event.streamId(), version, event.type(), event.payload(),
                    event.policyVersion(), event.causationId(), event.idempotencyKey(), Instant.now());
        } catch (DuplicateKeyException e) {
            // Either another writer took this stream version, or this exact event raced in on
            // another thread. The second is benign; the first the caller must retry.
            Optional<StoredEvent> raced = findByIdempotencyKey(event.idempotencyKey());
            if (raced.isPresent()) {
                return raced.get();
            }
            throw new ConcurrentAppendException(event.streamId(), version, e);
        }
    }

    /** Zero when the stream has no events yet. */
    public int currentVersion(String streamId) {
        return jdbc.sql("select coalesce(max(stream_version), 0) from events where stream_id = ?")
                .param(streamId)
                .query(Integer.class)
                .single();
    }

    /** One stream's events, in version order: the input to every fold. */
    public List<StoredEvent> readStream(String streamId) {
        return jdbc.sql(SELECT_COLUMNS + " where stream_id = ? order by stream_version")
                .param(streamId)
                .query(EventStore::mapRow)
                .list();
    }

    /** Every event of one type across all streams, in sequence order. */
    public List<StoredEvent> readByType(EventType type) {
        return jdbc.sql(SELECT_COLUMNS + " where event_type = ? order by seq")
                .param(type.name())
                .query(EventStore::mapRow)
                .list();
    }

    /** The whole log in sequence order, which the projection rebuild folds over. */
    public List<StoredEvent> readAll() {
        return jdbc.sql(SELECT_COLUMNS + " order by seq")
                .query(EventStore::mapRow)
                .list();
    }

    /** The sequence range an aggregate occupies, recorded on the run record of §7. */
    public Optional<long[]> sequenceRange(String streamId) {
        List<long[]> range = jdbc.sql("select min(seq), max(seq) from events where stream_id = ?")
                .param(streamId)
                .query((rs, rowNum) -> new long[]{rs.getLong(1), rs.getLong(2)})
                .list();
        if (range.isEmpty() || range.get(0)[1] == 0L) {
            return Optional.empty();
        }
        return Optional.of(range.get(0));
    }

    public Optional<StoredEvent> findByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return jdbc.sql(SELECT_COLUMNS + " where idempotency_key = ?")
                .param(idempotencyKey)
                .query(EventStore::mapRow)
                .optional();
    }

    public boolean hasEvent(String streamId, EventType type) {
        return jdbc.sql("select count(*) from events where stream_id = ? and event_type = ?")
                .params(streamId, type.name())
                .query(Integer.class)
                .single() > 0;
    }

    public long count() {
        return jdbc.sql("select count(*) from events").query(Long.class).single();
    }

    private static final String SELECT_COLUMNS = """
            select seq, stream_id, stream_version, event_type, payload::text as payload,
                   policy_version, causation_id, idempotency_key, recorded_at
            from events
            """;

    private static StoredEvent mapRow(java.sql.ResultSet rs, int rowNum) throws SQLException {
        return new StoredEvent(
                rs.getLong("seq"),
                rs.getString("stream_id"),
                rs.getInt("stream_version"),
                EventType.valueOf(rs.getString("event_type")),
                rs.getString("payload"),
                rs.getInt("policy_version"),
                rs.getString("causation_id"),
                rs.getString("idempotency_key"),
                rs.getTimestamp("recorded_at").toInstant());
    }
}
