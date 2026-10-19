package io.sovereign.app.recon;

import java.time.LocalDate;
import java.util.Optional;

/**
 * One difference between two records that should agree.
 *
 * @param breakId       deterministic, so the same unresolved break is recognised run after run
 *                      rather than raised again with a fresh id and a reset age
 * @param source        which reconciliation found it: {@code REGISTER_VS_TA} or {@code CASH_VS_RAIL}
 * @param firstSeenDate when it was first raised; the age is measured from here in business days
 */
public record ReconciliationBreak(
        String breakId,
        String periodId,
        BreakType type,
        String source,
        Optional<String> investorId,
        Optional<String> reference,
        long internalValue,
        long externalValue,
        long difference,
        Status status,
        LocalDate firstSeenDate,
        int ageDays,
        Optional<LocalDate> clearedDate) {

    public enum Status {
        OPEN,
        CLEARED
    }

    public static final String REGISTER_VS_TA = "REGISTER_VS_TA";
    public static final String CASH_VS_RAIL = "CASH_VS_RAIL";

    public boolean isOpen() {
        return status == Status.OPEN;
    }
}
