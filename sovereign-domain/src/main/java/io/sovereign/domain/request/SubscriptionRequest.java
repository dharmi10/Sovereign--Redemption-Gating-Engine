package io.sovereign.domain.request;

import io.sovereign.domain.money.Money;

/**
 * A request to buy units with cash. Subscriptions are treated gross, never netted against
 * redemptions: real funds differ on this and gross treatment is far simpler to audit.
 */
public record SubscriptionRequest(
        String requestId,
        String clientRequestId,
        String investorId,
        Money cash,
        long receivedSequence) implements Comparable<SubscriptionRequest> {

    public SubscriptionRequest {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("request id may not be blank");
        }
        if (investorId == null || investorId.isBlank()) {
            throw new IllegalArgumentException("investor id may not be blank");
        }
        if (!cash.isPositive()) {
            throw new IllegalArgumentException("a subscription must bring more than zero cash");
        }
    }

    public static SubscriptionRequest of(String requestId, String investorId, Money cash) {
        return new SubscriptionRequest(requestId, requestId, investorId, cash, 0L);
    }

    @Override
    public int compareTo(SubscriptionRequest other) {
        return requestId.compareTo(other.requestId);
    }
}
