package com.fintech.ledger.model;

/**
 * The five standard double-entry account types.
 *
 * Normal balance: the side that increases the account's value.
 *
 *   ASSET   → DEBIT  (cash increases with a debit)
 *   EXPENSE → DEBIT  (costs increase with a debit)
 *   LIABILITY → CREDIT (amounts owed increase with a credit)
 *   EQUITY    → CREDIT
 *   REVENUE   → CREDIT (income increases with a credit)
 */
public enum AccountType {

    ASSET    (Side.DEBIT,  "Asset"),
    LIABILITY(Side.CREDIT, "Liability"),
    EQUITY   (Side.CREDIT, "Equity"),
    REVENUE  (Side.CREDIT, "Revenue"),
    EXPENSE  (Side.DEBIT,  "Expense");

    private final Side   normalBalance;
    private final String displayName;

    AccountType(Side normalBalance, String displayName) {
        this.normalBalance = normalBalance;
        this.displayName   = displayName;
    }

    /**
     * Returns the signed balance from raw debit and credit totals.
     * A positive result means the account is in its normal (expected) direction.
     */
    public Money signedBalance(Money totalDebits, Money totalCredits) {
        return switch (normalBalance) {
            case DEBIT  -> totalDebits.subtract(totalCredits);
            case CREDIT -> totalCredits.subtract(totalDebits);
        };
    }

    public Side   getNormalBalance() { return normalBalance; }
    public String getDisplayName()   { return displayName; }
}
