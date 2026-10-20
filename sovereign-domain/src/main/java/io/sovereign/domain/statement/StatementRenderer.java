package io.sovereign.domain.statement;

import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.gate.GateState;

import java.util.ArrayList;
import java.util.List;

/**
 * The deterministic template behind {@link AllocationStatement#narrative()}.
 *
 * <p>Every sentence is assembled from integers already in the period result. Nothing is
 * interpolated, estimated or generated, so the same period produces byte-identical text on every
 * run, which is what makes the statement safe to send to a client and safe to digest in CI.
 */
public final class StatementRenderer {

    private StatementRenderer() {
    }

    public static String render(AllocationStatement statement) {
        List<String> sentences = new ArrayList<>();

        sentences.add("You requested " + statement.requestedUnits().toPlainString() + " units.");

        if (statement.gateState() == GateState.OPEN) {
            sentences.add("Demand this period was " + statement.demandUnits().toPlainString()
                    + " units against capacity of " + statement.capacityUnits().toPlainString()
                    + " units, so every request was filled in full.");
        } else {
            sentences.add("Demand this period was " + statement.demandUnits().toPlainString()
                    + " units against capacity of " + statement.capacityUnits().toPlainString()
                    + " units (" + statement.capRate().toPercentString(0) + "% cap), so every request was filled at "
                    + statement.fillFraction().toPercentString(4) + "%.");
        }

        if (statement.gateState() == GateState.LIMITED_BY_LIQUIDITY) {
            sentences.add("Capacity was set by what the fund could raise from its liquid assets, "
                    + "not by the cap, because selling more would have taken cash below the fund's buffer.");
        }

        if (statement.levy().isPositive()) {
            sentences.add("You received " + statement.allocatedUnits().toPlainString()
                    + " units at " + statement.navPerUnit() + ", valued at " + statement.payout() + ".");
            sentences.add("The fund charged an anti-dilution levy of " + statement.levy()
                    + ", your share of the cost of selling assets to raise this period's redemptions, "
                    + "so the payment to you is " + statement.netPayout()
                    + ". The levy stays in the fund for the benefit of the investors who remain.");
        } else {
            sentences.add("You received " + statement.allocatedUnits().toPlainString()
                    + " units at " + statement.navPerUnit() + ", a payment of " + statement.payout() + ".");
        }

        if (!statement.remainderUnits().isZero()) {
            sentences.add(switch (statement.disposition()) {
                case CANCELLED -> "Your remaining " + statement.remainderUnits().toPlainString()
                        + " units were cancelled from the request; you may resubmit next period.";
                case CARRIED_FORWARD -> "Your remaining " + statement.remainderUnits().toPlainString()
                        + " units stay in the queue and will be filled ahead of new requests next period.";
                case NONE -> "";
            });
        }

        sentences.add("Your holding after this period is " + statement.closingHolding().toPlainString()
                + " units, valued at " + statement.closingHoldingValue()
                + " at the same net asset value per unit.");

        if (statement.compulsoryCandidate()) {
            sentences.add("That holding is below the fund's minimum, so it has been flagged for "
                    + "compulsory redemption and will be given priority next period.");
        }

        statement.notes().forEach(sentences::add);

        return String.join(" ", sentences.stream().filter(sentence -> !sentence.isBlank()).toList());
    }

    /** True when the remainder is worth a sentence at all. */
    static boolean hasRemainder(AllocationStatement statement) {
        return !statement.remainderUnits().isZero()
                && statement.disposition() != RemainderDisposition.NONE;
    }
}
