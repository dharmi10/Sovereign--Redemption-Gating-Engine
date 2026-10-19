package io.sovereign.app.projection;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.period.PeriodState;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A dealing period as stored: the dates, the pinned policy version, the state the resumable
 * {@code run} keys off, and the struck NAV once there is one.
 */
public record DealingPeriodRow(
        String periodId,
        String fundId,
        LocalDate dealingDate,
        Instant cutoffAt,
        LocalDate paymentDate,
        PeriodState state,
        int policyVersion,
        Optional<Money> strikeNav,
        Optional<NavPerUnit> navPerUnit,
        boolean navLocked) {

    public boolean isPriced() {
        return strikeNav.isPresent() && navPerUnit.isPresent();
    }

    public Money requireStrikeNav() {
        return strikeNav.orElseThrow(() ->
                new IllegalStateException("period " + periodId + " has no struck NAV yet"));
    }

    public NavPerUnit requireNavPerUnit() {
        return navPerUnit.orElseThrow(() ->
                new IllegalStateException("period " + periodId + " has no struck NAV per unit yet"));
    }
}
