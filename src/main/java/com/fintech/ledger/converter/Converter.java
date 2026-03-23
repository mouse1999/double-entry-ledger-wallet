package com.fintech.ledger.converter;

import com.fintech.ledger.entity.WalletEntity;
import com.fintech.ledger.entity.WalletTransactionEntity;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Wallet;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

public class Converter {

    /**
     * @param entity The wallet entity to convert
     * @param txProvider A function that takes a UUID and returns a list of transactions
     */
    public static Wallet toDomain(WalletEntity entity, Function<UUID, List<WalletTransactionEntity>> txProvider) {
        Money overdraftLimit = Money.of(entity.getOverdraftLimit(), entity.getCurrency());

        Wallet wallet = new Wallet(entity.getId(), entity.getOwnerId(),
                entity.getCurrency(), entity.getName(), overdraftLimit);

        // We "Apply" the function to get the data, then loop through it
        txProvider.apply(entity.getId()).forEach(tx ->
                wallet.replayTransaction(
                        tx.getId(), tx.getSide(),
                        Money.of(tx.getAmount(), tx.getCurrency()),
                        tx.getType(), tx.getDescription(),
                        tx.getReferenceId(), tx.getRelatedTxId()));

        if (entity.isClosed()) wallet.forceClose();
        return wallet;
    }
}