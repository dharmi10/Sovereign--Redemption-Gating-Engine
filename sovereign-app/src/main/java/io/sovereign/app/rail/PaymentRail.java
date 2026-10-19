package io.sovereign.app.rail;

import io.sovereign.domain.money.Money;

/**
 * The bank payment rail, behind an interface because the real thing is out of reach and because a
 * simulator is the only way to prove the failure paths of T05, T09, T10 and T16 at all.
 *
 * <p>The rail deduplicates on the instruction id, exactly as a real rail does on an end-to-end
 * reference. Sovereign generates that id deterministically, so a retry after a crash presents the
 * rail with an id it has already seen rather than a new payment.
 */
public interface PaymentRail {

    /** What the rail says when a payment is presented to it. */
    enum Acknowledgement {
        /** Accepted for settlement; a callback will follow. */
        ACCEPTED,
        /** Already seen this instruction id; nothing further will happen. */
        DUPLICATE,
        /** Rejected outright; the payment did not leave. */
        REJECTED
    }

    /**
     * @param instructionId the deterministic id of §6, which the rail deduplicates on
     * @param investorId    the beneficiary
     * @param amount        the payout
     */
    Acknowledgement submit(String instructionId, String investorId, Money amount);

    /** Whether the rail has a record of this instruction, used by cash reconciliation. */
    boolean knows(String instructionId);

    /** The rail's own record of what it settled, for the cash-versus-rail check of §7. */
    Money settledAmount(String instructionId);
}
