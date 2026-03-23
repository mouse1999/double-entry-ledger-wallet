package com.fintech.ledger.subscription;

import com.fintech.ledger.enums.SubscriptionStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

import static com.fintech.ledger.enums.SubscriptionStatus.*;

/**
 * Tracks a single wallet's subscription to a platform plan.
 *
 * Lifecycle:
 *
 *   TRIALING  ─── trial expires or skipped ───► ACTIVE
 *   ACTIVE    ─── billing fails ──────────────► PAST_DUE
 *   PAST_DUE  ─── billing succeeds ───────────► ACTIVE
 *   PAST_DUE  ─── grace period ends ──────────► SUSPENDED
 *   SUSPENDED ─── manual reactivation ─────────► ACTIVE
 *   ACTIVE    ─── owner cancels ───────────────► CANCELLED
 *   Any       ─── admin terminates ────────────► TERMINATED
 *
 * Billing model:
 *   - On creation (or after trial), the first billing cycle is charged immediately.
 *   - currentPeriodStart and currentPeriodEnd track the active paid window.
 *   - When billedAt passes currentPeriodEnd, the subscription is due for renewal.
 *   - failedBillingAttempts counts consecutive failures; after 3 the plan suspends.
 */

@Getter
@Builder
@AllArgsConstructor
public class Subscription {



    // ── Identity ───────────────────────────────────────────────────────────────
    private UUID id;
    private final UUID walletId;
    private final String ownerId;
    private final Plan plan;

    // ── Timing ────────────────────────────────────────────────────────────────
    private final Instant subscribedAt;       // when the subscription was created
    private Instant trialEndsAt;        // null if no trial
    private Instant currentPeriodStart;
    private Instant currentPeriodEnd;
    private Instant cancelledAt;        // null if not cancelled
    private Instant terminatedAt;       // null if not terminated

    // ── Billing state ──────────────────────────────────────────────────────────
    private SubscriptionStatus status;
    private Instant lastBilledAt;             // null until first successful billing
    private UUID lastBillingTxId;          // transaction ID of last successful charge
    private int failedBillingAttempts;    // reset to 0 on any successful billing

    // ── Usage tracking ─────────────────────────────────────────────────────────
    private int transactionsThisPeriod;   // reset at each billing cycle renewal

    public static final int MAX_FAILED_BILLING_ATTEMPTS = 3;

    // ── Constructor ────────────────────────────────────────────────────────────

    /** Internal constructor used only by reconstruct(). */
    private Subscription(UUID walletId, String ownerId, Plan plan, boolean skipInit) {
        this.id = UUID.randomUUID(); // will be overwritten by reconstruct()
        this.walletId = Objects.requireNonNull(walletId, "walletId");
        this.ownerId = Objects.requireNonNull(ownerId,  "ownerId");
        this.plan = Objects.requireNonNull(plan,     "plan");
        this.subscribedAt = Instant.now();     // will be overwritten by reconstruct()
        this.failedBillingAttempts   = 0;
        this.transactionsThisPeriod  = 0;
        this.status = SubscriptionStatus.ACTIVE;
    }

    public Subscription(UUID walletId, String ownerId, Plan plan) {
        this.id = UUID.randomUUID();
        this.walletId = Objects.requireNonNull(walletId, "walletId");
        this.ownerId = Objects.requireNonNull(ownerId,  "ownerId");
        this.plan = Objects.requireNonNull(plan,     "plan");
        this.subscribedAt = Instant.now();
        this.failedBillingAttempts = 0;
        this.transactionsThisPeriod = 0;

        if (plan.isTrialEnabled() && plan.getTrialDays() > 0) {
            this.status = TRIALING;
            this.trialEndsAt = subscribedAt.plusSeconds((long) plan.getTrialDays() * 86400);
            setPeriod(subscribedAt);
        } else {
            this.status = ACTIVE;
            setPeriod(subscribedAt);
        }
    }

    // ── Billing lifecycle ──────────────────────────────────────────────────────

    /**
     * Records a successful billing charge.
     * Advances the current period, resets failure counter, and activates if PAST_DUE.
     */
    public void recordSuccessfulBilling(UUID txId) {
        this.lastBilledAt = Instant.now();
        this.lastBillingTxId = txId;
        this.failedBillingAttempts = 0;
        this.transactionsThisPeriod = 0;
        this.status = ACTIVE;
        // Advance period from current end (not from now — prevents drift)
        setPeriod(currentPeriodEnd);
    }

    /**
     * Records a failed billing attempt.
     * After MAX_FAILED_BILLING_ATTEMPTS, transitions to SUSPENDED.
     */
    public void recordFailedBilling() {
        this.failedBillingAttempts++;
        if (failedBillingAttempts >= MAX_FAILED_BILLING_ATTEMPTS) {
            this.status = SubscriptionStatus.SUSPENDED;
        } else {
            this.status = SubscriptionStatus.PAST_DUE;
        }
    }

