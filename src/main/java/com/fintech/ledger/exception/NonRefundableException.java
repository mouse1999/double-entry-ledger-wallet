package com.fintech.ledger.exception;

public class NonRefundableException extends RuntimeException {
    public NonRefundableException(String s) {
        super(s);
    }
}
