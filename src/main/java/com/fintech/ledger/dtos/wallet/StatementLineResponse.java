package com.fintech.ledger.dtos.wallet;

import com.fintech.ledger.model.wallet.StatementLine;

import java.math.BigDecimal;

public record StatementLineResponse(
        TransactionResponse transaction, BigDecimal balanceAfter, String currency) {
    public static StatementLineResponse from(StatementLine line) {
        return new StatementLineResponse(
                TransactionResponse.from(line.transaction()),
                line.balanceAfter().getAmount(),
                line.balanceAfter().getCurrencyCode());
    }
}
