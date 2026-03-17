package com.fintech.ledger.exception;

public class DuplicateReferenceException extends RuntimeException {
    public DuplicateReferenceException(String referenceId) {
        super("A journal entry with this referenceId already exists: " + referenceId
              + " — idempotent: retrieve the original via findByReferenceId()");
    }
}
