package com.fintech.ledger.model.wallet;

import com.fintech.ledger.model.Money;

/**
 * A single line in a wallet statement: the transaction and the balance
 * that resulted from it.
 * */

public record StatementLine(Transaction transaction, Money balanceAfter) {
}
