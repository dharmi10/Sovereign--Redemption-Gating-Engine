package io.sovereign.app.api;

import io.sovereign.app.eventstore.ConcurrentAppendException;
import io.sovereign.domain.state.IllegalTransitionException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.util.stream.Collectors;

/**
 * Turns every failure into an RFC 9457 problem document with a stable {@code code} field.
 *
 * <p>Clients branch on {@code code}, not on the status or the prose. That is why the codes are an
 * enum rather than strings scattered through the controllers: there is exactly one list of them,
 * and it is the API contract.
 */
@RestControllerAdvice
public class ProblemHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);

    @ExceptionHandler(SovereignException.class)
    public ProblemDetail onSovereignException(SovereignException e, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.problem().status(), e.getMessage());
        problem.setTitle(e.problem().title());
        problem.setType(URI.create(e.problem().typeUri()));
        problem.setProperty("code", e.problem().name());
        problem.setInstance(URI.create(request.getRequestURI()));
        e.details().forEach(problem::setProperty);

        log.info("problem code={} path={} detail={}", e.problem(), request.getRequestURI(), e.getMessage());
        return problem;
    }

    @ExceptionHandler(IllegalTransitionException.class)
    public ProblemDetail onIllegalTransition(IllegalTransitionException e, HttpServletRequest request) {
        return problem(SovereignProblem.ILLEGAL_TRANSITION, e.getMessage(), request);
    }

    @ExceptionHandler(ConcurrentAppendException.class)
    public ProblemDetail onConcurrentAppend(ConcurrentAppendException e, HttpServletRequest request) {
        ProblemDetail problem = problem(SovereignProblem.CONCURRENT_MODIFICATION, e.getMessage(), request);
        problem.setProperty("streamId", e.streamId());
        problem.setProperty("attemptedVersion", e.attemptedVersion());
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail onValidationFailure(MethodArgumentNotValidException e, HttpServletRequest request) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return problem(SovereignProblem.INVALID_REQUEST, detail, request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail onIllegalArgument(IllegalArgumentException e, HttpServletRequest request) {
        return problem(SovereignProblem.INVALID_REQUEST, e.getMessage(), request);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail onIllegalState(IllegalStateException e, HttpServletRequest request) {
        // An invariant the engine asserts has failed. This is a bug, not a client error, and the
        // stack trace belongs in the log rather than in the response.
        log.error("invariant violated at {}", request.getRequestURI(), e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An internal invariant was violated");
        problem.setProperty("code", "INVARIANT_VIOLATION");
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }

    private ProblemDetail problem(SovereignProblem code, String detail, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(code.status(), detail);
        problem.setTitle(code.title());
        problem.setType(URI.create(code.typeUri()));
        problem.setProperty("code", code.name());
        problem.setInstance(URI.create(request.getRequestURI()));
        log.info("problem code={} path={} detail={}", code, request.getRequestURI(), detail);
        return problem;
    }
}
