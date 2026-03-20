package com.fintech.ledger.exception;

import com.fintech.ledger.model.Money;
import lombok.Getter;

import java.util.UUID;

/**
 * Thrown when a debit would take the balance below the wallet's overdraft limit.
 *
 * Carries enough context for the caller to show a meaningful error message
 * and for logging/alerting to include the relevant amounts.
 */
@Getter
public class InsufficientFundsException extends RuntimeException {

    private final UUID walletId;
    private final Money currentBalance;
    private final Money debitAmount;
    private final Money overdraftLimit;

    public InsufficientFundsException(UUID walletId, Money currentBalance,
                                      Money debitAmount, Money overdraftLimit) {
        super(String.format("Insufficient funds in wallet %s: balance=%s, attempted debit=%s, overdraft limit=%s",
                walletId, currentBalance, debitAmount, overdraftLimit));
        this.walletId       = walletId;
        this.currentBalance = currentBalance;
        this.debitAmount    = debitAmount;
        this.overdraftLimit = overdraftLimit;
    }

    /** How much more the wallet would need to allow this debit. */
    public Money getShortfall() {
        return debitAmount.subtract(currentBalance).subtract(overdraftLimit);
    }
}
