package com.fintech.ledger.service;

import com.fintech.ledger.entity.PlanEntity;
import com.fintech.ledger.entity.SubscriptionEntity;
import com.fintech.ledger.enums.SubscriptionStatus;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.exception.InsufficientFundsException;
import com.fintech.ledger.exception.PlanLimitExceededException;
import com.fintech.ledger.exception.PlanNotFoundException;
import com.fintech.ledger.exception.SubscriptionNotFoundException;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.repository.PlanRepository;
import com.fintech.ledger.repository.SubscriptionRepository;
import com.fintech.ledger.subscription.Plan;
import com.fintech.ledger.subscription.Subscription;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * SubscriptionService — backed by PlanRepository and SubscriptionRepository.
 *
 *
 *
 * Persistence model:
 *   PlanEntity       — 'plans' table via PlanRepository (INSERT-only)
 *   SubscriptionEntity — 'subscriptions' table via SubscriptionRepository (mutable)
 *
 * Concurrency:
 *   subscriptionRepo.findByWalletIdForUpdate() issues SELECT ... FOR UPDATE,
 *   preventing two billing threads from double-charging the same subscription.
 *
 * Domain ↔ Entity mapping:
 *   Plan and Subscription domain objects remain the business logic carriers.
 *   PlanEntity and SubscriptionEntity are the persistence projections.
 *   PlanEntity.toDomain() / SubscriptionEntity reconstruct the domain objects.
 *   After mutating a Subscription, syncFrom(sub) copies state back to the entity
 *   so the changes are persisted on the next save().
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {

    private final WalletService walletService;
    private final PlanRepository planRepo;
    private final SubscriptionRepository subRepo;



    // ── Plan catalogue ─────────────────────────────────────────────────────────

    @Transactional
    public void registerPlan(Plan plan) {
        if (planRepo.existsByCode(plan.getCode()))
            throw new IllegalArgumentException("Plan already registered: " + plan.getCode());
        planRepo.save(PlanEntity.from(plan));
        log.info("Registered plan: {} — {} {}", plan.getCode(), plan.getPrice(), plan.getBillingCycle());
    }

    @Transactional(readOnly = true)
    public List<Plan> listAllPlans() {
        return planRepo.findAllByOrderByPriceAmountAsc().stream()
                .map(PlanEntity::toDomain).toList();
    }

    @Transactional(readOnly = true)
    public List<Plan> listActivePlans() {
        return planRepo.findByActiveTrue().stream()
                .map(PlanEntity::toDomain).toList();
    }

    @Transactional(readOnly = true)
    public Plan findPlan(String code) {
        return planRepo.findByCode(code)
                .map(PlanEntity::toDomain)
                .orElseThrow(() -> new PlanNotFoundException(code));
    }

    // ── Subscribe ──────────────────────────────────────────────────────────────

    @Transactional
    public Subscription subscribe(UUID walletId, String planCode) {
        var wallet  = walletService.findById(walletId);
        var planEnt = planRepo.findByCode(planCode)
                .orElseThrow(() -> new PlanNotFoundException(planCode));
        Plan plan = planEnt.toDomain();
        log.info("plan is active? {}", plan.isActive());

        if (!plan.isActive())
            throw new IllegalArgumentException(
                    "Plan '" + planCode + "' is no longer available for new subscriptions.");

        // Cancel any existing active subscription for this wallet
        subRepo.findByWalletId(walletId).ifPresent(existing -> {
            if (existing.getStatus() != SubscriptionStatus.CANCELLED
                    && existing.getStatus() != SubscriptionStatus.TERMINATED) {
                Subscription dom = toDomain(existing, plan);
                dom.cancel();
                existing.syncFrom(dom);
                subRepo.save(existing);
                log.info("Cancelled existing subscription {} for wallet {}", existing.getId(), walletId);
            }
        });

        // Create and persist the new subscription
        Subscription sub = new Subscription(walletId, wallet.getOwnerId(), plan);
        subRepo.save(SubscriptionEntity.from(sub));
        log.info("Created subscription {} for wallet {} on plan {}", sub.getId(), walletId, planCode);

        // Charge immediately if not a free plan and not in trial
        if (!plan.isFree() && sub.getStatus() == SubscriptionStatus.ACTIVE) {
            sub = billSubscription(sub);
        }

        return sub;
    }

    @Transactional
    public Subscription changePlan(UUID walletId, String newPlanCode) {
        Subscription current = getActiveSubscription(walletId);
        SubscriptionEntity entity = subRepo.findByWalletId(walletId).orElseThrow();
        current.cancel();
        entity.syncFrom(current);
        subRepo.save(entity);
        log.info("Changing plan for wallet {} from {} to {}", walletId, current.getPlan().getCode(), newPlanCode);
        return subscribe(walletId, newPlanCode);
    }

    @Transactional
    public Subscription cancel(UUID walletId) {
        SubscriptionEntity entity = subRepo.findByWalletIdForUpdate(walletId)
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        sub.cancel();
        entity.syncFrom(sub);
        subRepo.save(entity);
        log.info("Cancelled subscription {} for wallet {}", entity.getId(), walletId);
        return sub;
    }

    @Transactional
    public Subscription terminate(UUID walletId) {
        SubscriptionEntity entity = subRepo.findByWalletIdForUpdate(walletId)
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        sub.terminate();
        entity.syncFrom(sub);
        subRepo.save(entity);
        log.info("Terminated subscription {} for wallet {}", entity.getId(), walletId);
        return sub;
    }

    @Transactional
    public Subscription reactivate(UUID walletId) {
        SubscriptionEntity entity = subRepo.findByWalletIdForUpdate(walletId)
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        sub.reactivate();
        sub = billSubscription(sub);
        entity.syncFrom(sub);
        subRepo.save(entity);
        log.info("Reactivated subscription {} for wallet {}", entity.getId(), walletId);
        return sub;
    }

    // ── Billing ────────────────────────────────────────────────────────────────

    @Transactional
    public BillingResult billWallet(UUID walletId) {
        SubscriptionEntity entity = subRepo.findByWalletIdForUpdate(walletId)
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        BillingResult result = BillingResult.free(billSubscription(sub));
        entity.syncFrom(result.subscription());
        subRepo.save(entity);
        return result;
    }

    @Transactional
    public BillingRunSummary processBillingRun() {
        int succeeded = 0, failed = 0, skipped = 0;

        // Expire trials
        for (SubscriptionEntity entity : subRepo.findAllExpiredTrials(Instant.now())) {
            Plan plan = findPlan(entity.getPlanCode());
            Subscription sub = toDomain(entity, plan);
            sub.activateFromTrial();
            BillingResult result = BillingResult.free(billSubscription(sub));
            entity.syncFrom(result.subscription());
            subRepo.save(entity);
            if (result.success()) succeeded++; else failed++;
        }

        // Renew due active subscriptions
        for (SubscriptionEntity entity : subRepo.findAllDueForBilling(Instant.now())) {
            Plan plan = findPlan(entity.getPlanCode());
            Subscription sub = toDomain(entity, plan);
            BillingResult result = BillingResult.free(billSubscription(sub));
            entity.syncFrom(result.subscription());
            subRepo.save(entity);
            if (result.success()) succeeded++; else failed++;
        }

        log.info("Billing run complete: {} succeeded, {} failed, {} skipped",
                succeeded, failed, skipped);
        return new BillingRunSummary(succeeded, failed, skipped);
    }

    // ── Feature guards ─────────────────────────────────────────────────────────

    @Transactional
    public void guardTransact(UUID walletId) {
        SubscriptionEntity entity = requireSubscription(walletId);
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        assertAccessible(sub);

        if (!sub.canTransact())
            throw PlanLimitExceededException.transactionLimit(
                    plan.getName(), plan.getMonthlyTransactionLimit(),
                    sub.getTransactionsThisPeriod());

        sub.recordTransaction();
        entity.syncFrom(sub);
        subRepo.save(entity);
    }

    @Transactional
    public void guardTransfer(UUID walletId, Money amount) {
        SubscriptionEntity entity = requireSubscription(walletId);
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        assertAccessible(sub);

        if (!sub.canTransact())
            throw PlanLimitExceededException.transactionLimit(
                    plan.getName(), plan.getMonthlyTransactionLimit(),
                    sub.getTransactionsThisPeriod());

        if (!plan.isWithinTransferLimit(amount))
            throw PlanLimitExceededException.transferLimit(
                    plan.getName(), amount, plan.getDailyTransferLimit());

        sub.recordTransaction();
        entity.syncFrom(sub);
        subRepo.save(entity);
    }

    @Transactional
    public void guardFx(UUID walletId) {
        SubscriptionEntity entity = requireSubscription(walletId);
        Plan plan = findPlan(entity.getPlanCode());
        Subscription sub = toDomain(entity, plan);
        assertAccessible(sub);

        if (!plan.isFxEnabled())
            throw PlanLimitExceededException.fxNotEnabled(plan.getName());

        sub.recordTransaction();
        entity.syncFrom(sub);
        subRepo.save(entity);
    }

    @Transactional(readOnly = true)
    public void guardCreateWallet(String ownerId) {
        // Find the most permissive accessible subscription for this owner
        List<SubscriptionEntity> entities = subRepo.findByOwnerId(ownerId);
        Optional<SubscriptionEntity> best = entities.stream()
                .filter(e -> {
                    Plan p = findPlan(e.getPlanCode());
                    Subscription s = toDomain(e, p);
                    return s.isAccessible();
                })
                .max(Comparator.comparing(e -> findPlan(e.getPlanCode()).getMaxWallets()));

        if (best.isEmpty()) return; // no subscription — allow first wallet creation

        Plan plan = findPlan(best.get().getPlanCode());
        if (!plan.isMultiWalletEnabled()) {
            if (walletService.findByOwner(ownerId).size() >= 1)
                throw PlanLimitExceededException.multiWalletNotEnabled(plan.getName());
        }
        if (plan.getMaxWallets() > 0) {
            if (walletService.findByOwner(ownerId).size() >= plan.getMaxWallets())
                throw PlanLimitExceededException.maxWalletsReached(plan.getName(), plan.getMaxWallets());
        }
    }

    // ── Queries ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Subscription getActiveSubscription(UUID walletId) {
        Subscription sub = getSubscriptionForWallet(walletId);
        if (!sub.isAccessible())
            throw PlanLimitExceededException.noActiveSubscription(walletId);
        return sub;
    }

    @Transactional(readOnly = true)
    public Subscription getSubscriptionForWallet(UUID walletId) {
        return subRepo.findByWalletId(walletId)
                .map(e -> toDomain(e, findPlan(e.getPlanCode())))
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
    }

    @Transactional(readOnly = true)
    public Subscription findSubscription(UUID subscriptionId) {
        return subRepo.findById(subscriptionId)
                .map(e -> toDomain(e, findPlan(e.getPlanCode())))
                .orElseThrow(() -> new SubscriptionNotFoundException(subscriptionId));
    }

    @Transactional(readOnly = true)
    public List<Subscription> findByOwner(String ownerId) {
        return subRepo.findByOwnerId(ownerId).stream()
                .map(e -> toDomain(e, findPlan(e.getPlanCode())))
                .sorted(Comparator.comparing(Subscription::getSubscribedAt).reversed())
                .toList();
    }

    @Transactional(readOnly = true)
    public boolean hasActiveSubscription(UUID walletId) {
        return subRepo.findByWalletId(walletId)
                .map(e -> toDomain(e, findPlan(e.getPlanCode())))
                .map(Subscription::isAccessible)
                .orElse(false);
    }

    // ── Internal ───────────────────────────────────────────────────────────────

    private Subscription billSubscription(Subscription sub) {
        if (sub.getPlan().isFree()) {
            sub.recordSuccessfulBilling(null);
            return sub;
        }

        Money  fee  = sub.getPlan().getPrice();
        String desc = "Subscription: " + sub.getPlan().getName()
                + " (" + sub.getPlan().getBillingCycle() + ")";
        try {
            Transaction tx = walletService.chargeFee(sub.getWalletId(), fee, desc, TransactionType.SUBSCRIPTION_FEE);
            sub.recordSuccessfulBilling(tx.getId());
            log.info("Billed {} for {} (subscription {})", fee, sub.getPlan().getCode(), sub.getId());
        } catch (InsufficientFundsException e) {
            sub.recordFailedBilling();
            log.warn("Billing failed for subscription {} — insufficient funds. Attempt {}/{}",
                    sub.getId(), sub.getFailedBillingAttempts(), Subscription.MAX_FAILED_BILLING_ATTEMPTS);
        }
        return sub;
    }

    private SubscriptionEntity requireSubscription(UUID walletId) {
        return subRepo.findByWalletId(walletId)
                .orElseThrow(() -> PlanLimitExceededException.noActiveSubscription(walletId));
    }

    private void assertAccessible(Subscription sub) {
        if (sub.getStatus() == SubscriptionStatus.SUSPENDED)
            throw PlanLimitExceededException.suspended(sub.getWalletId());
        if (sub.getStatus() == SubscriptionStatus.TERMINATED || !sub.isAccessible())
            throw PlanLimitExceededException.noActiveSubscription(sub.getWalletId());
    }

    /**
     * Reconstructs a Subscription domain object from a SubscriptionEntity.
     * The Plan must be passed in because SubscriptionEntity stores only the planCode.
     */
    private Subscription toDomain(SubscriptionEntity e, Plan plan) {
        return Subscription.reconstruct(
                e.getId(), e.getWalletId(), e.getOwnerId(), plan, e.getStatus(),
                e.getSubscribedAt(), e.getTrialEndsAt(),
                e.getCurrentPeriodStart(), e.getCurrentPeriodEnd(),
                e.getCancelledAt(), e.getTerminatedAt(),
                e.getLastBilledAt(), e.getLastBillingTxId(),
                e.getFailedBillingAttempts(), e.getTransactionsThisPeriod());
    }

    // ── Result types ───────────────────────────────────────────────────────────

    public record BillingResult(
            boolean success, Subscription subscription,
            Transaction transaction, String failureReason) {
        static BillingResult success(Subscription s, Transaction tx) { return new BillingResult(true, s, tx, null); }
        static BillingResult failed(Subscription s, String r)        { return new BillingResult(false, s, null, r); }
        static BillingResult free(Subscription s)                    { return new BillingResult(true, s, null, null); }
    }

    public record BillingRunSummary(int succeeded, int failed, int skipped) {
        public int total() { return succeeded + failed + skipped; }
    }
}
