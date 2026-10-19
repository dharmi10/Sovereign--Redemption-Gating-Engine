package io.sovereign.domain.period;

import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * Business-day arithmetic for settlement dates.
 *
 * <p>Weekends only. A real fund needs a holiday calendar per currency and settlement venue, and
 * Sovereign deliberately does not model one: it would add a large table of jurisdiction-specific
 * data without changing anything this engine is trying to prove. The simplification is stated
 * here rather than buried, and the single method below is the only place a date advances.
 */
public final class BusinessDays {

    private BusinessDays() {
    }

    public static boolean isBusinessDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY;
    }

    /** The date {@code count} business days after {@code from}. Zero returns the next business day. */
    public static LocalDate add(LocalDate from, int count) {
        if (count < 0) {
            throw new IllegalArgumentException("settlement cannot run backwards: " + count);
        }
        LocalDate date = from;
        int added = 0;
        while (added < count) {
            date = date.plusDays(1);
            if (isBusinessDay(date)) {
                added++;
            }
        }
        return isBusinessDay(date) ? date : add(date, 1);
    }

    /** How many business days separate two dates, negative when {@code to} is earlier. */
    public static int between(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            return -between(to, from);
        }
        int count = 0;
        LocalDate date = from;
        while (date.isBefore(to)) {
            date = date.plusDays(1);
            if (isBusinessDay(date)) {
                count++;
            }
        }
        return count;
    }
}
