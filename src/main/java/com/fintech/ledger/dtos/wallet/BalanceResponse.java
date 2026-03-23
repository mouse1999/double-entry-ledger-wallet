package com.fintech.ledger.dtos.wallet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record BalanceResponse(
        UUID walletId, String currency, BigDecimal balance,
        BigDecimal totalCredits, BigDecimal totalDebits, Instant asOf) {}
