package com.fintech.ledger.exception;


import com.fintech.ledger.enums.Reason;
import com.fintech.ledger.model.Money;
import lombok.Getter;

import java.util.UUID;

/** Thrown when a wallet tries to use a feature not included in its plan. */
@Getter
public class PlanLimitExceededException extends RuntimeException {

    private final Reason reason;

    public PlanLimitExceededException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    // ── Factory methods ────────────────────────────────────────────────────────

    public static PlanLimitExceededException transactionLimit(
            String planName, int limit, int used) {
        return new PlanLimitExceededException(
                Reason.TRANSACTION_LIMIT_EXCEEDED,
                String.format("Transaction limit reached for plan '%s': %d/%d used this period. "
                        + "Upgrade to a higher plan for more transactions.", planName, used, limit));
    }

    public static PlanLimitExceededException transferLimit(
            String planName, Money attempted, Money limit) {
        return new PlanLimitExceededException(
                Reason.TRANSFER_LIMIT_EXCEEDED,
                String.format("Transfer amount %s exceeds the daily limit of %s on plan '%s'. "
                        + "Upgrade your plan for higher transfer limits.", attempted, limit, planName));
    }

    public static PlanLimitExceededException fxNotEnabled(String planName) {
        return new PlanLimitExceededException(
                Reason.FX_NOT_ENABLED,
                String.format("Currency conversion is not available on plan '%s'. "
                        + "Upgrade to Pro or Business to access FX conversions.", planName));
    }

    public static PlanLimitExceededException multiWalletNotEnabled(String planName) {
        return new PlanLimitExceededException(
                Reason.MULTI_WALLET_NOT_ENABLED,
                String.format("Multiple wallets are not available on plan '%s'. "
                        + "Upgrade your plan to hold multiple currencies.", planName));
    }

    public static PlanLimitExceededException maxWalletsReached(String planName, int max) {
        return new PlanLimitExceededException(
                Reason.MAX_WALLETS_REACHED,
                String.format("You have reached the maximum of %d wallet(s) on plan '%s'. "
                        + "Upgrade your plan for more wallets.", max, planName));
    }

    public static PlanLimitExceededException suspended(UUID walletId) {
        return new PlanLimitExceededException(
                Reason.SUBSCRIPTION_SUSPENDED,
                "Wallet " + walletId + " is suspended due to billing failure. "
                        + "Update your payment method to restore access.");
    }

    public static PlanLimitExceededException noActiveSubscription(UUID walletId) {
        return new PlanLimitExceededException(
                Reason.NO_ACTIVE_SUBSCRIPTION,
                "Wallet " + walletId + " has no active subscription. Subscribe to a plan first.");
    }
}