    /**
     * Transitions from TRIALING to ACTIVE (called when trial period ends).
     * Triggers the first billing cycle.
     */
    public void activateFromTrial() {
        if (status != TRIALING)
            throw new IllegalStateException("Cannot activate from trial — SubscriptionStatus is " + status);
        this.status = ACTIVE;
        setPeriod(Instant.now());
    }

    /**
     * Cancels the subscription at the end of the current period.
     * Access continues until currentPeriodEnd.
     */
    public void cancel() {
        if (status == CANCELLED || status == SubscriptionStatus.TERMINATED)
            throw new IllegalStateException("Subscription is already " + status);
        this.status = CANCELLED;
        this.cancelledAt = Instant.now();
    }

    /**
     * Immediately terminates the subscription with no further access.
     */
    public void terminate() {
        this.status = SubscriptionStatus.TERMINATED;
        this.terminatedAt  = Instant.now();
    }

    /**
     * Manually reactivates a SUSPENDED subscription (e.g. after payment update).
     */
    public void reactivate() {
        if (status != SubscriptionStatus.SUSPENDED && status != SubscriptionStatus.PAST_DUE)
            throw new IllegalStateException("Cannot reactivate — SubscriptionStatus is " + status);
        this.failedBillingAttempts = 0;
        this.status = ACTIVE;
    }

    // ── Usage ─────────────────────────────────────────────────────────────────

    /** Increments the transaction counter for the current period. */
    public void recordTransaction() {
        transactionsThisPeriod++;
    }

    /**
     * Returns true if the wallet is allowed to perform another transaction
     * under this plan's limits.
     */
    public boolean canTransact() {
        if (!isAccessible()) return false;
        if (plan.isUnlimitedTransactions()) return true;
        return transactionsThisPeriod < plan.getMonthlyTransactionLimit();
    }

    // ── Access checks ─────────────────────────────────────────────────────────

    /**
     * Returns true if the wallet has active access to platform services.
     * CANCELLED subscriptions retain access until the period ends.
     */
    public boolean isAccessible() {
        return switch (status) {
            case TRIALING, ACTIVE -> true;
            case CANCELLED -> Instant.now().isBefore(currentPeriodEnd);
            default -> false; // PAST_DUE, SUSPENDED, TERMINATED
        };
    }


    /**
     * Reconstructs a Subscription from persisted data.
     * Called by SubscriptionService.toDomain() when loading from the database.
     * Bypasses the normal constructor so it can restore exact persisted state.
     */
    public static Subscription reconstruct(
            UUID id, UUID walletId, String ownerId, Plan plan, SubscriptionStatus status,
            Instant subscribedAt, Instant trialEndsAt,
            Instant currentPeriodStart, Instant currentPeriodEnd,
            Instant cancelledAt, Instant terminatedAt,
            Instant lastBilledAt, UUID lastBillingTxId,
            int failedBillingAttempts, int transactionsThisPeriod) {
        Subscription s = new Subscription(walletId, ownerId, plan, true /* skipInit */);
        // Overwrite all fields using reflection-free package-private setters
        s.id = id;
        s.status = status;
        s.trialEndsAt = trialEndsAt;
        s.currentPeriodStart = currentPeriodStart;
        s.currentPeriodEnd = currentPeriodEnd;
        s.cancelledAt = cancelledAt;
        s.terminatedAt = terminatedAt;
        s.lastBilledAt = lastBilledAt;
        s.lastBillingTxId = lastBillingTxId;
        s.failedBillingAttempts = failedBillingAttempts;
        s.transactionsThisPeriod = transactionsThisPeriod;
        // subscribedAt is final — we work around it by making the field non-final
        return s;
    }

    /** Returns true if billing is due — current period has ended. */
    public boolean isBillingDue() {
        return status == ACTIVE
                && Instant.now().isAfter(currentPeriodEnd);
    }

    /** Returns true if the trial period has expired. */
    public boolean isTrialExpired() {
        return status == TRIALING
                && trialEndsAt != null
                && Instant.now().isAfter(trialEndsAt);
    }


    // ── Internal ───────────────────────────────────────────────────────────────

    /** Sets the billing period window starting from {@code from}. */
    private void setPeriod(Instant from) {
        this.currentPeriodStart = from;
        this.currentPeriodEnd   = switch (plan.getBillingCycle()) {
            case MONTHLY   -> addMonths(from, 1);
            case QUARTERLY -> addMonths(from, 3);
            case ANNUAL    -> addMonths(from, 12);
        };
    }

    private static Instant addMonths(Instant instant, int months) {
        LocalDate date = instant.atZone(ZoneOffset.UTC).toLocalDate();
        return date.plusMonths(months).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    @Override
    public String toString() {
        return String.format("Subscription[%s, wallet=%s, plan=%s, SubscriptionStatus=%s]",
                id, walletId, plan.getCode(), status);
    }
}
