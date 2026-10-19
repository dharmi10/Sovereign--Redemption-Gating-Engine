package io.sovereign.app.eventstore;

/**
 * Another writer appended to this stream first. The losing command retries from the new version;
 * because every engine-generated id is deterministic, the retry produces the same events, so a
 * retry is safe rather than merely tolerable.
 */
public class ConcurrentAppendException extends RuntimeException {

    private final String streamId;
    private final int attemptedVersion;

    public ConcurrentAppendException(String streamId, int attemptedVersion, Throwable cause) {
        super("stream " + streamId + " already has a version " + attemptedVersion
                + "; another writer got there first", cause);
        this.streamId = streamId;
        this.attemptedVersion = attemptedVersion;
    }

    public String streamId() {
        return streamId;
    }

    public int attemptedVersion() {
        return attemptedVersion;
    }
}
