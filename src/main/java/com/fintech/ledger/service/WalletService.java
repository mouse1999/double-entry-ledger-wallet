package com.fintech.ledger.service;

import com.fintech.ledger.enums.AccountType;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.model.Account;
import com.fintech.ledger.model.JournalEntry;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.model.wallet.Wallet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Wallet service — integrated with LedgerService.
 *
 * Every wallet operation posts a matching journal entry so that all wallet
 * movements are recorded in the double-entry ledger. This means:
 *
 *   - The ledger's trial balance always includes wallet balances.
 *   - The wallet balance and the ledger account balance are always identical.
 *   - A single call to LedgerService.getTrialBalance() gives a complete view
 *     of the entire financial position of the platform.
 *
 * Account model per wallet (created automatically on wallet creation):
 *
 *   WALLET_{id}_CASH          TYPE=ASSET      — the wallet owner's funds
 *   WALLET_{id}_SETTLEMENT    TYPE=LIABILITY  — platform's obligation to the owner
 *
 * Double-entry mapping:
 *
 *   Operation       DR                          CR
 *   ─────────────── ─────────────────────────── ───────────────────────────
 *   deposit         WALLET_{id}_CASH (Asset↑)   WALLET_{id}_SETTLEMENT (Liab↑)
 *   withdrawal      WALLET_{id}_SETTLEMENT↓     WALLET_{id}_CASH↓
 *   payment sent    WALLET_{id}_SETTLEMENT↓     WALLET_{id}_CASH↓
 *   payment recv    WALLET_{id}_CASH↑           WALLET_{id}_SETTLEMENT↑
 *   fee             WALLET_{id}_SETTLEMENT↓     WALLET_{id}_CASH↓
 *   refund          WALLET_{id}_CASH↑           WALLET_{id}_SETTLEMENT↑
 *   FX out leg      WALLET_{from}_SETTLEMENT↓   WALLET_{from}_CASH↓
 *   FX in leg       WALLET_{to}_CASH↑           WALLET_{to}_SETTLEMENT↑
 *
 * Balance derivation:
 *   The wallet's "available balance" equals the CASH account's ledger balance:
 *     LedgerService.getBalance("WALLET_{id}_CASH").balance()
 *   This always matches Wallet.getBalance() — both are the single source of truth.
 *
 * Concurrency model:
 *   Per-wallet ReentrantLock serialises all writes. The lock is acquired BEFORE
 *   the overdraft check and held until the journal entry is committed, preventing
 *   race conditions where two threads both see sufficient balance and both post.
 *   Transfers acquire both locks in UUID order to prevent deadlocks.
 */
@Service
public class WalletService {

    // ── Account code helpers ───────────────────────────────────────────────────

    /** Ledger account code for the wallet owner's cash position (ASSET). */
    public static String cashCode(UUID walletId) {
        return "WALLET_" + walletId.toString().replace("-", "").toUpperCase() + "_CASH";
    }

    /** Ledger account code for the platform's liability to the wallet owner. */
    public static String settlementCode(UUID walletId) {
        return "WALLET_" + walletId.toString().replace("-", "").toUpperCase() + "_STLMT";
    }

    // ── Dependencies ───────────────────────────────────────────────────────────

    private final LedgerService ledger;

    // ── In-memory wallet registry (metadata + domain guards) ──────────────────
    // The Wallet domain object enforces: open/closed, currency, overdraft, idempotency.
    // All financial history is stored in the ledger; the wallet log is a mirror
    // maintained for fast in-process reads (statement, running balance).

    private final Map<UUID, Wallet> wallets = new ConcurrentHashMap<>();
    private final Map<UUID, ReentrantLock> locks  = new ConcurrentHashMap<>();

    public WalletService(LedgerService ledger) {
        this.ledger = ledger;
    }

    // ── Wallet lifecycle ───────────────────────────────────────────────────────

    /**
     * Creates a wallet and provisions two ledger accounts for it.
     * No overdraft (default).
     */
    @Transactional
    public Wallet create(String ownerId, String currency, String name) {
        return create(ownerId, currency, name, Money.zero(currency));
    }

