package io.sovereign.app.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.sovereign.app.projection.IdempotencyStore;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

/**
 * Wraps a write command in the idempotency contract of §6.
 *
 * <p>A helper rather than an aspect, because the behaviour on a conflict is part of the endpoint's
 * contract and ought to be visible in the controller that has it. Every write path calls
 * {@link #execute} explicitly, which also means a missing {@code Idempotency-Key} fails loudly
 * instead of silently skipping the protection.
 */
@Component
public class Idempotent {

    private final IdempotencyStore store;
    private final ObjectMapper mapper;

    public Idempotent(IdempotencyStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    /** What an idempotent call produced, and whether this call was the one that produced it. */
    public record Result<T>(T body, boolean replayed) {
    }

    /**
     * @param idempotencyKey the caller's key; required
     * @param endpoint       a stable name for the endpoint, so the same key on two endpoints does
     *                       not collide
     * @param requestBody    the request, hashed to tell a repeat from a reuse
     * @param command        the work to do when the key is new
     */
    @Transactional
    public <T> Result<T> execute(String idempotencyKey, String endpoint, Object requestBody,
                                 Class<T> responseType, Supplier<T> command) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new SovereignException(SovereignProblem.IDEMPOTENCY_KEY_REQUIRED,
                    "the Idempotency-Key header is required on write calls");
        }

        String canonicalRequest = write(requestBody);
        IdempotencyStore.Verdict verdict = store.check(idempotencyKey, endpoint, canonicalRequest);

        return switch (verdict) {
            case IdempotencyStore.Verdict.Replay replay ->
                    new Result<>(read(replay.responseBody(), responseType), true);

            case IdempotencyStore.Verdict.Conflict conflict ->
                    throw new SovereignException(SovereignProblem.IDEMPOTENCY_CONFLICT,
                            "idempotency key " + idempotencyKey
                                    + " was already used with a different request body")
                            .with("idempotencyKey", idempotencyKey)
                            .with("storedRequestHash", conflict.storedHash())
                            .with("incomingRequestHash", conflict.incomingHash());

            case IdempotencyStore.Verdict.Proceed proceed -> {
                T response = command.get();
                store.record(idempotencyKey, endpoint, proceed.requestHash(), 200, write(response));
                yield new Result<>(response, false);
            }
        };
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("could not serialise the request body", e);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("a stored idempotent response could not be read back", e);
        }
    }
}
