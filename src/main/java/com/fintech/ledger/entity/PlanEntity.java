package com.fintech.ledger.entity;

import com.fintech.ledger.enums.BillingCycle;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.subscription.Plan;
import jakarta.persistence.*;
import lombok.Builder;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * JPA entity for a platform plan (the product catalogue).
 *
 * Plans are immutable once published — the code is the natural key.
 * Changing a plan's price or limits means registering a new plan code
 * and migrating subscribers.
 *
 * Money fields are stored as plain BigDecimal + currency columns (the
 * Money value object is not a JPA embeddable in this project).
 */
@NoArgsConstructor
@Entity
@Table(
        name = "plans",
        indexes = { @Index(name = "idx_plan_code", columnList = "code", unique = true) }
)
public class PlanEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 100)
    private String code;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 500)
    private String description;

    // ── Pricing ────────────────────────────────────────────────────────────────

    @Column(name = "price_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal priceAmount;

    @Column(name = "price_currency", nullable = false, length = 3)
    private String priceCurrency;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_cycle", nullable = false, length = 20)
    private BillingCycle billingCycle;

    @Column(name = "trial_enabled", nullable = false)
    private boolean trialEnabled;

    @Column(name = "trial_days", nullable = false)
    private int trialDays;

    // ── Feature limits ─────────────────────────────────────────────────────────

    @Column(name = "monthly_transaction_limit", nullable = false)
    private int monthlyTransactionLimit;  // -1 = unlimited

    @Column(name = "daily_transfer_limit_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal dailyTransferLimitAmount;

    @Column(name = "daily_transfer_limit_currency", nullable = false, length = 3)
    private String dailyTransferLimitCurrency;

    @Column(name = "fx_enabled", nullable = false)
    private boolean fxEnabled;

    @Column(name = "multi_wallet_enabled", nullable = false)
    private boolean multiWalletEnabled;

    @Column(name = "max_wallets", nullable = false)
    private int maxWallets;  // -1 = unlimited

    @Column(nullable = false)
    private boolean active;



    /** Creates a PlanEntity from a Plan domain object. */
    public static PlanEntity from(Plan plan) {
        PlanEntity e = new PlanEntity();
        e.id                         = plan.getId();
        e.code                       = plan.getCode();
        e.name                       = plan.getName();
        e.description                = plan.getDescription();
        e.priceAmount                = plan.getPrice().getAmount();
        e.priceCurrency              = plan.getPrice().getCurrencyCode();
        e.billingCycle               = plan.getBillingCycle();
        e.trialEnabled               = plan.isTrialEnabled();
        e.trialDays                  = plan.getTrialDays();
        e.monthlyTransactionLimit    = plan.getMonthlyTransactionLimit();
        e.dailyTransferLimitAmount   = plan.getDailyTransferLimit().getAmount();
        e.dailyTransferLimitCurrency = plan.getDailyTransferLimit().getCurrencyCode();
        e.fxEnabled                  = plan.isFxEnabled();
        e.multiWalletEnabled         = plan.isMultiWalletEnabled();
        e.maxWallets                 = plan.getMaxWallets();
        e.active                     = plan.isActive();
        return e;
    }

    /** Reconstructs the domain Plan from this entity. */
    public Plan toDomain() {
        return Plan.builder()
                .id(id)
                .code(code).
                name(name)
                .description(description)
                .price(Money.of(priceAmount, priceCurrency))
                .billingCycle(billingCycle)
                .trialDays(trialDays)
                .monthlyTransactionLimit(monthlyTransactionLimit)
                .dailyTransferLimit(Money.of(
                        dailyTransferLimitAmount, dailyTransferLimitCurrency))
                .fxEnabled(fxEnabled)
                .multiWalletEnabled(multiWalletEnabled)
                .maxWallets(maxWallets)
                .active(active)
                .build();
    }

    public void deactivate() { this.active = false; }
}
