package io.sovereign.app.api;

import org.springframework.http.HttpStatus;

/**
 * The stable error codes of §10, each with the HTTP status it maps to.
 *
 * <p>Clients branch on the code, never on the message or the status alone, so these names are part
 * of the API contract: renaming one is a breaking change.
 */
public enum SovereignProblem {

    MIN_HOLDING(HttpStatus.UNPROCESSABLE_ENTITY,
            "The remaining holding would fall below the fund's minimum"),
    INSUFFICIENT_UNITS(HttpStatus.UNPROCESSABLE_ENTITY,
            "The request exceeds the units available after other pending requests"),
    UNKNOWN_INVESTOR(HttpStatus.NOT_FOUND,
            "No such investor on the register"),
    AFTER_CUTOFF(HttpStatus.CONFLICT,
            "The request window for this period has closed"),
    NON_POSITIVE_UNITS(HttpStatus.BAD_REQUEST,
            "A redemption must request more than zero units"),

    NAV_LOCKED(HttpStatus.CONFLICT,
            "The NAV cannot be corrected once allocation has run"),
    NAV_NOT_STRUCK(HttpStatus.CONFLICT,
            "The period has no struck NAV yet"),
    PERIOD_NOT_CUT_OFF(HttpStatus.CONFLICT,
            "The request window is still open"),
    PERIOD_CLOSED_INPUTS_CHANGED(HttpStatus.CONFLICT,
            "This period is closed and its recorded inputs no longer match"),
    PERIOD_NOT_CLOSED(HttpStatus.CONFLICT,
            "Only a closed period can be replayed or compared"),
    PERIOD_ALREADY_EXISTS(HttpStatus.CONFLICT,
            "A dealing period with this id already exists"),
    RECONCILIATION_FAILED(HttpStatus.CONFLICT,
            "A reconciliation check failed, so the period cannot close"),

    IDEMPOTENCY_CONFLICT(HttpStatus.CONFLICT,
            "This idempotency key was used with a different request body"),
    IDEMPOTENCY_KEY_REQUIRED(HttpStatus.BAD_REQUEST,
            "Write calls require an Idempotency-Key header"),

    POLICY_NOT_FOUND(HttpStatus.NOT_FOUND, "No such policy version"),
    POLICY_VERSION_EXISTS(HttpStatus.CONFLICT, "That policy version is already published"),
    PERIOD_NOT_FOUND(HttpStatus.NOT_FOUND, "No such dealing period"),
    FUND_NOT_FOUND(HttpStatus.NOT_FOUND, "No such fund"),
    REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "No such request"),
    PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "No such payment instruction"),
    SCENARIO_NOT_FOUND(HttpStatus.NOT_FOUND, "No such simulator scenario"),

    ILLEGAL_TRANSITION(HttpStatus.CONFLICT, "That event is not legal in the current state"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Another writer modified this stream; retry"),
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "The request is not valid");

    private final HttpStatus status;
    private final String title;

    SovereignProblem(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** The RFC 9457 {@code type} URI for this code. */
    public String typeUri() {
        return "https://sovereign.example/problems/" + name().toLowerCase().replace('_', '-');
    }
}
