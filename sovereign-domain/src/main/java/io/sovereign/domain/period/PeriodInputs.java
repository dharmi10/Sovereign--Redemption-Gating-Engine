package io.sovereign.domain.period;

import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.SubscriptionRequest;

import java.time.LocalDate;
import java.util.List;

/**
 * Everything a dealing period needs, and nothing else. There is no clock and no random source
 * here: the dealing date is an input, which is what lets a period be replayed years later and
 * produce the same digest.
 *
 * @param periodId      e.g. {@code 2026Q4}
 * @param dealingDate   the date the NAV is struck for and units are cancelled at
 * @param openingFund   the fund before this period's activity
 * @param strikeNav     the administrator's fund-level NAV for the dealing date
 * @param navPerUnit    the administrator's NAV per unit for the dealing date
 * @param redemptions   requests already accepted at intake
 * @param subscriptions subscriptions whose cash arrived by the dealing date
 * @param policy        the pinned policy version
 */
public record PeriodInputs(
        String periodId,
        LocalDate dealingDate,
        Fund openingFund,
        Money strikeNav,
        NavPerUnit navPerUnit,
        List<RedemptionRequest> redemptions,
        List<SubscriptionRequest> subscriptions,
        Policy policy) {

    public PeriodInputs {
        if (periodId == null || periodId.isBlank()) {
            throw new IllegalArgumentException("period id may not be blank");
        }
        // Sorted on the way in, so no caller can hand the engine an order-dependent book.
        redemptions = redemptions.stream().sorted().toList();
        subscriptions = subscriptions.stream().sorted().toList();
    }

    /**
     * The common case, where the administrator's NAV is the fund's own mark and the NAV per unit
     * follows from it. A real administrator may strike a different number; the other constructor
     * takes it.
     */
    public static PeriodInputs of(
            String periodId,
            LocalDate dealingDate,
            Fund openingFund,
            List<RedemptionRequest> redemptions,
            List<SubscriptionRequest> subscriptions,
            Policy policy) {
        Money strikeNav = openingFund.nav();
        return new PeriodInputs(periodId, dealingDate, openingFund, strikeNav,
                openingFund.navPerUnit(), redemptions, subscriptions, policy);
    }

    /** The same inputs under a different policy version: the counterfactual replay of §7. */
    public PeriodInputs underPolicy(Policy other) {
        return new PeriodInputs(periodId, dealingDate, openingFund, strikeNav, navPerUnit,
                redemptions, subscriptions, other);
    }
}
