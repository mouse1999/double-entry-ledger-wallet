package com.fintech.ledger.config;

import com.fintech.ledger.enums.BillingCycle;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.service.SubscriptionService;
import com.fintech.ledger.subscription.Plan;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.UUID;

/**
 * Registers the platform's plan catalogue on startup.
 *
 * Four tiers:
 *
 *   FREE     — $0/month.  5 transactions, $100 transfer limit, no FX, 1 wallet.
 *   STARTER  — $9.99/month.  100 tx, $500 limit, no FX, 1 wallet. 14-day trial.
 *   PRO      — $29.99/month. Unlimited tx, $10,000 limit, FX enabled, 3 wallets.
 *   BUSINESS — $99.99/month. Unlimited tx, $100,000 limit, FX, unlimited wallets.
 *
 * Plans are immutable once registered. To change pricing, register a new plan code
 * and migrate existing subscribers.
 */
@Configuration
public class PlatformPlans {

    @Bean
    ApplicationRunner registerPlans(SubscriptionService subscriptionService) {
        return args -> {

            // ── FREE tier ──────────────────────────────────────────────────────
            subscriptionService.registerPlan(
                    Plan.builder()
                            .code("FREE")
                            .id(UUID.randomUUID())
                            .name("Free")
                            .description("Get started — no credit card required")
                            .price(Money.zero("USD"))
                            .billingCycle(BillingCycle.MONTHLY)
                            .monthlyTransactionLimit(5)
                            .dailyTransferLimit(Money.of("100.00", "USD"))
                            .fxEnabled(false)
                            .active(true)
                            .multiWalletEnabled(false)
                            .maxWallets(1)
                            .build()
            );

            // ── STARTER tier ───────────────────────────────────────────────────
            subscriptionService.registerPlan(
                    Plan.builder()
                            .code("STARTER")
                            .id(UUID.randomUUID())
                            .name("Starter")
                            .description("For individuals — 14-day free trial")
                            .price(Money.of("9.99", "USD"))
                            .billingCycle(BillingCycle.MONTHLY)
                            .active(true)
                            .trialDays(14)
                            .monthlyTransactionLimit(100)
                            .dailyTransferLimit(Money.of("500.00", "USD"))
                            .fxEnabled(false)
                            .multiWalletEnabled(false)
                            .maxWallets(1)
                            .build()
            );

            // ── PRO tier ───────────────────────────────────────────────────────
            subscriptionService.registerPlan(
                    Plan.builder()
                            .code("PRO")
                            .id(UUID.randomUUID())
                            .name("Pro")
                            .description("For power users — unlimited transactions, FX access")
                            .price(Money.of("29.99", "USD"))
                            .billingCycle(BillingCycle.MONTHLY)
                            .active(true)
                            .trialDays(7)
                            .monthlyTransactionLimit(-1)           // unlimited
                            .dailyTransferLimit(Money.of("10000.00", "USD"))
                            .fxEnabled(true)
                            .multiWalletEnabled(true)
                            .maxWallets(3)
                            .build()
            );

            // ── BUSINESS tier ──────────────────────────────────────────────────
            subscriptionService.registerPlan(
                    Plan.builder()
                            .code("BUSINESS")
                            .id(UUID.randomUUID())
                            .name("Business")
                            .description("For teams — highest limits, unlimited wallets")
                            .price(Money.of("99.99", "USD"))
                            .billingCycle(BillingCycle.MONTHLY)
                            .trialDays(0)
                            .active(true)
                            .monthlyTransactionLimit(-1)           // unlimited
                            .dailyTransferLimit(Money.of("100000.00", "USD"))
                            .fxEnabled(true)
                            .multiWalletEnabled(true)
                            .maxWallets(-1)                        // unlimited
                            .build()
            );
        };
    }
}
