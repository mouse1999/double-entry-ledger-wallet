package com.fintech.ledger.entity;

import com.fintech.ledger.enums.SubscriptionStatus;
import com.fintech.ledger.subscription.Subscription;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity for a wallet subscription.
 *
 * Mutable fields (status, billing state, usage counter) are updated
 * directly on this entity by SubscriptionService. The @Version column
 * provides optimistic locking so concurrent billing attempts can't
 * both succeed on the same subscription.
 *
 * plan_code is stored as a plain String (not a FK to PlanEntity) so that
 * plan entities can evolve without breaking subscription history.
 */
@Entity
@Builder
@Table(
        name = "subscriptions",
        indexes = {
                @Index(name = "idx_sub_wallet",  columnList = "wallet_id", unique = true),
                @Index(name = "idx_sub_owner",   columnList = "owner_id"),
                @Index(name = "idx_sub_status",  columnList = "status"),
                @Index(name = "idx_sub_due",     columnList = "current_period_end")
        }
)
@AllArgsConstructor
@Getter

public class SubscriptionEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "wallet_id", nullable = false, unique = true)
    private UUID walletId;

    @Column(name = "owner_id", nullable = false, length = 255)
    private String ownerId;

    @Column(name = "plan_code", nullable = false, length = 100)
    private String planCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SubscriptionStatus status;

    // ── Timing ────────────────────────────────────────────────────────────────
    @Column(name = "subscribed_at", nullable = false, updatable = false)
    private Instant subscribedAt;

    @Column(name = "trial_ends_at")
    private Instant trialEndsAt;

    @Column(name = "current_period_start")
    private Instant currentPeriodStart;

    @Column(name = "current_period_end")
    private Instant currentPeriodEnd;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "terminated_at")
    private Instant terminatedAt;

    // ── Billing state ──────────────────────────────────────────────────────────
    @Column(name = "last_billed_at")
    private Instant lastBilledAt;

    @Column(name = "last_billing_tx_id")
    private UUID lastBillingTxId;

    @Column(name = "failed_billing_attempts", nullable = false)
    private int failedBillingAttempts;

    // ── Usage ─────────────────────────────────────────────────────────────────
    @Column(name = "transactions_this_period", nullable = false)
    private int transactionsThisPeriod;

    @Version
    private long version;

    /** JPA no-arg constructor */
    protected SubscriptionEntity() {}

    public static SubscriptionEntity from(Subscription sub) {
        return SubscriptionEntity.builder()
                .id(sub.getId())
                .walletId(sub.getWalletId())
                .ownerId(sub.getOwnerId())
                .planCode(sub.getPlan().getCode())
                .status(sub.getStatus())
                .subscribedAt(sub.getSubscribedAt())
                .trialEndsAt(sub.getTrialEndsAt())
                .currentPeriodStart(sub.getCurrentPeriodStart())
                .currentPeriodEnd(sub.getCurrentPeriodEnd())
                .cancelledAt(sub.getCancelledAt())
                .terminatedAt(sub.getTerminatedAt())
                .lastBilledAt(sub.getLastBilledAt())
                .lastBillingTxId(sub.getLastBillingTxId())
                .failedBillingAttempts(sub.getFailedBillingAttempts())
                .transactionsThisPeriod(sub.getTransactionsThisPeriod())
                .build();
    }

    public void syncFrom(Subscription sub) {
        this.status = sub.getStatus();
        this.trialEndsAt = sub.getTrialEndsAt();
        this.currentPeriodStart = sub.getCurrentPeriodStart();
        this.currentPeriodEnd = sub.getCurrentPeriodEnd();
        this.cancelledAt = sub.getCancelledAt();
        this.terminatedAt = sub.getTerminatedAt();
        this.lastBilledAt = sub.getLastBilledAt();
        this.lastBillingTxId = sub.getLastBillingTxId();
        this.failedBillingAttempts  = sub.getFailedBillingAttempts();
        this.transactionsThisPeriod = sub.getTransactionsThisPeriod();
    }

    private static String extractPlanCode(Subscription sub) {
        return sub.getPlan() != null ? sub.getPlan().getCode() : null;
    }

}