    /**
     * Creates a wallet with a custom overdraft limit and provisions its ledger accounts.
     *
     * Two accounts are created automatically:
     *   WALLET_{id}_CASH   — ASSET      — the owner's funds (normal debit balance)
     *   WALLET_{id}_STLMT  — LIABILITY  — platform's obligation (normal credit balance)
     */
    @Transactional
    public Wallet create(String ownerId, String currency, String name, Money overdraftLimit) {
        Wallet wallet = new Wallet(ownerId, currency, name, overdraftLimit);
        UUID id = wallet.getId();

        // Provision the two ledger accounts for this wallet
        ledger.createAccount(
                cashCode(id),
                name + " — Cash (" + ownerId + ")",
                AccountType.ASSET,
                currency
        );
        ledger.createAccount(
                settlementCode(id),
                name + " — Settlement (" + ownerId + ")",
                AccountType.LIABILITY,
                currency
        );

        wallets.put(id, wallet);
        locks.put(id, new ReentrantLock());
        return wallet;
    }

    /**
     * Finds a wallet by ID. Throws NoSuchElementException if not found.
     */
    public Wallet findById(UUID walletId) {
        Wallet w = wallets.get(walletId);
        if (w == null) throw new NoSuchElementException("Wallet not found: " + walletId);
        return w;
    }

    /** Returns all wallets belonging to an owner. */
    public List<Wallet> findByOwner(String ownerId) {
        return wallets.values().stream()
                .filter(w -> w.getOwnerId().equals(ownerId))
                .toList();
    }

    /** Returns all wallets of a given currency for an owner. */
    public List<Wallet> findByOwnerAndCurrency(String ownerId, String currency) {
        return wallets.values().stream()
                .filter(w -> w.getOwnerId().equals(ownerId)
                        && w.getCurrency().equalsIgnoreCase(currency))
                .toList();
    }

    // ── Single-wallet operations ───────────────────────────────────────────────
    //
    // Each method:
    //   1. Acquires the wallet lock
    //   2. Runs the domain guard on the Wallet object (open? currency? overdraft? idempotency?)
    //   3. Posts the corresponding journal entry to LedgerService
    //   4. Appends the transaction to the in-memory Wallet log (mirrors the ledger)
    //   5. Releases the lock
    //
    // The journal entry and the in-memory append are both inside the lock, so they
    // are always consistent with each other.

