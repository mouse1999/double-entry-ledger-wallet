package com.fintech.ledger.repository;

import com.fintech.ledger.model.ledger.JournalEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {

    Optional<JournalEntry> findByReferenceId(String referenceId);

    boolean existsByReferenceId(String referenceId);

    /**
     * Load posted entries in a date range, with lines eagerly fetched
     * to avoid N+1 when iterating over the result.
     */
    @Query("""
        SELECT DISTINCT je FROM JournalEntry je
        LEFT JOIN FETCH je.lines
        WHERE je.status = 'POSTED'
          AND je.postedAt BETWEEN :from AND :to
        ORDER BY je.postedAt ASC
        """)
    List<JournalEntry> findPostedBetween(
        @Param("from") Instant from,
        @Param("to")   Instant to
    );
}
