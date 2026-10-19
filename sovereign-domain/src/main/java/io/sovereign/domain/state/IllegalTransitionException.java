package io.sovereign.domain.state;

/**
 * Raised when an event arrives for a state that cannot accept it. Every transition table in this
 * package is an exhaustive {@code switch}, so an unhandled state is a compile error; this
 * exception covers the runtime case of a legal state receiving an illegal event.
 */
public class IllegalTransitionException extends RuntimeException {

    private final transient Object from;
    private final transient Object event;

    public IllegalTransitionException(Object from, Object event) {
        super("cannot apply " + event + " to a " + from + " state");
        this.from = from;
        this.event = event;
    }

    public Object from() {
        return from;
    }

    public Object event() {
        return event;
    }
}
