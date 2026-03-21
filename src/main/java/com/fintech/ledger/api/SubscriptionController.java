package com.fintech.ledger.api;

import com.fintech.ledger.service.SubscriptionService;
import com.fintech.ledger.subscription.Plan;
import com.fintech.ledger.subscription.Subscription;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * REST API for the Subscription subsystem.
 *
 * Base path: /api/v1/subscriptions
 *
 * Endpoints:
 *   GET    /plans                        — list all active plans
 *   GET    /plans/{code}                 — get plan details
 *   POST   /wallets/{walletId}/subscribe — subscribe wallet to a plan
 *   GET    /wallets/{walletId}           — get wallet's current subscription
 *   POST   /wallets/{walletId}/change    — change to a different plan
 *   POST   /wallets/{walletId}/cancel    — cancel at period end
 *   POST   /wallets/{walletId}/terminate — immediately terminate
 *   POST   /wallets/{walletId}/reactivate— reactivate a suspended subscription
 *   POST   /wallets/{walletId}/bill      — manually trigger billing
 *   POST   /billing/run                 — run the billing cycle (admin)
 *   GET    /owner/{ownerId}             — all subscriptions for an owner
 *   GET    /{subscriptionId}            — get subscription by ID
 */
@RestController
@RequestMapping("/api/v1/subscriptions")
@Tag(name = "Subscriptions", description = "Platform plans and wallet subscription management")
public class SubscriptionController {

    private final SubscriptionService subscriptionService;

    public SubscriptionController(SubscriptionService subscriptionService) {
        this.subscriptionService = subscriptionService;
    }

    // ── Plans ──────────────────────────────────────────────────────────────────

    @GetMapping("/plans")
    @Operation(summary = "List all active plans available for subscription")
    public List<PlanResponse> listPlans() {
        return subscriptionService.listActivePlans().stream()
                .map(PlanResponse::from)
                .toList();
    }

    @GetMapping("/plans/{code}")
    @Operation(summary = "Get plan details by code")
    public PlanResponse getPlan(@PathVariable String code) {
        return PlanResponse.from(subscriptionService.findPlan(code));
    }

    // ── Subscription lifecycle ────────────────────────────────────────────────

    @PostMapping("/wallets/{walletId}/subscribe")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Subscribe a wallet to a plan")
    public SubscriptionResponse subscribe(
            @PathVariable UUID walletId,
            @Valid @RequestBody SubscribeRequest req) {
        return SubscriptionResponse.from(
                subscriptionService.subscribe(walletId, req.planCode()));
    }

    @GetMapping("/wallets/{walletId}")
    @Operation(summary = "Get the current subscription for a wallet")
    public SubscriptionResponse getSubscription(@PathVariable UUID walletId) {
        return SubscriptionResponse.from(
                subscriptionService.getSubscriptionForWallet(walletId));
    }

    @PostMapping("/wallets/{walletId}/change")
    @Operation(summary = "Change to a different plan (upgrade or downgrade)")
    public SubscriptionResponse changePlan(
            @PathVariable UUID walletId,
            @Valid @RequestBody SubscribeRequest req) {
        return SubscriptionResponse.from(
                subscriptionService.changePlan(walletId, req.planCode()));
    }

    @PostMapping("/wallets/{walletId}/cancel")
    @Operation(summary = "Cancel subscription at the end of the current billing period")
    public SubscriptionResponse cancel(@PathVariable UUID walletId) {
        return SubscriptionResponse.from(subscriptionService.cancel(walletId));
    }

    @PostMapping("/wallets/{walletId}/terminate")
    @Operation(summary = "Immediately terminate a subscription (admin)")
    public SubscriptionResponse terminate(@PathVariable UUID walletId) {
        return SubscriptionResponse.from(subscriptionService.terminate(walletId));
    }

    @PostMapping("/wallets/{walletId}/reactivate")
    @Operation(summary = "Reactivate a suspended subscription after resolving billing")
    public SubscriptionResponse reactivate(@PathVariable UUID walletId) {
        return SubscriptionResponse.from(subscriptionService.reactivate(walletId));
    }

    // ── Billing ────────────────────────────────────────────────────────────────