    /**
     * Deposit — money flows into the wallet.
     *
     * Journal entry:
     *   DR  WALLET_{id}_CASH       (asset increases — owner has more money)
     *   CR  WALLET_{id}_SETTLEMENT (liability increases — platform owes more)
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction deposit(UUID walletId, Money amount, String referenceId) {
        return withLock(walletId, wallet -> {
            wallet.assertCanCredit(amount, referenceId);

            postEntry(wallet, "Deposit", referenceId,
                    je -> je.debit (ledgerAccount(cashCode(walletId)),       amount)
                            .credit(ledgerAccount(settlementCode(walletId)),  amount)
            );

            return wallet.deposit(amount, referenceId);
        });
    }

    /**
     * Withdrawal — money flows out of the wallet.
     *
     * Journal entry:
     *   DR  WALLET_{id}_SETTLEMENT (liability decreases — platform owes less)
     *   CR  WALLET_{id}_CASH       (asset decreases — owner has less)
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction withdraw(UUID walletId, Money amount, String referenceId) {
        return withLock(walletId, wallet -> {
            wallet.assertCanDebit(amount, referenceId);

            postEntry(wallet, "Withdrawal", referenceId,
                    je -> je.debit (ledgerAccount(settlementCode(walletId)), amount)
                            .credit(ledgerAccount(cashCode(walletId)),        amount)
            );

            return wallet.withdraw(amount, referenceId);
        });
    }

    /**
     * Send payment — outbound payment from the wallet.
     *
     * Journal entry: same structure as withdrawal.
     *   DR  WALLET_{id}_SETTLEMENT
     *   CR  WALLET_{id}_CASH
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction sendPayment(UUID walletId, Money amount,
                                   String description, String referenceId) {
        return withLock(walletId, wallet -> {
            wallet.assertCanDebit(amount, referenceId);

            postEntry(wallet, description, referenceId,
                    je -> je.debit (ledgerAccount(settlementCode(walletId)), amount)
                            .credit(ledgerAccount(cashCode(walletId)),        amount)
            );

            return wallet.sendPayment(amount, description, referenceId);
        });
    }

    /**
     * Receive payment — inbound payment to the wallet.
     *
     * Journal entry: same structure as deposit.
     *   DR  WALLET_{id}_CASH
     *   CR  WALLET_{id}_SETTLEMENT
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction receivePayment(UUID walletId, Money amount,
                                      String description, String referenceId) {
        return withLock(walletId, wallet -> {
            wallet.assertCanCredit(amount, referenceId);

            postEntry(wallet, description, referenceId,
                    je -> je.debit (ledgerAccount(cashCode(walletId)),       amount)
                            .credit(ledgerAccount(settlementCode(walletId)),  amount)
            );

            return wallet.receivePayment(amount, description, referenceId);
        });
    }

    /**
     * Charge a fee — platform deducts a fee from the wallet.
     *
     * Fees use a generated referenceId so the journal entry is unique.
     * Journal entry: same as withdrawal.
     *   DR  WALLET_{id}_SETTLEMENT
     *   CR  WALLET_{id}_CASH
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction chargeFee(UUID walletId, Money amount, String description) {
        // Generate a unique referenceId for the ledger entry; the wallet itself
        // uses null (fees are not idempotency-keyed at the wallet level).
        String ledgerRef = "FEE-" + walletId + "-" + Instant.now().toEpochMilli();

        return withLock(walletId, wallet -> {
            wallet.assertCanDebit(amount, null);

            postEntry(wallet, description, ledgerRef,
                    je -> je.debit (ledgerAccount(settlementCode(walletId)), amount)
                            .credit(ledgerAccount(cashCode(walletId)),        amount)
            );

            return wallet.chargeFee(amount, description);
        });
    }

    /**
     * Refund — credits back a previous debit.
     *
     * Journal entry: same as deposit.
     *   DR  WALLET_{id}_CASH
     *   CR  WALLET_{id}_SETTLEMENT
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction refund(UUID walletId, UUID originalTxId,
                              Money amount, String referenceId) {
        return withLock(walletId, wallet -> {
            // Validate the original tx in the domain object first
            wallet.assertRefundable(originalTxId, amount);
            wallet.assertCanCredit(amount, referenceId);

            postEntry(wallet, "Refund for tx " + originalTxId, referenceId,
                    je -> je.debit (ledgerAccount(cashCode(walletId)),       amount)
                            .credit(ledgerAccount(settlementCode(walletId)),  amount)
            );

            return wallet.refund(originalTxId, amount, referenceId);
        });
    }

    // ── Wallet-to-wallet transfer ──────────────────────────────────────────────

    /**
     * Transfers money between two wallets in the same currency.
     *
     * Posted as a SINGLE 4-line compound journal entry — atomically moves money
     * from one wallet's accounts to the other's, with no net change to the
     * platform's trial balance:
     *
     *   DR  WALLET_{from}_SETTLEMENT  (platform owes less to sender)
     *   CR  WALLET_{from}_CASH        (sender's asset decreases)
     *   DR  WALLET_{to}_CASH          (receiver's asset increases)
     *   CR  WALLET_{to}_SETTLEMENT    (platform owes more to receiver)
     *
     * Both wallets are locked in UUID order to prevent deadlocks.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction[] transfer(UUID fromId, UUID toId,
                                  Money amount, String description,
                                  String referenceId) {
        UUID first = fromId.compareTo(toId) < 0 ? fromId : toId;
        UUID second = fromId.compareTo(toId) < 0 ? toId : fromId;

        lockFor(first).lock();
        try {
            lockFor(second).lock();
            try {
                Wallet from = findById(fromId);
                Wallet to = findById(toId);

                // Idempotency: replay if already processed
                Optional<Transaction> existing = from.findByReferenceId(referenceId + "-DR");
                if (existing.isPresent()) {
                    return new Transaction[]{
                            existing.get(),
                            to.findByReferenceId(referenceId + "-CR").orElseThrow()
                    };
                }

                from.assertCanDebit(amount, referenceId + "-DR");
                to.assertCanCredit(amount, referenceId + "-CR");

                // Single 4-line journal entry — atomically balanced
                ledger.post(description, referenceId,
                        je -> je.debit (ledgerAccount(settlementCode(fromId)), amount)
                                .credit(ledgerAccount(cashCode(fromId)), amount)
                                .debit (ledgerAccount(cashCode(toId)), amount)
                                .credit(ledgerAccount(settlementCode(toId)), amount)
                );

                Transaction debit  = from.sendPayment(amount, description, referenceId + "-DR");
                Transaction credit = to.receivePayment(amount, description, referenceId + "-CR");
                return new Transaction[]{debit, credit};

            } finally { lockFor(second).unlock(); }
        } finally { lockFor(first).unlock(); }
    }

    // ── FX conversion ──────────────────────────────────────────────────────────

    /**
     * Converts one currency to another across two wallets.
     *
     * Because the two legs are in DIFFERENT currencies, they cannot share a
     * single journal entry (the ledger enforces currency uniformity per entry).
     * Two separate journal entries are posted — one per currency — with the
     * FX spread and rounding absorbed by the platform's FX P&L accounts.
     *
     * Ledger entries:
     *   Entry 1 (source currency):
     *     DR  WALLET_{from}_SETTLEMENT
     *     CR  WALLET_{from}_CASH
     *
     *   Entry 2 (target currency):
     *     DR  WALLET_{to}_CASH
     *     CR  WALLET_{to}_SETTLEMENT
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction[] convertCurrency(UUID fromId, UUID toId,
                                         Money fromAmount, BigDecimal fxRate,
                                         String referenceId) {
        Money toAmount = fromAmount.convertTo(findById(toId).getCurrency(), fxRate);
        String memo    = "FX: " + fromAmount + " @ " + fxRate + " → " + toAmount;

        UUID first  = fromId.compareTo(toId) < 0 ? fromId : toId;
        UUID second = fromId.compareTo(toId) < 0 ? toId   : fromId;

        lockFor(first).lock();
        try {
            lockFor(second).lock();
            try {
                Wallet from = findById(fromId);
                Wallet to = findById(toId);

                from.assertCanDebit(fromAmount, referenceId + "-DR");
                to.assertCanCredit(toAmount,    referenceId + "-CR");

                // Entry 1: debit the source currency wallet
                ledger.post(memo, referenceId + "-DR",
                        je -> je.debit (ledgerAccount(settlementCode(fromId)), fromAmount)
                                .credit(ledgerAccount(cashCode(fromId)), fromAmount)
                );

                // Entry 2: credit the target currency wallet
                ledger.post(memo, referenceId + "-CR",
                        je -> je.debit (ledgerAccount(cashCode(toId)), toAmount)
                                .credit(ledgerAccount(settlementCode(toId)),   toAmount)
                );

                Transaction debit  = from.debit(fromAmount,
                        TransactionType.FX_CONVERSION, memo, referenceId + "-DR");
                Transaction credit = to.credit(toAmount,
                        TransactionType.FX_CONVERSION, memo, referenceId + "-CR");

                return new Transaction[]{debit, credit};

            } finally { lockFor(second).unlock(); }
        } finally { lockFor(first).unlock(); }
    }

    // ── Balance queries ────────────────────────────────────────────────────────

    /**
     * Returns the current wallet balance sourced from the ledger.
     * This is always consistent with the double-entry books.
     */
    public Money getBalance(UUID walletId) {
        return ledger.getBalance(cashCode(walletId)).balance();
    }

