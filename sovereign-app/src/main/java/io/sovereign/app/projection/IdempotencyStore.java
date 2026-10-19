package io.sovereign.app.projection;

import io.sovereign.domain.digest.Digest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Implements the three-way idempotency contract of §6: the same key with the same payload returns
 * the original result, the same key with a different payload is a conflict, and a new key runs the
 * command.
 *
 * <p>Storing the request hash is what makes the middle case possible. Without it, a client that
 * reused a key by mistake would silently receive someone else's answer, which is a far worse
 * failure than a 409.
 */
@Repository
public class IdempotencyStore {

    private final JdbcClient jdbc;

    public IdempotencyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What a caller should do with an incoming command. */
    public sealed interface Verdict {

        /** No record of this key: run the command. */
        record Proceed(String requestHash) implements Verdict {
        }

        /** Seen before with the same payload: return this response unchanged. */
        record Replay(int statusCode, String responseBody) implements Verdict {
        }

        /** Seen before with a different payload. */
        record Conflict(String storedHash, String incomingHash) implements Verdict {
        }
    }

    public Verdict check(String idempotencyKey, String endpoint, String requestBody) {
        String incomingHash = Digest.sha256(endpoint + "|" + requestBody);

        Optional<Record> existing = find(idempotencyKey);
        if (existing.isEmpty()) {
            return new Verdict.Proceed(incomingHash);
        }
        Record record = existing.get();
        if (!record.requestHash().equals(incomingHash)) {
            return new Verdict.Conflict(record.requestHash(), incomingHash);
        }
        return new Verdict.Replay(record.statusCode(), record.responseBody());
    }

    /**
     * Records the outcome of a command against its key. Runs inside the command's transaction, so
     * a command that failed leaves no record and can be retried.
     */
    public void record(String idempotencyKey, String endpoint, String requestHash,
                       int statusCode, String responseBody) {
        try {
            jdbc.sql("""
                            insert into idempotency_records (
                                idempotency_key, endpoint, request_hash, status_code, response_body)
                            values (?, ?, ?, ?, ?::jsonb)
                            on conflict (idempotency_key) do nothing
                            """)
                    .params(idempotencyKey, endpoint, requestHash, statusCode, responseBody)
                    .update();
        } catch (DuplicateKeyException e) {
            // Another thread recorded the same outcome first; the stored row is equivalent.
        }
    }

    private Optional<Record> find(String idempotencyKey) {
        return jdbc.sql("""
                        select idempotency_key, endpoint, request_hash, status_code, response_body::text
                        from idempotency_records where idempotency_key = ?
                        """)
                .param(idempotencyKey)
                .query((rs, rowNum) -> new Record(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5)))
                .optional();
    }

    private record Record(String key, String endpoint, String requestHash, int statusCode, String responseBody) {
    }
}
