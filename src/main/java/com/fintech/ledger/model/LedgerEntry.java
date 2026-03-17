package com.fintech.ledger.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * A single debit or credit line within a JournalEntry.
 *
 * APPEND-ONLY: rows in this table are NEVER updated or deleted.
 * The current state of any account is always derived by summing its rows.
 *
 * The amount field is always positive — the side (DEBIT/CREDIT) encodes direction.
 */
@Entity
@Table(
    name = "ledger_entries",
    indexes = {
        @Index(name = "idx_le_account", columnList = "account_id"),
        @Index(name = "idx_le_journal", columnList = "journal_entry_id")
    }
)
public class LedgerEntry {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    // FIX #3: LAZY fetch on the parent to avoid N+1 when loading entry lists
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_entry_id", nullable = false, updatable = false)
    private JournalEntry journalEntry;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private Account account;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 6)
    private Side side;

    /**
     * NUMERIC(19,4): supports up to 999 trillion with 4 decimal places.
     * Always positive — direction is encoded in `side`.
     */
    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    /** JPA no-arg constructor */
    protected LedgerEntry() {}

    /**
     * Package-private: only JournalEntry may create lines.
     * FIX #10: constructor is in the same package as the test helper — accessible.
     */
    LedgerEntry(JournalEntry journalEntry, Account account, Side side, Money money) {
        if (money == null || !money.isPositive())
            throw new IllegalArgumentException(
                "LedgerEntry amount must be positive, got: " + money);
        if (!account.getCurrency().equalsIgnoreCase(money.getCurrencyCode()))
            throw new IllegalArgumentException(
                "Currency mismatch: account=" + account.getCurrency()
                + " but entry=" + money.getCurrencyCode());

        this.id           = UUID.randomUUID();
        this.journalEntry = journalEntry;
        this.account      = account;
        this.side         = side;
        this.amount       = money.getAmount();
        this.currency     = money.getCurrencyCode();
    }

    // ── Accessors ──────────────────────────────────────────────────────────────

    public UUID         getId()           { return id; }
    public JournalEntry getJournalEntry() { return journalEntry; }
    public Account      getAccount()      { return account; }
    public Side         getSide()         { return side; }
    public BigDecimal   getRawAmount()    { return amount; }
    public String       getCurrency()     { return currency; }

    public Money getAmount() {
        return Money.of(amount, currency);
    }

    // ── Identity ───────────────────────────────────────────────────────────────

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LedgerEntry e)) return false;
        return Objects.equals(id, e.id);
    }

    @Override
    public int hashCode() { return Objects.hashCode(id); }

    @Override
    public String toString() {
        return String.format("%-6s %s → %s", side, getAmount(), account.getCode());
    }
}
