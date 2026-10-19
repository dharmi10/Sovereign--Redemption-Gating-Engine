package io.sovereign.domain.policy;

/**
 * The three things the liquid sleeve holds. The illiquid loan book is deliberately not an asset
 * class here: Sovereign never sells loans to fund a redemption, it only receives their coupons and
 * principal repayments.
 */
public enum AssetClass {
    CASH,
    TBILL,
    LIQUID_LOAN
}
