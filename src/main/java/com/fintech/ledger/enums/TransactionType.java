package com.fintech.ledger.enums;

public enum TransactionType {

    DEPOSIT,        // cash in — bank transfer, card top-up
    WITHDRAWAL,     // cash out — to bank account
    PAYMENT_SENT,   // sent to another party
    PAYMENT_RECEIVED, // received from another party
    TRANSACTION_FEE,
    SERVICE_FEE,
    SUBSCRIPTION_FEE,// platform or processing fee
    REFUND,         // reversal of a previous payment
    FX_CONVERSION,  // currency exchange leg
    ADJUSTMENT      // manual correction
}
