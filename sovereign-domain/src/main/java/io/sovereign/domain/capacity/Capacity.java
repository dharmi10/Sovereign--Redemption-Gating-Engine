package io.sovereign.domain.capacity;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;

/**
 * What the fund can actually pay this period, and which of the two constraints bound it. Computing
 * this before allocation is what lets the engine run in a single deterministic pass: the
 * alternative — allocate, then trim to what funding can raise — needs iteration and is far harder
 * to prove correct.
 *
 * @param capAmount      {@code floor(redemptionCap x strikeNav)}
 * @param bufferAmount   {@code ceil(cashBuffer x strikeNav)}; the cash funding may not touch
 * @param fundable       cash above the buffer plus post-haircut proceeds of every non-cash position
 * @param amount         {@code min(capAmount, fundable)}
 * @param units          {@code amount} converted to units, floored to the micro-unit
 * @param limitedBy      which constraint bound the capacity
 */
public record Capacity(
        Money capAmount,
        Money bufferAmount,
        Money fundable,
        Money amount,
        Units units,
        Constraint limitedBy) {

    /** Which of the two constraints produced {@link #amount}. */
    public enum Constraint {
        /** The cap bound capacity: the sleeve could have funded more. */
        CAP,
        /** The sleeve bound capacity: the fund cannot reach its own cap. */
        FUNDABLE
    }

    public boolean limitedByLiquidity() {
        return limitedBy == Constraint.FUNDABLE;
    }
}
