package com.fintech.ledger.repository;

import com.fintech.ledger.entity.WalletTransactionEntity;
import com.fintech.ledger.enums.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for WalletTransactionEntity.
 *
 * Transactions are APPEND-ONLY — this repository has no update or delete methods.
 * The DB-level immutability trigger (schema-postgres.sql) enforces this at
 * the database level, even against direct SQL.
 *
 * Balance queries duplicate the wallet's balance computation from the DB side,
 * which is faster than loading all transactions into memory for large wallets.
 *
 * Historical queries support point-in-time balance lookups for:
 *   - End-of-day reconciliation
 *   - Dispute resolution ("what was my balance on Jan 15?")
 *   - Subscription billing period rollups
 */
public interface WalletTransactionRepository extends JpaRepository<WalletTransactionEntity, UUID> {

    /** All transactions for a wallet, chronological order. */
    List<WalletTransactionEntity> findByWalletIdOrderByCreatedAtAsc(UUID walletId);

    /** Paginated transaction history. */
    Page<WalletTransactionEntity> findByWalletId(UUID walletId, Pageable pageable);

    /** Transactions by type (e.g. all FEE transactions this month). */
    List<WalletTransactionEntity> findByWalletIdAndType(UUID walletId, TransactionType type);

    /** Find by referenceId for idempotency retrieval. */
    Optional<WalletTransactionEntity> findByWalletIdAndReferenceId(UUID walletId, String referenceId);

    /** Check idempotency without loading the row. */
    boolean existsByWalletIdAndReferenceId(UUID walletId, String referenceId);

    // ── Balance computation queries ────────────────────────────────────────────

    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
          AND t.currency  = :currency
          AND t.side      = 'CREDIT'
        """)
    BigDecimal sumCredits(@Param("walletId") UUID walletId,
                          @Param("currency") String currency);

    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
          AND t.currency  = :currency
          AND t.side      = 'DEBIT'
        """)
    BigDecimal sumDebits(@Param("walletId") UUID walletId,
                         @Param("currency") String currency);

    // ── Historical balance (point-in-time) ────────────────────────────────────

    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id    = :walletId
          AND t.currency     = :currency
          AND t.side         = 'CREDIT'
          AND t.createdAt   <= :asOf
        """)
    BigDecimal sumCreditsAsOf(@Param("walletId") UUID walletId,
                              @Param("currency") String  currency,
                              @Param("asOf") Instant asOf);

    @Query("""
        SELECT COALESCE(SUM(t.amount), 0.0)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id    = :walletId
          AND t.currency     = :currency
          AND t.side         = 'DEBIT'
          AND t.createdAt   <= :asOf
        """)
    BigDecimal sumDebitsAsOf(@Param("walletId") UUID walletId,
                             @Param("currency") String  currency,
                             @Param("asOf") Instant asOf);

    // ── Distinct currencies ────────────────────────────────────────────────────

    /**
     * Returns the set of distinct currencies that have ever appeared in
     * this wallet's transaction log. Used to discover which pockets exist
     * in multi-currency wallets.
     */
    @Query("""
        SELECT DISTINCT t.currency
        FROM WalletTransactionEntity t
        WHERE t.wallet.id = :walletId
        """)
    List<String> findDistinctCurrenciesByWalletId(@Param("walletId") UUID walletId);

    // ── Period-range queries ───────────────────────────────────────────────────

    @Query("""
        SELECT t FROM WalletTransactionEntity t
        WHERE t.wallet.id   = :walletId
          AND t.createdAt  >= :from
          AND t.createdAt  <= :to
        ORDER BY t.createdAt ASC
        """)
    List<WalletTransactionEntity> findByWalletIdAndPeriod(
            @Param("walletId") UUID walletId,
            @Param("from") Instant from,
            @Param("to") Instant to
    );

    /** Count transactions since a given instant — for subscription usage tracking. */
    @Query("""
        SELECT COUNT(t)
        FROM WalletTransactionEntity t
        WHERE t.wallet.id   = :walletId
          AND t.createdAt  >= :since
        """)
    long countTransactionsSince(@Param("walletId") UUID walletId,
                                @Param("since") Instant since);


    @Query("""
    SELECT COALESCE(SUM(t.amount), 0.0)
    FROM WalletTransactionEntity t
    WHERE t.wallet.id    = :walletId
      AND t.relatedTxId  = :originalTxId
      AND t.type         = 'REFUND'
    """)
    BigDecimal sumAlreadyRefunded(UUID walletId, UUID originalTxId);
}
