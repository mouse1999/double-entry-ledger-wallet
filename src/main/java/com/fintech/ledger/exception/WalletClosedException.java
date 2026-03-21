package com.fintech.ledger.exception;

import java.util.UUID;

public class WalletClosedException extends RuntimeException {
    public WalletClosedException(UUID walletId) {
        super("Wallet is closed and does not accept transactions: " + walletId);
    }
}
