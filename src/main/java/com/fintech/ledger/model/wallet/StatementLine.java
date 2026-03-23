package com.fintech.ledger.model.wallet;

import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Transaction;

public record StatementLine(Transaction transaction, Money balanceAfter) {}