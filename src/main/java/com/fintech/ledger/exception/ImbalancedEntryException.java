package com.fintech.ledger.exception;

import java.math.BigDecimal;
import java.util.UUID;

public class ImbalancedEntryException extends RuntimeException {
    public ImbalancedEntryException(UUID entryId, BigDecimal debits, BigDecimal credits) {
        super(String.format(
            "Journal entry %s is imbalanced: debits=%s credits=%s difference=%s",
            entryId, debits, credits, debits.subtract(credits)));
    }
}
