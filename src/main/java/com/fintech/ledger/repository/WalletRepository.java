package com.fintech.ledger.repository;

import com.fintech.ledger.entity.WalletEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for WalletEntity.
 *
 * Key design choices:
 *
 *   findByIdForUpdate — uses PESSIMISTIC_WRITE lock (SELECT FOR UPDATE).
 *     This replaces the in-memory ReentrantLock. When running multiple
 *     app instances behind a load balancer, the ReentrantLock only protects
 *     within one JVM. SELECT FOR UPDATE locks the row in the database,
 *     so all instances are serialised correctly.
 *
 *   existsByWalletIdAndReferenceId — idempotency check. Before posting a
 *     transaction, the service checks whether a row with this referenceId
 *     already exists for this wallet. If it does, the operation is a no-op
 *     and the original transaction is returned.
 *
 *   sumCreditsForWallet / sumDebitsForWallet — balance computation queries.
 *     The balance is NEVER stored — always derived from transaction rows.
 *     Equivalent to the double-entry ledger's SUM approach.
 */
public interface WalletRepository extends JpaRepository<WalletEntity, UUID> {

    List<WalletEntity> findByOwnerId(String ownerId);

    List<WalletEntity> findByOwnerIdAndCurrency(String ownerId, String currency);

    /**
     * Acquires a database-level exclusive row lock on the wallet row.
     * All other transactions that call this method for the same walletId
     * will block until the current transaction commits or rolls back.
     *
     * This is the production replacement for ReentrantLock:
     *   - Works across multiple JVM instances
     *   - Automatically released when the @Transactional method commits
     *   - Prevents overdraft races at the database level
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM WalletEntity w WHERE w.id = :id")
    Optional<WalletEntity> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Idempotency check — has this referenceId already been posted to this wallet?
     * Called inside the locked transaction before appending a new transaction row.
     */
    @Query("""
        SELECT COUNT(t) > 0
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
          AND t.referenceId = :referenceId
        """)
    boolean existsByWalletIdAndReferenceId(
            @Param("walletId") UUID walletId,
            @Param("referenceId") String referenceId
    );

    /**
     * Balance query — sum of all CREDIT amounts for a wallet.
     * Returns 0 if no transactions exist yet.
     */
    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
          AND t.side = 'CREDIT'
          AND t.currency = :currency
        """)
    java.math.BigDecimal sumCreditsForWallet(
            @Param("walletId") UUID walletId,
            @Param("currency") String currency
    );

    /**
     * Balance query — sum of all DEBIT amounts for a wallet.
     */
    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
          AND t.side = 'DEBIT'
          AND t.currency = :currency
        """)
    java.math.BigDecimal sumDebitsForWallet(
            @Param("walletId") UUID walletId,
            @Param("currency") String currency
    );
}
