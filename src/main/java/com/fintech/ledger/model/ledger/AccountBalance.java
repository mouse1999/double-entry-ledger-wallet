package com.fintech.ledger.model.ledger;

import com.fintech.ledger.model.Money;

import java.time.Instant;

/**
 * Computed balance for an account at a specific point in time.
 *
 * NEVER persisted — always derived from LedgerEntry rows.
 * This makes the ledger the single source of truth.
 */
public record AccountBalance(
    Account account,
    Money totalDebits,
    Money   totalCredits,
    Money   balance,        // Signed: positive = normal direction for this account type
    int     entryCount,
    Instant asOf
) {
    /** True when the balance is in the normal direction for this account type. */
    public boolean isNormalBalance() {
        return switch (account.getType().getNormalBalance()) {
            case DEBIT  -> totalDebits.compareTo(totalCredits)  >= 0;
            case CREDIT -> totalCredits.compareTo(totalDebits) >= 0;
        };
    }

    @Override
    public String toString() {
        return String.format("%s | DR: %s | CR: %s | Balance: %s",
            account.getCode(), totalDebits, totalCredits, balance);
    }
}