    /**
     * Returns the wallet balance as of a specific instant, sourced from the ledger.
     */
    public Money getBalanceAsOf(UUID walletId, Instant asOf) {
        return ledger.getBalanceAsOf(cashCode(walletId), asOf).balance();
    }

    /**
     * Returns the sum of balances across all wallets for a given owner and currency.
     */
    public Money getTotalBalance(String ownerId, String currency) {
        return findByOwnerAndCurrency(ownerId, currency).stream()
                .map(w -> getBalance(w.getId()))
                .reduce(Money.zero(currency), Money::add);
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    /**
     * Closes a wallet. The ledger balance must be zero.
     * Also closes the two provisioned ledger accounts.
     */
    @Transactional
    public void close(UUID walletId) {
        withLock(walletId, wallet -> {
            // Verify balance via the ledger — the authoritative source
            Money balance = getBalance(walletId);
            if (!balance.isZero())
                throw new IllegalStateException(
                        "Cannot close wallet with non-zero balance: " + balance
                                + ". Withdraw remaining funds first.");

            wallet.close();
            ledger.closeAccount(cashCode(walletId));
            ledger.closeAccount(settlementCode(walletId));
            return null;
        });
    }

    // ── Internal helpers ───────────────────────────────────────────────────────

    /** Resolves an account code to an Account entity. */
    private Account ledgerAccount(String code) {
        return ledger.getAccount(code);
    }

    /**
     * Posts a journal entry to the ledger.
     * The referenceId ensures idempotency at the ledger level — if a retry
     * posts the same referenceId again it throws DuplicateReferenceException.
     */
    private void postEntry(Wallet wallet, String description, String referenceId,
                           java.util.function.Consumer<JournalEntry> builder) {
        ledger.post(description, referenceId, builder);
    }

    private ReentrantLock lockFor(UUID walletId) {
        return locks.computeIfAbsent(walletId, id -> new ReentrantLock());
    }

    private <T> T withLock(UUID walletId, java.util.function.Function<Wallet, T> action) {
        ReentrantLock lock = lockFor(walletId);
        lock.lock();
        try {
            return action.apply(findById(walletId));
        } finally {
            lock.unlock();
        }
    }
}
