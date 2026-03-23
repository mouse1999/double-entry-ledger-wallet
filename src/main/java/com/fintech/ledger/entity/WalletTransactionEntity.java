package com.fintech.ledger.entity;

import com.fintech.ledger.entity.WalletEntity;
import com.fintech.ledger.enums.Side;
import com.fintech.ledger.enums.TransactionType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity for a single wallet transaction row.
 *
 * APPEND-ONLY — rows are never updated or deleted after INSERT.
 * Balance is always derived by summing these rows:
 *   balance = SUM(amount WHERE side='CREDIT') - SUM(amount WHERE side='DEBIT')
 *
 * Amount is always stored as a positive BigDecimal. Direction is encoded in side.
 * Currency is stored on each row (denormalised from the wallet) so historical
 * queries remain correct even if the wallet definition changes.
 *
 * The DB-level immutability trigger (see schema-postgres.sql) enforces
 * the append-only rule at the database level, not just the application level.
 */
@RequiredArgsConstructor
//@NoArgsConstructor
@Getter
@Entity
@Table(
        name = "wallet_transactions",
        indexes = {
                @Index(name = "idx_wtx_wallet",    columnList = "wallet_id"),
                @Index(name = "idx_wtx_ref",       columnList = "reference_id"),
                @Index(name = "idx_wtx_created",   columnList = "created_at"),
                @Index(name = "idx_wtx_type",      columnList = "transaction_type"),
                @Index(name = "idx_wtx_related",   columnList = "related_tx_id")
        }
)
public class WalletTransactionEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    /** FK to the owning wallet — never null, never updated. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "wallet_id", nullable = false, updatable = false)
    private WalletEntity wallet;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 6)
    private Side side;

    /** Always positive. Direction is encoded in side. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    /** ISO 4217 currency code — denormalised for historical correctness. */
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_type", nullable = false, updatable = false, length = 20)
    private TransactionType type;

    @Column(nullable = false, updatable = false, length = 500)
    private String description;

    /**
     * Idempotency key — unique per wallet.
     * A UNIQUE constraint on (wallet_id, reference_id) prevents duplicate posting.
     */
    @Column(name = "reference_id", updatable = false, length = 255)
    private String referenceId;

    /**
     * Links refunds back to their original debit, and FX credit legs to their debit.
     * Nullable — most transactions have no related transaction.
     */
    @Column(name = "related_tx_id", updatable = false)
    private UUID relatedTxId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * Creates a new transaction row. Called by WalletService immediately before
     * the entity is saved to the database.
     */
    public WalletTransactionEntity(UUID id, WalletEntity wallet,
                                   Side side,
                                   BigDecimal amount, String currency,
                                   TransactionType type, String description,
                                   String referenceId, UUID relatedTxId) {
        this.id = id;
        this.wallet = wallet;
        this.side = side;
        this.amount = amount;
        this.currency = currency.toUpperCase();
        this.type = type;
        this.description = description;
        this.referenceId = referenceId;
        this.relatedTxId = relatedTxId;
        this.createdAt = Instant.now();
    }



    public boolean isCredit() { return side == Side.CREDIT; }
    public boolean isDebit()  { return side == Side.DEBIT; }
}
