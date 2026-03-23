package com.fintech.ledger.model.ledger;

import com.fintech.ledger.model.Money;

import java.time.Instant;
import java.util.List;

/**
 * A trial balance lists all accounts with their debit/credit totals.
 *
 * Core invariant: total debits == total credits across all accounts.
 * isBalanced() returning false signals a bug in the ledger engine.
 */
public record TrialBalance(
    List<AccountBalance> accounts,
    Money totalDebits,
    Money   totalCredits,
    Instant asOf
) {
    public boolean isBalanced() {
        return totalDebits.equals(totalCredits);
    }

    public Money getImbalance() {
        return totalDebits.subtract(totalCredits);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("=".repeat(65)).append("\n");
        sb.append(String.format("TRIAL BALANCE  as of %s%n", asOf));
        sb.append("=".repeat(65)).append("\n");
        sb.append(String.format("%-35s %14s %14s%n", "Account", "Debit", "Credit"));
        sb.append("-".repeat(65)).append("\n");

        for (AccountBalance ab : accounts) {
            sb.append(String.format("%-35s %14s %14s%n",
                ab.account().getCode(),
                ab.totalDebits().getAmount().toPlainString(),
                ab.totalCredits().getAmount().toPlainString()));
        }

        sb.append("=".repeat(65)).append("\n");
        sb.append(String.format("%-35s %14s %14s%n",
            "TOTALS",
            totalDebits.getAmount().toPlainString(),
            totalCredits.getAmount().toPlainString()));
        sb.append(isBalanced() ? "STATUS: BALANCED ✓" : "STATUS: IMBALANCED *** ERROR ***");
        return sb.toString();
    }
}
