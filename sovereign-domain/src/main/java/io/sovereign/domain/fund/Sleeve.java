package io.sovereign.domain.fund;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The liquid sleeve: at most one position per asset class, always iterated in asset-class order so
 * that no result can depend on hash-map iteration order.
 */
public record Sleeve(Map<AssetClass, SleevePosition> positions) {

    public Sleeve {
        positions = Collections.unmodifiableMap(new EnumMap<>(positions));
    }

    public static Sleeve of(SleevePosition... positions) {
        Map<AssetClass, SleevePosition> byClass = new EnumMap<>(AssetClass.class);
        for (SleevePosition position : positions) {
            if (byClass.put(position.assetClass(), position) != null) {
                throw new IllegalArgumentException("duplicate sleeve position for " + position.assetClass());
            }
        }
        return new Sleeve(byClass);
    }

    public static Sleeve empty() {
        return new Sleeve(new EnumMap<>(AssetClass.class));
    }

    /** Cash is the only position the fund can pay out of directly. */
    public Money cash() {
        SleevePosition cash = positions.get(AssetClass.CASH);
        return cash == null ? Money.ZERO : cash.marketValue();
    }

    public Money marketValueOf(AssetClass assetClass) {
        SleevePosition position = positions.get(assetClass);
        return position == null ? Money.ZERO : position.marketValue();
    }

    public Rate haircutOf(AssetClass assetClass) {
        SleevePosition position = positions.get(assetClass);
        return position == null ? Rate.ZERO : position.haircut();
    }

    public Money totalMarketValue() {
        Money total = Money.ZERO;
        for (AssetClass assetClass : AssetClass.values()) {
            total = total.plus(marketValueOf(assetClass));
        }
        return total;
    }

    /** Positions in asset-class declaration order, cash first. */
    public List<SleevePosition> inOrder() {
        return positions.values().stream().toList();
    }

    public Sleeve withPosition(AssetClass assetClass, Money marketValue) {
        Map<AssetClass, SleevePosition> next = new EnumMap<>(positions);
        SleevePosition existing = next.get(assetClass);
        Rate haircut = existing == null ? Rate.ZERO : existing.haircut();
        next.put(assetClass, new SleevePosition(assetClass, marketValue, haircut));
        return new Sleeve(next);
    }

    public Sleeve plusCash(Money amount) {
        return withPosition(AssetClass.CASH, cash().plus(amount));
    }

    /** Throws rather than going negative: a sleeve position below zero is a modelling error. */
    public Sleeve minusCash(Money amount) {
        return withPosition(AssetClass.CASH, cash().minus(amount));
    }

    /** Re-marks every non-cash position by the given multiplier, used by stress scenarios. */
    public Sleeve withHaircutMultiplier(Rate multiplier) {
        Map<AssetClass, SleevePosition> next = new EnumMap<>(AssetClass.class);
        positions.forEach((assetClass, position) ->
                next.put(assetClass, position.withHaircut(position.haircut().scaledBy(multiplier))));
        return new Sleeve(next);
    }
}
