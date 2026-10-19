package io.sovereign.domain.fund;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.money.Units;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The whole fund at one instant: who holds what, what the illiquid loan book is marked at, and
 * what sits in the liquid sleeve. Holdings are kept in a {@link TreeMap} so every iteration over
 * investors is in id order, which §4 requires of every collection in a result.
 */
public record Fund(
        String id,
        Units unitsOutstanding,
        Money illiquidBookValue,
        Sleeve sleeve,
        Map<String, Investor> holdings) {

    public Fund {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("fund id may not be blank");
        }
        holdings = Collections.unmodifiableMap(new TreeMap<>(holdings));
    }

    public static Fund of(String id, Money illiquidBookValue, Sleeve sleeve, List<Investor> investors) {
        Map<String, Investor> holdings = new TreeMap<>();
        Units total = Units.ZERO;
        for (Investor investor : investors) {
            if (holdings.put(investor.id(), investor) != null) {
                throw new IllegalArgumentException("duplicate investor " + investor.id());
            }
            total = total.plus(investor.holding());
        }
        return new Fund(id, total, illiquidBookValue, sleeve, holdings);
    }

    /**
     * Total net asset value: the loan book plus everything in the sleeve at market value. Haircuts
     * do not enter here; they are a cost of selling, realised only when the fund actually sells.
     */
    public Money nav() {
        return illiquidBookValue.plus(sleeve.totalMarketValue());
    }

    public NavPerUnit navPerUnit() {
        return NavPerUnit.strike(nav(), unitsOutstanding);
    }

    public Investor investor(String investorId) {
        Investor investor = holdings.get(investorId);
        if (investor == null) {
            throw new IllegalArgumentException("unknown investor " + investorId);
        }
        return investor;
    }

    public boolean hasInvestor(String investorId) {
        return holdings.containsKey(investorId);
    }

    public Units holdingOf(String investorId) {
        Investor investor = holdings.get(investorId);
        return investor == null ? Units.ZERO : investor.holding();
    }

    /** Investors in id order; the only ordering any result or digest may rely on. */
    public List<Investor> investorsInIdOrder() {
        return List.copyOf(holdings.values());
    }

    public Fund withSleeve(Sleeve newSleeve) {
        return new Fund(id, unitsOutstanding, illiquidBookValue, newSleeve, holdings);
    }

    public Fund withIlliquidBookValue(Money newValue) {
        return new Fund(id, unitsOutstanding, newValue, sleeve, holdings);
    }

    /** Cancels units against one investor and the fund total, the register side of a redemption. */
    public Fund cancelUnits(String investorId, Units units) {
        if (units.isZero()) {
            return this;
        }
        Map<String, Investor> next = new TreeMap<>(holdings);
        next.put(investorId, investor(investorId).minus(units));
        return new Fund(id, unitsOutstanding.minus(units), illiquidBookValue, sleeve, next);
    }

    /** Issues units to an investor, creating the holding if this is a first subscription. */
    public Fund issueUnits(String investorId, Units units) {
        if (units.isZero()) {
            return this;
        }
        Map<String, Investor> next = new TreeMap<>(holdings);
        Investor existing = next.get(investorId);
        next.put(investorId, existing == null
                ? Investor.of(investorId, units)
                : existing.plus(units));
        return new Fund(id, unitsOutstanding.plus(units), illiquidBookValue, sleeve, next);
    }

    /** The sum of every holding, which unit conservation checks against {@code unitsOutstanding}. */
    public Units sumOfHoldings() {
        Units total = Units.ZERO;
        for (Investor investor : holdings.values()) {
            total = total.plus(investor.holding());
        }
        return total;
    }
}
