package com.fintech.ledger.model.wallet;

import com.fintech.ledger.enums.Side;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.model.Money;
import lombok.Getter;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An immutable, append-only record of a single wallet operation.
 *
 * This is the atomic unit of the wallet ledger. Transactions are NEVER
 * updated or deleted — the running balance is always derived by replaying
 * the log from the beginning (or from a snapshot + subsequent entries).
 *
 * Side encoding:
 *   CREDIT — money flowing INTO the wallet  (deposit, receive payment)
 *   DEBIT  — money flowing OUT OF the wallet (withdrawal, send payment, fee)
 *
 * The amount field is always positive. Direction is encoded in the side.
 */

@Getter
public final class Transaction {



    private final UUID id;
    private final UUID    walletId;
    private final Side side;
    private final Money amount;
    private final TransactionType type;
    private final String  description;
    private final String  referenceId;    // idempotency key — must be unique per wallet
    private final UUID    relatedTxId;    // linked transaction (e.g. refund → original)
    private final Instant createdAt;


    public Transaction(UUID walletId, Side side, Money amount, TransactionType type,
                String description, String referenceId, UUID relatedTxId) {
        if (!amount.isPositive())
            throw new IllegalArgumentException(
                    "Transaction amount must be positive, got: " + amount);

        this.id = UUID.randomUUID();
        this.walletId = Objects.requireNonNull(walletId,     "walletId");
        this.side = Objects.requireNonNull(side,         "side");
        this.amount = Objects.requireNonNull(amount,       "amount");
        this.type = Objects.requireNonNull(type,         "type");
        this.description = Objects.requireNonNull(description,  "description");
        this.referenceId = referenceId;  // nullable — null means no idempotency guard
        this.relatedTxId = relatedTxId;  // nullable
        this.createdAt = Instant.now();
    }

    /** Reconstruction constructor — used when loading a transaction from the database. */
   public Transaction(UUID id, UUID walletId, Side side, Money amount, TransactionType type,
                String description, String referenceId, UUID relatedTxId, Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.walletId = Objects.requireNonNull(walletId, "walletId");
        this.side = Objects.requireNonNull(side, "side");
        this.amount = Objects.requireNonNull(amount, "amount");
        this.type = Objects.requireNonNull(type, "type");
        this.description = Objects.requireNonNull(description, "description");
        this.referenceId = referenceId;
        this.relatedTxId = relatedTxId;
        this.createdAt   = Objects.requireNonNull(createdAt, "createdAt");
    }


    public boolean isCredit() { return side == Side.CREDIT; }
    public boolean isDebit()  { return side == Side.DEBIT; }

    @Override
    public String toString() {
        return String.format("[%s] %s %s — %s (ref=%s)",
                id, side, amount, description, referenceId);
    }
}
