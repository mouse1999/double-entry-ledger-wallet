package com.fintech.ledger.model.wallet;

import com.fintech.ledger.model.Money;
import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

/**
 * A point-in-time balance snapshot for a wallet.
 *
 * As the transaction log grows, replaying from the beginning to compute the
 * current balance becomes expensive. Snapshots are taken periodically — the
 * balance is computed from the snapshot balance plus any transactions posted
 * after the snapshot's sequence number.
 *
 * This is the "snapshot + tail" pattern, used in event-sourced systems to
 * bound the cost of state reconstruction.
 */

@Getter
public final class WalletSnapshot {

    private final UUID walletId;
    private final Money balance;
    private final long sequenceNumber; // last transaction included in this snapshot
    private final Instant takenAt;

    public WalletSnapshot(UUID walletId, Money balance, long sequenceNumber) {
        this.walletId = walletId;
        this.balance = balance;
        this.sequenceNumber = sequenceNumber;
        this.takenAt = Instant.now();
    }


}
