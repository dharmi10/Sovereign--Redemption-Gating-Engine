package io.sovereign.domain.period;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;

/**
 * Units issued against one subscription. The cash dust discarded by flooring the unit count stays
 * in the fund, where it accrues to every holder through NAV rather than to the subscriber.
 */
public record SubscriptionIssuance(
        String requestId,
        String investorId,
        Money cash,
        Units unitsIssued) implements Comparable<SubscriptionIssuance> {

    @Override
    public int compareTo(SubscriptionIssuance other) {
        return requestId.compareTo(other.requestId);
    }
}
