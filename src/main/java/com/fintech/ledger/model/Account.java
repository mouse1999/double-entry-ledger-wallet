package com.fintech.ledger.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A ledger account.
 *
 * Accounts are NEVER deleted — only closed (soft delete via closedAt).
 * The actual balance is NOT stored here; it is always computed from
 * LedgerEntry records (append-only ledger pattern).
 */
@Entity
@Table(
    name = "accounts",
    indexes = {
        @Index(name = "idx_account_code", columnList = "code", unique = true)
    }
)
public class Account {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 100)
    private String code;

    @Column(nullable = false, length = 255)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AccountType type;

    /** ISO 4217 currency code, e.g. "USD" */
    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    /** null = open. Non-null = closed at this instant. */
    private Instant closedAt;

    /** JPA no-arg constructor */
    protected Account() {}

    public Account(String code, String name, AccountType type, String currency) {
        this.id        = UUID.randomUUID();
        this.code      = code.toUpperCase().trim();
        this.name      = name;
        this.type      = type;
        this.currency  = currency.toUpperCase().trim();
        this.createdAt = Instant.now();
    }

    // ── State ──────────────────────────────────────────────────────────────────

    public boolean isOpen()   { return closedAt == null; }
    public boolean isClosed() { return closedAt != null; }

    public void close() {
        if (isClosed())
            throw new IllegalStateException("Account already closed: " + code);
        this.closedAt = Instant.now();
    }

    // ── Getters ────────────────────────────────────────────────────────────────

    public UUID        getId()        { return id; }
    public String      getCode()      { return code; }
    public String      getName()      { return name; }
    public AccountType getType()      { return type; }
    public String      getCurrency()  { return currency; }
    public Instant     getCreatedAt() { return createdAt; }
    public Instant     getClosedAt()  { return closedAt; }

    // ── Identity ───────────────────────────────────────────────────────────────

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Account a)) return false;
        return Objects.equals(id, a.id);
    }

    @Override
    public int hashCode() { return Objects.hashCode(id); }

    @Override
    public String toString() {
        return "[" + code + "] " + name + " (" + type + ", " + currency + ")";
    }
}
