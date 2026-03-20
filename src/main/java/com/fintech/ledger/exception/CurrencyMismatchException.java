package com.fintech.ledger.exception;

import java.util.Currency;

public class CurrencyMismatchException extends RuntimeException {
    public CurrencyMismatchException(String walletCurrency, String amountCurrency) {
        super("Currency mismatch: wallet is " + walletCurrency
                + " but transaction amount is " + amountCurrency
                + ". Convert to " + walletCurrency + " before posting.");
    }


    public CurrencyMismatchException(Currency a, Currency b) {
        super("Cannot mix currencies: " + a.getCurrencyCode()
                + " and " + b.getCurrencyCode()
                + ". Convert to a common currency first.");
    }
}
