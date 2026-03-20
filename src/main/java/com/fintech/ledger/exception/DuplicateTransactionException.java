package com.fintech.ledger.exception;

public class DuplicateTransactionException extends RuntimeException {
    public DuplicateTransactionException(String referenceId) {
        super("A transaction with this referenceId already exists in this wallet: "
                + referenceId + ". This is an idempotent operation — "
                + "retrieve the original transaction instead of retrying.");
    }
}
