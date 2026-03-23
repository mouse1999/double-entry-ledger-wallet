package com.fintech.ledger.exception;

public class PlanNotFoundException extends RuntimeException {
    public PlanNotFoundException(String code) {
        super("Plan not found: " + code);
    }
}
