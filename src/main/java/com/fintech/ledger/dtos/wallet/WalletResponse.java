package com.fintech.ledger.dtos.wallet;

import com.fintech.ledger.model.wallet.Wallet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record WalletResponse(
        UUID id, String ownerId, String name, String currency,
        BigDecimal balance, BigDecimal overdraftLimit,
        String status, int transactionCount, Instant openedAt, Instant closedAt) {

    public static WalletResponse from(Wallet w) {
        return new WalletResponse(
                w.getId(), w.getOwnerId(), w.getName(), w.getCurrency(),
                w.getBalance().getAmount(),
                w.getOverdraftLimit().getAmount(),
                w.isOpen() ? "OPEN" : "CLOSED",
                w.getTransactionCount(),
                w.getOpenedAt(), w.getClosedAt());
    }
}
