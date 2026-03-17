package com.fintech.ledger.model;

import com.fintech.ledger.exception.ImbalancedEntryException;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * The atomic unit of double-entry bookkeeping.
 *
 * Invariants enforced on post():
 *   1. At least two lines.
 *   2. SUM(debits) == SUM(credits) — the books must balance.
 *   3. All lines share the same currency.
 *   4. Once posted, IMMUTABLE. Corrections are made via reversal entries.
 *
 * Status flow:  DRAFT → POSTED → REVERSED
 */
@Entity
@Table(
    name = "journal_entries",
    indexes = {
        // FIX #2: column names must be DB column names (snake_case), not Java field names
        @Index(name = "idx_je_reference", columnList = "reference_id"),
        @Index(name = "idx_je_posted_at", columnList = "posted_at")
    }
)
public class JournalEntry {

    public enum Status { DRAFT, POSTED, REVERSED }

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 500)
    private String description;

    /**
     * Idempotency key — invoice ID, payment ID, etc.
     * Unique constraint prevents duplicate posting of the same business event.
     */
    @Column(name = "reference_id", unique = true, length = 255)
    private String referenceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "posted_at")
    private Instant postedAt;

    @Column(name = "reverses_entry_id")
    private UUID reversesEntryId;

    // FIX #3: LAZY fetch — eager on @OneToMany causes N+1 on collection loads.
    // Queries that need lines must JOIN FETCH explicitly.
    @OneToMany(
        mappedBy     = "journalEntry",
        cascade      = CascadeType.ALL,
        fetch        = FetchType.LAZY,
        orphanRemoval = true
    )
    @OrderBy("id ASC")
    private List<LedgerEntry> lines = new ArrayList<>();

    /** JPA no-arg constructor */
    protected JournalEntry() {}

    public JournalEntry(String description) {
        this(description, null);
    }

    public JournalEntry(String description, String referenceId) {
        this.id          = UUID.randomUUID();
        this.description = Objects.requireNonNull(description, "description must not be null");
        this.referenceId = referenceId;
        this.status      = Status.DRAFT;
        this.createdAt   = Instant.now();
    }

    // ── Builder-style line adders ──────────────────────────────────────────────

    public JournalEntry debit(Account account, Money amount) {
        assertDraft();
        lines.add(new LedgerEntry(this, account, Side.DEBIT, amount));
        return this;
    }

    public JournalEntry credit(Account account, Money amount) {
        assertDraft();
        lines.add(new LedgerEntry(this, account, Side.CREDIT, amount));
        return this;
    }

    // ── Posting ────────────────────────────────────────────────────────────────

    /**
     * Validates and finalises this journal entry.
     * After this call the entry is immutable — no more lines may be added.
     *
     * @throws IllegalStateException     if fewer than 2 lines or mixed currencies
     * @throws ImbalancedEntryException  if SUM(debits) != SUM(credits)
     */
    public void post() {
        assertDraft();

        if (lines.size() < 2)
            throw new IllegalStateException(
                "Journal entry requires at least 2 lines, has: " + lines.size());

        long distinctCurrencies = lines.stream()
            .map(l -> l.getAmount().getCurrencyCode())
            .distinct().count();
        if (distinctCurrencies > 1)
            throw new IllegalStateException(
                "All lines must share the same currency. "
                + "Multi-currency requires explicit conversion entries.");

        BigDecimal totalDebits  = sumSide(Side.DEBIT);
        BigDecimal totalCredits = sumSide(Side.CREDIT);

        if (totalDebits.compareTo(totalCredits) != 0)
            throw new ImbalancedEntryException(id, totalDebits, totalCredits);

        this.status   = Status.POSTED;
        this.postedAt = Instant.now();
    }

    // ── Reversal ───────────────────────────────────────────────────────────────

    /**
     * Creates a mirror entry that cancels this one.
     * FIX #11: status is set to REVERSED only after the reversal entry is fully built,
     * so the caller can still inspect lines before committing.
     * The caller is responsible for calling post() and saving the returned entry.
     */
    public JournalEntry createReversal(String reason) {
        if (status != Status.POSTED)
            throw new IllegalStateException(
                "Can only reverse a POSTED entry; current status: " + status);

        JournalEntry reversal = new JournalEntry(
            "REVERSAL: " + description + " — " + reason,
            "REV:" + id
        );
        reversal.reversesEntryId = this.id;

        for (LedgerEntry line : lines) {
            reversal.lines.add(new LedgerEntry(
                reversal,
                line.getAccount(),
                line.getSide().opposite(),   // flip every debit↔credit
                line.getAmount()
            ));
        }

        // Mark REVERSED only after the mirror entry is fully constructed
        this.status = Status.REVERSED;
        return reversal;
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private BigDecimal sumSide(Side side) {
        return lines.stream()
            .filter(l -> l.getSide() == side)
            .map(l -> l.getAmount().getAmount())
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void assertDraft() {
        if (status != Status.DRAFT)
            throw new IllegalStateException(
                "Cannot modify a " + status + " journal entry: " + id);
    }

    // ── Getters ────────────────────────────────────────────────────────────────

    public UUID               getId()              { return id; }
    public String             getDescription()     { return description; }
    public String             getReferenceId()     { return referenceId; }
    public Status             getStatus()          { return status; }
    public Instant            getCreatedAt()       { return createdAt; }
    public Instant            getPostedAt()        { return postedAt; }
    public UUID               getReversesEntryId() { return reversesEntryId; }

    /** Returns an unmodifiable view of the lines list. */
    public List<LedgerEntry> getLines() {
        return Collections.unmodifiableList(lines);
    }

    // ── Identity ───────────────────────────────────────────────────────────────

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof JournalEntry je)) return false;
        return Objects.equals(id, je.id);
    }

    @Override
    public int hashCode() { return Objects.hashCode(id); }
}
