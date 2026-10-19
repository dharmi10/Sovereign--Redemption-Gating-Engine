package io.sovereign.app.ta;

import io.sovereign.domain.money.Units;

import java.time.LocalDate;
import java.util.Map;

/**
 * The transfer agent: the external party that keeps the official register.
 *
 * <p>Sovereign keeps its own register and reconciles against the agent's position file rather than
 * treating either as authoritative. That is how it works in practice, and it is the reason the
 * three-way reconciliation of §7 exists at all: two records that should agree, and a documented
 * procedure for when they do not.
 */
public interface TransferAgent {

    /** The agent's position file for a date: units per investor. */
    Map<String, Units> positions(String fundId, LocalDate asOf);

    /** Whether a position file has been received for this date. */
    boolean hasPositionFile(String fundId, LocalDate asOf);

    /** Tells the agent about units cancelled or issued at a dealing date. */
    void notifyRegisterMovement(String fundId, LocalDate dealingDate, String investorId, long microUnitsDelta);
}
