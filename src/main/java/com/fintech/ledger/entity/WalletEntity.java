package com.fintech.ledger.entity;

import com.fintech.ledger.enums.WalletStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * JPA entity for a single-currency wallet.
 *
 * Separation of concerns:
 *   WalletEntity — persisted state (id, ownerId, currency, overdraftLimit, status, timestamps).
 *   WalletTransactionEntity — each transaction row, FK to WalletEntity.
 *
 * Domain invariants (overdraft, idempotency, currency check) are enforced
 * by WalletService before any entity is written. The entity itself is a
 * plain data holder — it does not re-validate.
 *
 * Balance is NEVER stored. It is always computed:
 *   SELECT SUM(amount) WHERE side = 'CREDIT' - SUM(amount) WHERE side = 'DEBIT'
 * This mirrors the double-entry ledger's append-only philosophy.
 */
@Getter
@NoArgsConstructor
//@RequiredArgsConstructor
@Entity
@Table(
        name = "wallets",
        indexes = {
                @Index(name = "idx_wallet_owner",    columnList = "owner_id"),
                @Index(name = "idx_wallet_currency", columnList = "currency"),
                @Index(name = "idx_wallet_owner_ccy",columnList = "owner_id,currency")
        }
)
public class WalletEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_id", nullable = false, length = 255)
    private String ownerId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 3)
    private String currency;

    /**
     * Overdraft limit stored as a plain BigDecimal.
     * Negative = credit line (e.g. -500.00 means $500 credit).
     * Zero = no overdraft (the default).
     */
    @Column(name = "overdraft_limit", nullable = false, precision = 19, scale = 4)
    private BigDecimal overdraftLimit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private WalletStatus status;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    /**
     * Version column for optimistic locking.
     * Prevents concurrent modifications from silently overwriting each other.
     */
    @Version
    private long version;

    /**
     * One-to-many relationship to transactions.
     * LAZY — only loaded when getTransactions() is explicitly called.
     * CascadeType.ALL — saving the wallet saves its transactions.
     */
    @OneToMany(mappedBy = "wallet", cascade = CascadeType.ALL,
            fetch = FetchType.LAZY, orphanRemoval = false)
    @OrderBy("createdAt ASC")
    private final List<WalletTransactionEntity> transactions = new ArrayList<>();

    public WalletEntity(UUID id, String ownerId, String name,
                        String currency, BigDecimal overdraftLimit) {
        this.id = id;
        this.ownerId = ownerId;
        this.name = name;
        this.currency = currency.toUpperCase();
        this.overdraftLimit = overdraftLimit;
        this.status = WalletStatus.OPEN;
        this.openedAt = Instant.now();
    }


    public boolean isOpen()   { return status == WalletStatus.OPEN; }
    public boolean isClosed() { return status == WalletStatus.CLOSED; }

    public void close() {
        this.status    = WalletStatus.CLOSED;
        this.closedAt  = Instant.now();
    }
}
