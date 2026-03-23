package com.fintech.ledger.repository;


import com.fintech.ledger.entity.SubscriptionEntity;
import com.fintech.ledger.enums.SubscriptionStatus;
import com.fintech.ledger.subscription.Subscription;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for SubscriptionEntity.
 *
 * findByWalletIdForUpdate uses PESSIMISTIC_WRITE so billing operations
 * are serialised at the database level. Two billing threads cannot both
 * read the same subscription row and both decide to charge — the second
 * one blocks until the first commits.
 *
 * findAllDueForBilling finds subscriptions where:
 *   - status is ACTIVE
 *   - currentPeriodEnd has passed
 * These are the subscriptions the billing scheduler should renew.
 */
public interface SubscriptionRepository extends JpaRepository<SubscriptionEntity, UUID> {

    Optional<SubscriptionEntity> findByWalletId(UUID walletId);

    List<SubscriptionEntity> findByOwnerId(String ownerId);

    List<SubscriptionEntity> findByStatus(SubscriptionStatus status);

    /** Lock the row for billing — prevents concurrent double-billing. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SubscriptionEntity s WHERE s.walletId = :walletId")
    Optional<SubscriptionEntity> findByWalletIdForUpdate(@Param("walletId") UUID walletId);

    /**
     * Finds all ACTIVE subscriptions whose billing period has ended.
     * Called by the billing scheduler to collect subscriptions due for renewal.
     */
    @Query("""
        SELECT s FROM SubscriptionEntity s
        WHERE s.status = 'ACTIVE'
          AND s.currentPeriodEnd < :now
        """)
    List<SubscriptionEntity> findAllDueForBilling(@Param("now") Instant now);

    /**
     * Finds all TRIALING subscriptions whose trial has expired.
     * The billing scheduler transitions these to ACTIVE and bills immediately.
     */
    @Query("""
        SELECT s FROM SubscriptionEntity s
        WHERE s.status = 'TRIALING'
          AND s.trialEndsAt < :now
        """)
    List<SubscriptionEntity> findAllExpiredTrials(@Param("now") Instant now);

    /**
     * Counts active subscriptions for an owner (across all their wallets).
     * Used by plan-change and wallet-creation guards.
     */
    @Query("""
        SELECT COUNT(s) FROM SubscriptionEntity s
        WHERE s.ownerId = :ownerId
          AND s.status IN ('ACTIVE', 'TRIALING', 'PAST_DUE')
        """)
    long countActiveByOwnerId(@Param("ownerId") String ownerId);
}
