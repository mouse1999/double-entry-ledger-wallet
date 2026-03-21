package com.fintech.ledger.service;


import com.fintech.ledger.enums.SubscriptionStatus;
import com.fintech.ledger.exception.InsufficientFundsException;
import com.fintech.ledger.exception.PlanLimitExceededException;
import com.fintech.ledger.exception.PlanNotFoundException;
import com.fintech.ledger.exception.SubscriptionNotFoundException;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.model.wallet.Wallet;
import com.fintech.ledger.subscription.Plan;

import com.fintech.ledger.subscription.Subscription;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * SubscriptionService — manages the full subscription lifecycle.
 *
 * Responsibilities:
 *   1. Plan catalogue management (register, list, find)
 *   2. Subscribe a wallet to a plan (with optional trial period)
 *   3. Billing — charge the plan fee against the wallet via WalletService
 *   4. Feature enforcement — guard individual operations against plan limits
 *   5. Plan upgrades and downgrades
 *   6. Renewal, cancellation, suspension, and reactivation
 *
 * Integration with WalletService:
 *   Billing debits the wallet via walletService.chargeFee(), which posts a
 *   matching journal entry in the ledger. Every subscription charge appears
 *   in the wallet's statement and the platform's trial balance.
 *
 * Billing accounts (automatically created per wallet on first subscription):
 *   Platform revenue flows into:  PLATFORM_SUBSCRIPTION_REVENUE  (REVENUE account)
 *   Billing is posted as a fee debit on the wallet's CASH account.
 *
 * Feature guard usage:
 *   Call the relevant guard method BEFORE executing the operation:
 *
 *   subscriptionService.guardTransact(walletId);         // before any transaction
 *   subscriptionService.guardTransfer(walletId, amount); // before a transfer
 *   subscriptionService.guardFx(walletId);               // before an FX conversion
 *   subscriptionService.guardCreateWallet(ownerId);      // before creating a new wallet
 */
@Service
@Slf4j
public class SubscriptionService {


    // ── Dependencies ───────────────────────────────────────────────────────────

    private final WalletService walletService;

    // ── In-memory stores (replace with JPA in production) ─────────────────────

    /** Plan catalogue: planCode → Plan */
    private final Map<String, Plan> plans = new ConcurrentHashMap<>();

    /** Active subscriptions: subscriptionId → Subscription */
    private final Map<UUID, Subscription> subscriptions = new ConcurrentHashMap<>();

    /** Wallet → current active subscription ID */
    private final Map<UUID, UUID> walletSubscription = new ConcurrentHashMap<>();

    // ── Platform revenue account code ─────────────────────────────────────────

    static final String PLATFORM_REVENUE_ACCOUNT = "PLATFORM_SUBSCRIPTION_REVENUE";

    // ── Constructor ────────────────────────────────────────────────────────────

