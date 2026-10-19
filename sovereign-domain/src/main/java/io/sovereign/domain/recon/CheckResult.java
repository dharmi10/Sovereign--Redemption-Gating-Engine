package io.sovereign.domain.recon;

/**
 * One reconciliation check and whether it passed.
 *
 * @param name     the check's stable name, as tabled in §7
 * @param passed   whether the two sides agreed within tolerance
 * @param expected the value the check derived from one side
 * @param actual   the value it found on the other
 * @param detail   a human-readable explanation, filled in only on a failure
 */
public record CheckResult(String name, boolean passed, String expected, String actual, String detail) {

    public static CheckResult pass(String name) {
        return new CheckResult(name, true, "", "", "");
    }

    public static CheckResult of(String name, long expected, long actual, String unit) {
        if (expected == actual) {
            return pass(name);
        }
        return new CheckResult(name, false, Long.toString(expected), Long.toString(actual),
                name + " differs by " + (actual - expected) + " " + unit);
    }

    public static CheckResult fail(String name, String expected, String actual, String detail) {
        return new CheckResult(name, false, expected, actual, detail);
    }
}
