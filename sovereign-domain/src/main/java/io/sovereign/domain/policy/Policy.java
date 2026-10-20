package io.sovereign.domain.policy;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable, numbered set of rules. Every run is pinned to one version, and publishing a change
 * creates a new version rather than editing an old one, which is what makes a counterfactual
 * replay ("what if the cap had been 7%?") a question with an exact answer.
 */
public record Policy(
        int version,
        Rate redemptionCap,
        Rate cashBuffer,
        List<AssetClass> waterfall,
        Map<AssetClass, Rate> haircuts,
        FairnessMode fairnessMode,
        Money minimumHolding,
        BelowMinimumAction belowMinimumAfterProration,
        Rate coverageWarn,
        Rate coverageGate,
        int maxPaymentRetries,
        Rate antiDilutionLevy) {

    public Policy {
        if (version < 1) {
            throw new IllegalArgumentException("policy version must be at least 1, was " + version);
        }
        if (redemptionCap.raw() > Rate.SCALE) {
            throw new IllegalArgumentException("redemption cap may not exceed 100% of NAV");
        }
        if (cashBuffer.raw() > Rate.SCALE) {
            throw new IllegalArgumentException("cash buffer may not exceed 100% of NAV");
        }
        if (waterfall.isEmpty()) {
            throw new IllegalArgumentException("the funding waterfall may not be empty");
        }
        if (waterfall.size() != waterfall.stream().distinct().count()) {
            throw new IllegalArgumentException("the funding waterfall may not repeat an asset class: " + waterfall);
        }
        if (maxPaymentRetries < 0) {
            throw new IllegalArgumentException("maxPaymentRetries may not be negative");
        }
        if (antiDilutionLevy.raw() > Rate.SCALE) {
            throw new IllegalArgumentException("the anti-dilution levy may not exceed 100% of the haircut cost");
        }
        for (AssetClass assetClass : AssetClass.values()) {
            if (!haircuts.containsKey(assetClass)) {
                throw new IllegalArgumentException("no haircut configured for " + assetClass);
            }
        }
        waterfall = List.copyOf(waterfall);
        haircuts = Collections.unmodifiableMap(new EnumMap<>(haircuts));
    }

    /**
     * The defaults of §4: 5% cap, 2% buffer, cash before T-bills before loans, $25,000 minimum,
     * and no anti-dilution levy.
     */
    public static Policy defaults() {
        return builder(1).build();
    }

    public static Builder builder(int version) {
        return new Builder(version);
    }

    /** A copy of this policy at a new version number, for publishing a variant. */
    public Builder toBuilder(int newVersion) {
        return new Builder(newVersion)
                .redemptionCap(redemptionCap)
                .cashBuffer(cashBuffer)
                .waterfall(waterfall)
                .haircuts(haircuts)
                .fairnessMode(fairnessMode)
                .minimumHolding(minimumHolding)
                .belowMinimumAfterProration(belowMinimumAfterProration)
                .coverageWarn(coverageWarn)
                .coverageGate(coverageGate)
                .maxPaymentRetries(maxPaymentRetries)
                .antiDilutionLevy(antiDilutionLevy);
    }

    public Rate haircutFor(AssetClass assetClass) {
        return haircuts.get(assetClass);
    }

    /**
     * True when redeemers are charged for the liquidity they consumed. Off by default, so the cost
     * falls where §7's dilution report shows it falling: on the investors who stayed.
     */
    public boolean chargesAntiDilutionLevy() {
        return !antiDilutionLevy.isZero();
    }

    public boolean carriesForward() {
        return fairnessMode == FairnessMode.PRO_RATA_CARRY_FORWARD;
    }

    public static final class Builder {
        private final int version;
        private Rate redemptionCap = Rate.ofPercent(5);
        private Rate cashBuffer = Rate.ofPercent(2);
        private List<AssetClass> waterfall = List.of(AssetClass.CASH, AssetClass.TBILL, AssetClass.LIQUID_LOAN);
        private Map<AssetClass, Rate> haircuts = defaultHaircuts();
        private FairnessMode fairnessMode = FairnessMode.PRO_RATA_CANCEL;
        private Money minimumHolding = Money.ofDollars(25_000);
        private BelowMinimumAction belowMinimumAfterProration = BelowMinimumAction.FLAG_COMPULSORY;
        private Rate coverageWarn = Rate.ONE;
        private Rate coverageGate = Rate.ofRaw(Rate.SCALE / 2);
        private int maxPaymentRetries = 3;
        private Rate antiDilutionLevy = Rate.ZERO;

        private Builder(int version) {
            this.version = version;
        }

        private static Map<AssetClass, Rate> defaultHaircuts() {
            Map<AssetClass, Rate> haircuts = new EnumMap<>(AssetClass.class);
            haircuts.put(AssetClass.CASH, Rate.ZERO);
            haircuts.put(AssetClass.TBILL, Rate.ofBasisPoints(50));
            haircuts.put(AssetClass.LIQUID_LOAN, Rate.ofPercent(3));
            return haircuts;
        }

        public Builder redemptionCap(Rate value) {
            this.redemptionCap = value;
            return this;
        }

        public Builder cashBuffer(Rate value) {
            this.cashBuffer = value;
            return this;
        }

        public Builder waterfall(List<AssetClass> value) {
            this.waterfall = List.copyOf(value);
            return this;
        }

        public Builder haircuts(Map<AssetClass, Rate> value) {
            this.haircuts = new EnumMap<>(value);
            return this;
        }

        public Builder haircut(AssetClass assetClass, Rate value) {
            this.haircuts.put(assetClass, value);
            return this;
        }

        public Builder fairnessMode(FairnessMode value) {
            this.fairnessMode = value;
            return this;
        }

        public Builder minimumHolding(Money value) {
            this.minimumHolding = value;
            return this;
        }

        public Builder belowMinimumAfterProration(BelowMinimumAction value) {
            this.belowMinimumAfterProration = value;
            return this;
        }

        public Builder coverageWarn(Rate value) {
            this.coverageWarn = value;
            return this;
        }

        public Builder coverageGate(Rate value) {
            this.coverageGate = value;
            return this;
        }

        public Builder maxPaymentRetries(int value) {
            this.maxPaymentRetries = value;
            return this;
        }

        public Builder antiDilutionLevy(Rate value) {
            this.antiDilutionLevy = value;
            return this;
        }

        /** Scales every haircut, as the stress scenarios do when liquidity dries up. */
        public Builder haircutMultiplier(Rate multiplier) {
            Map<AssetClass, Rate> scaled = new EnumMap<>(AssetClass.class);
            haircuts.forEach((assetClass, haircut) -> scaled.put(assetClass, haircut.scaledBy(multiplier)));
            this.haircuts = scaled;
            return this;
        }

        public Policy build() {
            return new Policy(version, redemptionCap, cashBuffer, waterfall, haircuts, fairnessMode,
                    minimumHolding, belowMinimumAfterProration, coverageWarn, coverageGate,
                    maxPaymentRetries, antiDilutionLevy);
        }
    }
}