    public SubscriptionService(WalletService walletService) {
        this.walletService = walletService;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Plan catalogue
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Registers a plan in the catalogue.
     * Plans are immutable once registered; create a new plan to update pricing.
     */
    public Plan registerPlan(Plan plan) {
        if (plans.containsKey(plan.getCode()))
            throw new IllegalArgumentException("Plan already registered: " + plan.getCode());
        plans.put(plan.getCode(), plan);
        log.info("Registered plan: {} — {} {}", plan.getCode(), plan.getPrice(), plan.getBillingCycle());
        return plan;
    }

    /** Returns all registered plans (active and inactive). */
    public List<Plan> listAllPlans() {
        return plans.values().stream()
                .sorted(Comparator.comparing(p -> p.getPrice().getAmount()))
                .toList();
    }

    /** Returns only the active plans available for new subscriptions. */
    public List<Plan> listActivePlans() {
        return listAllPlans().stream()
                .filter(Plan::isActive)
                .toList();
    }

    /** Finds a plan by code. Throws PlanNotFoundException if not found. */
    public Plan findPlan(String code) {
        Plan p = plans.get(code);
        if (p == null) throw new PlanNotFoundException(code);
        return p;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Subscription lifecycle
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Subscribes a wallet to a plan.
     *
     * If the plan has a trial period, the subscription starts in TRIALING status
     * and no charge is made until the trial ends (or until billNow is called).
     *
     * If there is no trial, the first billing cycle is charged immediately.
     * If the wallet has insufficient funds for a paid plan, the subscription
     * is still created in PAST_DUE status — giving the owner time to top up.
     *
     * A wallet may only have one active subscription at a time.
     * Subscribing to a new plan while one is active automatically cancels the old one.
     *
     * @param walletId wallet to subscribe
     * @param planCode  code of the plan to subscribe to
     * @return the created Subscription
     */
    @Transactional
    public Subscription subscribe(UUID walletId, String planCode) {
        Wallet wallet = walletService.findById(walletId);
        Plan   plan   = findPlan(planCode);

        if (!plan.isActive())
            throw new IllegalArgumentException(
                    "Plan '" + planCode + "' is no longer available for new subscriptions.");

        // Cancel any existing subscription first
        if (walletSubscription.containsKey(walletId)) {
            UUID existingSubId = walletSubscription.get(walletId);
            Subscription existing = subscriptions.get(existingSubId);
            if (existing != null
                    && existing.getStatus() != SubscriptionStatus.CANCELLED
                    && existing.getStatus() != SubscriptionStatus.TERMINATED) {
                existing.cancel();
                log.info("Cancelled existing subscription {} for wallet {}", existingSubId, walletId);
            }
        }

        Subscription sub = new Subscription(walletId, wallet.getOwnerId(), plan);
        subscriptions.put(sub.getId(), sub);
        walletSubscription.put(walletId, sub.getId());

        log.info("Created subscription {} for wallet {} on plan {}", sub.getId(), walletId, planCode);

        // Charge immediately unless this is a free plan or starts in trial
        if (!plan.isFree() && sub.getStatus() == SubscriptionStatus.ACTIVE) {
            billSubscription(sub);
        }

        return sub;
    }

    /**
     * Upgrades or downgrades a wallet to a different plan immediately.
     * Cancels the current subscription and starts a new one on the target plan.
     * Pro-rata refunds are not implemented here — they belong in a billing system.
     */
    @Transactional
    public Subscription changePlan(UUID walletId, String newPlanCode) {
        Subscription current = getActiveSubscription(walletId);
        current.cancel();
        log.info("Changing plan for wallet {} from {} to {}",
                walletId, current.getPlan().getCode(), newPlanCode);
        return subscribe(walletId, newPlanCode);
    }

    /**
     * Cancels a subscription at the end of the current period.
     * The wallet retains access until currentPeriodEnd.
     */
    @Transactional
    public Subscription cancel(UUID walletId) {
        Subscription sub = getActiveSubscription(walletId);
        sub.cancel();
        log.info("Cancelled subscription {} for wallet {}", sub.getId(), walletId);
        return sub;
    }

    /**
     * Immediately terminates a subscription with no further access.
     * Used for ToS violations or admin actions.
     */
    @Transactional
    public Subscription terminate(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        sub.terminate();
        log.info("Terminated subscription {} for wallet {}", sub.getId(), walletId);
        return sub;
    }

    /**
     * Reactivates a SUSPENDED subscription after a billing issue is resolved.
     * Triggers an immediate billing attempt.
     */
    @Transactional
    public Subscription reactivate(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        sub.reactivate();
        billSubscription(sub);
        log.info("Reactivated subscription {} for wallet {}", sub.getId(), walletId);
        return sub;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Billing
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Manually triggers billing for a specific wallet.
     * Called by a scheduler for renewals, or directly for immediate charging.
     */
    @Transactional
    public BillingResult billWallet(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        return billSubscription(sub);
    }

    /**
     * Processes billing for all subscriptions that are due for renewal.
     * This method should be called by a scheduler (e.g. daily at midnight).
     *
     * For each due subscription:
     *   1. Expire trials that have ended → trigger first billing
     *   2. Renew active subscriptions past their period end
     *
     * @return summary of billing results
     */
    @Transactional
    public BillingRunSummary processBillingRun() {
        int succeeded = 0, failed = 0, skipped = 0;

        for (Subscription sub : subscriptions.values()) {
            // Expire trials
            if (sub.isTrialExpired()) {
                log.info("Trial expired for subscription {}", sub.getId());
                sub.activateFromTrial();
                BillingResult result = billSubscription(sub);
                if (result.success()) succeeded++; else failed++;
                continue;
            }

            // Renew due active subscriptions
            if (sub.isBillingDue()) {
                BillingResult result = billSubscription(sub);
                if (result.success()) succeeded++; else failed++;
                continue;
            }

            skipped++;
        }

        log.info("Billing run complete: {} succeeded, {} failed, {} skipped",
                succeeded, failed, skipped);
        return new BillingRunSummary(succeeded, failed, skipped);
    }

    /**
     * Core billing method — charges the wallet for one billing cycle.
     * Posts a fee transaction via WalletService (which posts a journal entry).
     * On success, advances the billing period. On failure, increments failure count.
     */
    private BillingResult billSubscription(Subscription sub) {
        if (sub.getPlan().isFree()) {
            // Free plan — nothing to charge, just advance the period
            sub.recordSuccessfulBilling(null);
            return BillingResult.free(sub);
        }

        Money   fee         = sub.getPlan().getPrice();
        String  description = "Subscription: " + sub.getPlan().getName()
                + " (" + sub.getPlan().getBillingCycle() + ")";
        String  billingRef  = "BILL-" + sub.getId() + "-" + System.currentTimeMillis();

        try {
            Transaction tx = walletService.chargeFee(
                    sub.getWalletId(), fee, description);

            sub.recordSuccessfulBilling(tx.getId());
            log.info("Billed {} for {} (subscription {})",
                    fee, sub.getPlan().getCode(), sub.getId());
            return BillingResult.success(sub, tx);

        } catch (InsufficientFundsException e) {
            sub.recordFailedBilling();
            log.warn("Billing failed for subscription {} — insufficient funds. Attempt {}/{}",
                    sub.getId(), sub.getFailedBillingAttempts(),
                    "  ");
            return BillingResult.failed(sub, e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Feature guards  — call these BEFORE executing the guarded operation
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Guards a generic transaction (deposit, withdrawal, payment, etc.).
     * Checks: subscription active + transaction limit not exceeded.
     * On success, increments the usage counter.
     *
     * @throws PlanLimitExceededException if access is denied
     */
    public void guardTransact(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        assertAccessible(sub);

        if (!sub.canTransact()) {
            Plan p = sub.getPlan();
            throw PlanLimitExceededException.transactionLimit(
                    p.getName(), p.getMonthlyTransactionLimit(),
                    sub.getTransactionsThisPeriod());
        }

        sub.recordTransaction();
    }

    /**
     * Guards a wallet-to-wallet transfer.
     * Checks: accessible + transaction limit + transfer amount within daily limit.
     */
    public void guardTransfer(UUID walletId, Money amount) {
        Subscription sub = getSubscriptionForWallet(walletId);
        assertAccessible(sub);

        if (!sub.canTransact()) {
            Plan p = sub.getPlan();
            throw PlanLimitExceededException.transactionLimit(
                    p.getName(), p.getMonthlyTransactionLimit(),
                    sub.getTransactionsThisPeriod());
        }

        Plan p = sub.getPlan();
        if (!p.isWithinTransferLimit(amount))
            throw PlanLimitExceededException.transferLimit(
                    p.getName(), amount, p.getDailyTransferLimit());

        sub.recordTransaction();
    }

    /**
     * Guards a currency conversion.
     * Checks: accessible + FX enabled on plan.
     */
    public void guardFx(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        assertAccessible(sub);

        if (!sub.getPlan().isFxEnabled())
            throw PlanLimitExceededException.fxNotEnabled(sub.getPlan().getName());

        sub.recordTransaction();
    }

    /**
     * Guards creation of an additional wallet for an owner.
     * Checks: multi-wallet enabled + max wallet count not exceeded.
     */
    public void guardCreateWallet(String ownerId) {
        // Find the most permissive active subscription this owner has
        Optional<Subscription> subOpt = subscriptions.values().stream()
                .filter(s -> s.getOwnerId().equals(ownerId) && s.isAccessible())
                .max(Comparator.comparing(s -> s.getPlan().getMaxWallets()));

        if (subOpt.isEmpty())
            return; // No subscription yet — allow free wallet creation

        Subscription sub = subOpt.get();
        Plan p = sub.getPlan();

        if (!p.isMultiWalletEnabled()) {
            int currentWallets = walletService.findByOwner(ownerId).size();
            if (currentWallets >= 1)
                throw PlanLimitExceededException.multiWalletNotEnabled(p.getName());
        }

        if (p.getMaxWallets() > 0) {
            int currentWallets = walletService.findByOwner(ownerId).size();
            if (currentWallets >= p.getMaxWallets())
                throw PlanLimitExceededException.maxWalletsReached(p.getName(), p.getMaxWallets());
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Queries
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Returns the active subscription for a wallet.
     * Throws PlanLimitExceededException if there is no active subscription.
     */
    public Subscription getActiveSubscription(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        if (!sub.isAccessible())
            throw PlanLimitExceededException.noActiveSubscription(walletId);
        return sub;
    }

    /** Returns the subscription for a wallet, regardless of status. */
    public Subscription getSubscriptionForWallet(UUID walletId) {
        UUID subId = walletSubscription.get(walletId);
        if (subId == null)
            throw PlanLimitExceededException.noActiveSubscription(walletId);
        Subscription sub = subscriptions.get(subId);
        if (sub == null)
            throw new SubscriptionNotFoundException(subId);
        return sub;
    }

    /** Finds a subscription by its ID. */
    public Subscription findSubscription(UUID subscriptionId) {
        Subscription sub = subscriptions.get(subscriptionId);
        if (sub == null) throw new SubscriptionNotFoundException(subscriptionId);
        return sub;
    }

    /** Returns all subscriptions for an owner across all their wallets. */
    public List<Subscription> findByOwner(String ownerId) {
        return subscriptions.values().stream()
                .filter(s -> s.getOwnerId().equals(ownerId))
                .sorted(Comparator.comparing(Subscription::getSubscribedAt).reversed())
                .toList();
    }

    /** Returns true if the wallet has an active subscription. */
    public boolean hasActiveSubscription(UUID walletId) {
        UUID subId = walletSubscription.get(walletId);
        if (subId == null) return false;
        Subscription sub = subscriptions.get(subId);
        return sub != null && sub.isAccessible();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Internal helpers
    // ══════════════════════════════════════════════════════════════════════════

    private void assertAccessible(Subscription sub) {
        if (sub.getStatus() == SubscriptionStatus.SUSPENDED)
            throw PlanLimitExceededException.suspended(sub.getWalletId());
        if (sub.getStatus() == SubscriptionStatus.TERMINATED
                || !sub.isAccessible())
            throw PlanLimitExceededException.noActiveSubscription(sub.getWalletId());
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Result types
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * The result of a single billing attempt.
     */
    public record BillingResult(
            boolean success,
            Subscription subscription,
            Transaction transaction,    // null on failure or free plan
            String failureReason        // null on success
    ) {
        static BillingResult success(Subscription sub, Transaction tx) {
            return new BillingResult(true,  sub, tx, null);
        }
        static BillingResult failed(Subscription sub, String reason) {
            return new BillingResult(false, sub, null, reason);
        }
        static BillingResult free(Subscription sub) {
            return new BillingResult(true,  sub, null, null);
        }
    }

    /**
     * Summary of a billing run across all subscriptions.
     */
    public record BillingRunSummary(int succeeded, int failed, int skipped) {
        public int total() { return succeeded + failed + skipped; }
    }
}

