package com.fintech.ledger.subscription;

import com.fintech.ledger.enums.BillingCycle;
import com.fintech.ledger.model.Money;
import lombok.Builder;
import lombok.Getter;

import java.util.Objects;
import java.util.UUID;

/**
 * An immutable plan offered by the platform.
 *
 * Plans define what the platform charges, how often, and what benefits
 * the subscriber gets. Plans are catalogue entries — they are never changed
 * once subscribers exist. Instead, create a new plan and migrate subscribers.
 *
 * Examples:
 *   FREE    — $0/month, 5 transactions/month, no transfers
 *   STARTER — $9.99/month, 100 transactions/month, peer transfers up to $500/day
 *   PRO     — $29.99/month, unlimited transactions, peer transfers up to $10,000/day
 *   BUSINESS— $99.99/month, unlimited, higher limits, multi-currency FX
 */

@Builder
@Getter
public final class Plan {

    // ── Identity ───────────────────────────────────────────────────────────────
    private final UUID id;
    private final String code;          // unique short code, e.g. "PRO_USD_MONTHLY"
    private final String name;          // display name, e.g. "Pro"
    private final String description;

    // ── Pricing ────────────────────────────────────────────────────────────────
    private final Money price;         // amount charged each billing cycle
    private final BillingCycle billingCycle;
    private final boolean trialEnabled;
    private final int trialDays;     // 0 if no trial

    // ── Feature limits (what the subscriber gets) ──────────────────────────────
    private final int monthlyTransactionLimit; // -1 = unlimited
    private final Money dailyTransferLimit;      // maximum per-transfer amount
    private final boolean fxEnabled;               // access to currency conversion
    private final boolean multiWalletEnabled;      // can hold multiple currencies
    private final int maxWallets;              // -1 = unlimited
    private final boolean active;// false = no new subscriptions

    public boolean isFree() {
        return price.isZero();
    }


    /** Returns true if there is no per-transaction limit. */
    public boolean isUnlimitedTransactions() { return monthlyTransactionLimit < 0; }

    /** Returns true if the transfer amount is within this plan's daily limit. */
    public boolean isWithinTransferLimit(Money amount) {
        if (!amount.hasSameCurrency(dailyTransferLimit)) return true; // cross-currency checked separately
        return amount.isLessThanOrEqualTo(dailyTransferLimit);
    }

    @Override
    public String toString() {
        return String.format("Plan[%s, %s, %s/%s]",
                code, name, price, billingCycle);
    }


}