    @PostMapping("/wallets/{walletId}/bill")
    @Operation(summary = "Manually trigger a billing charge for a wallet")
    public BillingResultResponse billWallet(@PathVariable UUID walletId) {
        return BillingResultResponse.from(subscriptionService.billWallet(walletId));
    }

    @PostMapping("/billing/run")
    @Operation(summary = "Process the billing run for all due subscriptions (admin/scheduler)")
    public BillingRunResponse processBillingRun() {
        return BillingRunResponse.from(subscriptionService.processBillingRun());
    }

    // ── Queries ────────────────────────────────────────────────────────────────

    @GetMapping("/{subscriptionId}")
    @Operation(summary = "Get a subscription by ID")
    public SubscriptionResponse getById(@PathVariable UUID subscriptionId) {
        return SubscriptionResponse.from(subscriptionService.findSubscription(subscriptionId));
    }

    @GetMapping("/owner/{ownerId}")
    @Operation(summary = "List all subscriptions for an owner")
    public List<SubscriptionResponse> listByOwner(@PathVariable String ownerId) {
        return subscriptionService.findByOwner(ownerId).stream()
                .map(SubscriptionResponse::from)
                .toList();
    }

    // ── Request DTOs ───────────────────────────────────────────────────────────

    public record SubscribeRequest(@NotBlank String planCode) {}

    // ── Response DTOs ──────────────────────────────────────────────────────────

    public record PlanResponse(
            UUID id, String code, String name, String description,
            BigDecimal price, String currency, String billingCycle,
            boolean trialEnabled, int trialDays,
            int monthlyTransactionLimit, BigDecimal dailyTransferLimit,
            boolean fxEnabled, boolean multiWalletEnabled, int maxWallets) {
        static PlanResponse from(Plan p) {
            return new PlanResponse(
                    p.getId(), p.getCode(), p.getName(), p.getDescription(),
                    p.getPrice().getAmount(), p.getPrice().getCurrencyCode(),
                    p.getBillingCycle().name(),
                    p.isTrialEnabled(), p.getTrialDays(),
                    p.getMonthlyTransactionLimit(),
                    p.getDailyTransferLimit().getAmount(),
                    p.isFxEnabled(), p.isMultiWalletEnabled(), p.getMaxWallets());
        }
    }

    public record SubscriptionResponse(
            UUID id, UUID walletId, String ownerId,
            String planCode, String planName, String status,
            Instant subscribedAt, Instant trialEndsAt,
            Instant currentPeriodStart, Instant currentPeriodEnd,
            Instant cancelledAt, Instant lastBilledAt,
            int failedBillingAttempts, int transactionsThisPeriod,
            boolean accessible) {
        static SubscriptionResponse from(Subscription s) {
            return new SubscriptionResponse(
                    s.getId(), s.getWalletId(), s.getOwnerId(),
                    s.getPlan().getCode(), s.getPlan().getName(),
                    s.getStatus().name(),
                    s.getSubscribedAt(), s.getTrialEndsAt(),
                    s.getCurrentPeriodStart(), s.getCurrentPeriodEnd(),
                    s.getCancelledAt(), s.getLastBilledAt(),
                    s.getFailedBillingAttempts(), s.getTransactionsThisPeriod(),
                    s.isAccessible());
        }
    }

    public record BillingResultResponse(
            boolean success, UUID subscriptionId, String planCode,
            BigDecimal amountCharged, String currency,
            UUID transactionId, String failureReason) {
        static BillingResultResponse from(SubscriptionService.BillingResult r) {
            return new BillingResultResponse(
                    r.success(),
                    r.subscription().getId(),
                    r.subscription().getPlan().getCode(),
                    r.subscription().getPlan().getPrice().getAmount(),
                    r.subscription().getPlan().getPrice().getCurrencyCode(),
                    r.transaction() != null ? r.transaction().getId() : null,
                    r.failureReason());
        }
    }

    public record BillingRunResponse(
            int succeeded, int failed, int skipped, int total) {
        static BillingRunResponse from(SubscriptionService.BillingRunSummary s) {
            return new BillingRunResponse(s.succeeded(), s.failed(), s.skipped(), s.total());
        }
    }
}
