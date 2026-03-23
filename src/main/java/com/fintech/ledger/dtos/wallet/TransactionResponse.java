package com.fintech.ledger.dtos.wallet;

import com.fintech.ledger.model.wallet.Transaction;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(
        UUID id, UUID walletId, String side, String type,
        BigDecimal amount, String currency, String description,
        String referenceId, UUID relatedTxId, Instant createdAt) {
    public static TransactionResponse from(Transaction tx) {
        return new TransactionResponse(
                tx.getId(), tx.getWalletId(),
                tx.getSide().name(), tx.getType().name(),
                tx.getAmount().getAmount(), tx.getAmount().getCurrencyCode(),
                tx.getDescription(), tx.getReferenceId(),
                tx.getRelatedTxId(), tx.getCreatedAt());
    }
}
