package com.fintech.ledger.dtos.wallet;

public record TransferResponse(
        TransactionResponse debit, TransactionResponse credit) {}
