package com.fintech.ledger.repository;

import com.fintech.ledger.model.LedgerEntry;
import com.fintech.ledger.model.Side;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    /**
     * Sum all entries of a given side for an account (POSTED entries only).
     *
     * FIX #4: COALESCE(SUM(...), 0) returns Long/Integer from H2 when the table
     * is empty. Using 0.0 forces the result type to numeric so the BigDecimal
     * return type is consistent whether or not rows exist.
     */
    @Query("""
        SELECT COALESCE(SUM(le.amount), 0.0)
        FROM LedgerEntry le
        JOIN le.journalEntry je
        WHERE le.account.id = :accountId
          AND le.side       = :side
          AND je.status     = 'POSTED'
        """)
    BigDecimal sumByAccountAndSide(
        @Param("accountId") UUID accountId,
        @Param("side")      Side side
    );

    /**
     * Historical sum up to a point in time — for balance-as-of queries,
     * end-of-day snapshots, and reconciliation.
     */
    @Query("""
        SELECT COALESCE(SUM(le.amount), 0.0)
        FROM LedgerEntry le
        JOIN le.journalEntry je
        WHERE le.account.id = :accountId
          AND le.side       = :side
          AND je.status     = 'POSTED'
          AND je.postedAt  <= :asOf
        """)
    BigDecimal sumByAccountAndSideAsOf(
        @Param("accountId") UUID    accountId,
        @Param("side")      Side    side,
        @Param("asOf")      Instant asOf
    );

    /**
     * Full account history in posting order.
     * JOIN FETCH avoids lazy-load N+1 when callers iterate over entries.
     */
    @Query("""
        SELECT le FROM LedgerEntry le
        JOIN FETCH le.journalEntry je
        WHERE le.account.id = :accountId
          AND je.status     = 'POSTED'
        ORDER BY je.postedAt ASC, le.id ASC
        """)
    List<LedgerEntry> findAccountHistory(@Param("accountId") UUID accountId);

    /**
     * Count of posted entries for an account.
     * Used to populate entryCount on AccountBalance projections.
     */
    @Query("""
        SELECT COUNT(le)
        FROM LedgerEntry le
        JOIN le.journalEntry je
        WHERE le.account.id = :accountId
          AND je.status     = 'POSTED'
        """)
    int countPostedByAccount(@Param("accountId") UUID accountId);
}
