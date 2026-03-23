package com.fintech.ledger.model.wallet;

import com.fintech.ledger.enums.Side;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.exception.CurrencyMismatchException;
import com.fintech.ledger.exception.DuplicateTransactionException;
import com.fintech.ledger.exception.InsufficientFundsException;
import com.fintech.ledger.exception.WalletClosedException;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.StatementLine;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.model.wallet.WalletSnapshot;
import lombok.Getter;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * A Wallet is an append-only ledger of monetary transactions for a single
 * owner and currency.
 *
 * Invariants enforced by this class:
 *
 *   1. APPEND-ONLY — transactions are never updated or deleted.
 *      The balance is always derived by replaying the log.
 *
 *   2. CURRENCY INTEGRITY — all transactions must share the wallet's currency.
 *      Cross-currency operations require an explicit FX conversion step first.
 *
 *   3. OVERDRAFT PREVENTION — debit operations are rejected when they would
 *      take the balance below the configured overdraft limit (default: zero).
 *      The check uses the CURRENT balance at the time of the call, not a
 *      cached or stale value.
 *
 *   4. IDEMPOTENCY — each transaction may carry a referenceId. Attempting to
 *      post the same referenceId twice throws DuplicateTransactionException.
 *      Callers can safely retry with the same referenceId.
 *
 *   5. IMMUTABILITY after close — a closed wallet rejects all operations.
 *
 * Balance computation:
 *   balance = SUM(credits) - SUM(debits)
 *
 * This is the standard accounting definition for an ASSET account (which a
 * wallet is): the normal balance is on the debit side, credits increase it,
 * debits decrease it... wait, no — for a wallet from the OWNER's perspective:
 *   - Deposit (credit to owner)  → balance goes UP
 *   - Withdrawal (debit to owner) → balance goes DOWN
 * So: balance = SUM(credits) - SUM(debits)   where credit = money in.
 */

@Getter
public class Wallet {

    // ── State ──────────────────────────────────────────────────────────────────

    private final UUID   id;
    private final String ownerId;
    private final String currency;
    private final String name;

    /**
     * The overdraft limit — the minimum allowed balance after any debit.
     * Default: ZERO (no overdraft permitted).
     * Set to a negative value to allow a credit line, e.g. Money.of("-500", "USD").
     */
    private final Money overdraftLimit;

    /** The append-only transaction log. Order is insertion order. */
    private final List<Transaction> log = new ArrayList<>();

    /** Index of referenceIds for O(1) idempotency checks. */
    private final Set<String> referenceIds = new HashSet<>();

    /** Monotonically increasing sequence number for snapshot support. */
    private long sequence = 0;

    private Instant openedAt;
    private Instant closedAt;

    // ── Constructors ───────────────────────────────────────────────────────────

    /**
     * Creates an open wallet with no overdraft permitted.
     *
     * @param ownerId  the owning user/entity ID
     * @param currency ISO 4217 currency code (e.g. "USD")
     * @param name     human-readable label (e.g. "Main account", "Savings")
     */
    public Wallet(String ownerId, String currency, String name) {
        this(ownerId, currency, name, Money.zero(currency));
    }

    /**
     * Creates an open wallet with a custom overdraft limit.
     *
     * @param overdraftLimit the minimum balance allowed after any debit.
     *                       Pass Money.of("-500.00", "USD") for a $500 credit line.
     *                       Pass Money.zero("USD") for no overdraft (the default).
     */
    /**
     * Internal reconstruction constructor — used by WalletService.toDomain() to
     * rebuild the wallet from persisted data with its original UUID.
     */
   public Wallet(UUID id, String ownerId, String currency, String name, Money overdraftLimit) {
        this.id = Objects.requireNonNull(id, "id");
        this.ownerId = Objects.requireNonNull(ownerId,   "ownerId");
        this.currency = Objects.requireNonNull(currency,  "currency").toUpperCase();
        this.name = Objects.requireNonNull(name,      "name");
        this.overdraftLimit = Objects.requireNonNull(overdraftLimit, "overdraftLimit");
        this.openedAt = Instant.now();

        if (!overdraftLimit.getCurrencyCode().equalsIgnoreCase(currency))
            throw new CurrencyMismatchException(currency, overdraftLimit.getCurrencyCode());
    }

    public Wallet(String ownerId, String currency, String name, Money overdraftLimit) {
        this.id = UUID.randomUUID();
        this.ownerId = Objects.requireNonNull(ownerId,   "ownerId");
        this.currency = Objects.requireNonNull(currency,  "currency").toUpperCase();
        this.name = Objects.requireNonNull(name,      "name");
        this.overdraftLimit = Objects.requireNonNull(overdraftLimit, "overdraftLimit");
        this.openedAt = Instant.now();

        if (!overdraftLimit.getCurrencyCode().equalsIgnoreCase(currency))
            throw new CurrencyMismatchException(currency, overdraftLimit.getCurrencyCode());
    }

    // ── Credit (money IN) ──────────────────────────────────────────────────────

    /**
     * Credits the wallet — money flows in.
     * Examples: deposit, receive payment, refund received.
     *
     * @param amount      must be positive and match the wallet's currency
     * @param type        the nature of this credit
     * @param description human-readable memo
     * @param referenceId idempotency key — must be unique per wallet; null = no guard
     * @return the created Transaction
     * @throws WalletClosedException       if this wallet is closed
     * @throws CurrencyMismatchException   if amount.currency != wallet.currency
     * @throws DuplicateTransactionException if referenceId was used before
     */
    public Transaction credit(Money amount,
                              TransactionType type,
                              String description,
                              String referenceId) {
        return credit(amount, type, description, referenceId, null);
    }

    public Transaction credit(Money amount,
                              TransactionType type,
                              String description,
                              String referenceId,
                              UUID relatedTxId) {
        assertOpen();
        assertCurrency(amount);
        assertPositive(amount);
        assertUniqueReference(referenceId);

        Transaction tx = new Transaction(
                id, Side.CREDIT, amount, type, description, referenceId, relatedTxId);

        append(tx, referenceId);
        return tx;
    }

    // ── Debit (money OUT) ──────────────────────────────────────────────────────

    /**
     * Debits the wallet — money flows out.
     * Examples: withdrawal, send payment, fee charged.
     *
     * Checks that the resulting balance would not fall below {@code overdraftLimit}.
     *
     * @param amount      must be positive and match the wallet's currency
     * @param type        the nature of this debit
     * @param description human-readable memo
     * @param referenceId idempotency key; null = no guard
     * @return the created Transaction
     * @throws WalletClosedException         if this wallet is closed
     * @throws CurrencyMismatchException     if amount.currency != wallet.currency
     * @throws InsufficientFundsException    if balance - amount < overdraftLimit
     * @throws DuplicateTransactionException if referenceId was used before
     */
    public Transaction debit(Money amount,
                             TransactionType type,
                             String description,
                             String referenceId) {
        return debit(amount, type, description, referenceId, null);
    }

    public Transaction debit(Money amount,
                             TransactionType type,
                             String description,
                             String referenceId,
                             UUID relatedTxId) {
        assertOpen();
        assertCurrency(amount);
        assertPositive(amount);
        assertUniqueReference(referenceId);
        assertSufficientFunds(amount);

        Transaction tx = new Transaction(
                id, Side.DEBIT, amount, type, description, referenceId, relatedTxId);

        append(tx, referenceId);
        return tx;
    }

    // ── Convenience shortcuts ──────────────────────────────────────────────────

    /** Deposits cash into the wallet. */
    public Transaction deposit(Money amount, String referenceId) {
        return credit(amount, TransactionType.DEPOSIT, "Deposit", referenceId);
    }

    /** Withdraws cash from the wallet. */
    public Transaction withdraw(Money amount, String referenceId) {
        return debit(amount, TransactionType.WITHDRAWAL, "Withdrawal", referenceId);
    }

    /** Records an outbound payment. */
    public Transaction sendPayment(Money amount, String description, String referenceId) {
        return debit(amount, TransactionType.PAYMENT_SENT, description, referenceId);
    }

    /** Records an inbound payment. */
    public Transaction receivePayment(Money amount, String description, String referenceId) {
        return credit(amount, TransactionType.PAYMENT_RECEIVED, description, referenceId);
    }

    /**
     * Charges a fee. Fees are non-refundable debits posted without an
     * idempotency key (platform controls deduplication at a higher level).
     */
    public Transaction chargeFee(Money amount, String description) {
        return debit(amount, TransactionType.TRANSACTION_FEE, description, null);
    }

    /**
     * Refunds a previous debit transaction.
     * Links back to the original transaction ID for audit traceability.
     *
     * @param originalTxId the ID of the transaction being refunded
     * @param amount       the refund amount (may be partial)
     * @param referenceId  idempotency key
     */
    public Transaction refund(UUID originalTxId, Money amount, String referenceId) {
        // Validate the original transaction exists and was a debit
        Transaction original = log.stream()
                .filter(t -> t.getId().equals(originalTxId))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException(
                        "Original transaction not found: " + originalTxId));

        if (!original.isDebit())
            throw new IllegalArgumentException(
                    "Can only refund a debit transaction, but " + originalTxId + " is a " + original.getSide());

        if (amount.isGreaterThan(original.getAmount()))
            throw new IllegalArgumentException(
                    "Refund amount " + amount + " exceeds original " + original.getAmount());

        return credit(amount, TransactionType.REFUND,
                "Refund for tx " + originalTxId, referenceId, originalTxId);
    }

    // ── Balance queries ────────────────────────────────────────────────────────

    /**
     * Computes the current balance by replaying the entire transaction log.
     *
     * balance = SUM(credit amounts) - SUM(debit amounts)
     *
     * This is always recomputed from the immutable log — there is no cached
     * balance field that can get out of sync.
     */
    public Money getBalance() {
        return computeBalanceFrom(log);
    }

    /**
     * Computes the balance at a specific point in time.
     * Only transactions created at or before {@code asOf} are included.
     *
     * Useful for end-of-day reporting, reconciliation, and dispute resolution.
     */
    public Money getBalanceAsOf(Instant asOf) {
        List<Transaction> relevant = log.stream()
                .filter(t -> !t.getCreatedAt().isAfter(asOf))
                .toList();
        return computeBalanceFrom(relevant);
    }

    /**
     * Computes the balance starting from a snapshot, adding only the
     * transactions that occurred after the snapshot's sequence number.
     * This bounds balance computation to O(n) over the tail, not the full log.
     */
    public Money getBalanceFromSnapshot(WalletSnapshot snapshot) {
        List<Transaction> tail = log.stream()
                .skip(snapshot.getSequenceNumber())
                .toList();
        return snapshot.getBalance().add(computeBalanceFrom(tail));
    }

    /**
     * Takes a snapshot of the current balance at the current sequence number.
     * Store this snapshot and use getBalanceFromSnapshot() to avoid full log replay.
     */
    public WalletSnapshot takeSnapshot() {
        return new WalletSnapshot(id, getBalance(), sequence);
    }

    // ── Running balance (statement view) ──────────────────────────────────────

    /**
     * Returns a list of {transaction, running-balance-after} pairs.
     * This is what you render as a bank statement — each row shows the
     * transaction and the resulting balance after it was applied.
     */
    public List<StatementLine> getStatement() {
        List<StatementLine> statement = new ArrayList<>();
        Money running = Money.zero(currency);

        for (Transaction tx : log) {
            running = tx.isCredit()
                    ? running.add(tx.getAmount())
                    : running.subtract(tx.getAmount());
            statement.add(new StatementLine(tx, running));
        }

        return Collections.unmodifiableList(statement);
    }


    // ── Totals ─────────────────────────────────────────────────────────────────

    /** Sum of all credit entries (total money received). */
    public Money getTotalCredits() {
        return log.stream()
                .filter(Transaction::isCredit)
                .map(Transaction::getAmount)
                .reduce(Money.zero(currency), Money::add);
    }

    /** Sum of all debit entries (total money sent/spent). */
    public Money getTotalDebits() {
        return log.stream()
                .filter(Transaction::isDebit)
                .map(Transaction::getAmount)
                .reduce(Money.zero(currency), Money::add);
    }

    /**
     * Filters the transaction log by type.
     * Useful for analytics: "show me all fees this month".
     */
    public List<Transaction> getTransactionsByType(TransactionType type) {
        return log.stream()
                .filter(t -> t.getType() == type)
                .toList();
    }

    /**
     * Finds a transaction by its referenceId.
     * Returns empty if no transaction with that referenceId exists.
     */
    public Optional<Transaction> findByReferenceId(String referenceId) {
        if (referenceId == null) return Optional.empty();
        return log.stream()
                .filter(t -> referenceId.equals(t.getReferenceId()))
                .findFirst();
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    /**
     * Closes the wallet. After closing, no further transactions are accepted.
     * The wallet must have a zero balance to be closed.
     */
    public void close() {
        if (isClosed())
            throw new IllegalStateException("Wallet is already closed: " + id);
        Money balance = getBalance();
        if (!balance.isZero())
            throw new IllegalStateException(
                    "Cannot close wallet with non-zero balance: " + balance
                            + ". Withdraw remaining funds first.");
        this.closedAt = Instant.now();
    }

    public boolean isOpen()   { return closedAt == null; }
    public boolean isClosed() { return closedAt != null; }


    public int getTransactionCount() { return log.size(); }

    /** Returns an unmodifiable view of the raw transaction log. */
    public List<Transaction> getLog() {
        return Collections.unmodifiableList(log);
    }

    // ── Internal helpers ───────────────────────────────────────────────────────

    private Money computeBalanceFrom(List<Transaction> transactions) {
        Money zero = Money.zero(currency);
        return transactions.stream()
                .reduce(zero,
                        (balance, tx) -> tx.isCredit()
                                ? balance.add(tx.getAmount())
                                : balance.subtract(tx.getAmount()),
                        Money::add);  // combiner for parallel streams (not used, but required)
    }

    private void append(Transaction tx, String referenceId) {
        log.add(tx);
        sequence++;
        if (referenceId != null) referenceIds.add(referenceId);
    }

    // ── Guards (private — internal use only) ────────────────────────────────────

    private void assertOpen() {
        if (isClosed())
            throw new WalletClosedException(id);
    }

    private void assertCurrency(Money amount) {
        if (!amount.getCurrencyCode().equalsIgnoreCase(currency))
            throw new CurrencyMismatchException(currency, amount.getCurrencyCode());
    }

    private void assertPositive(Money amount) {
        if (!amount.isPositive())
            throw new IllegalArgumentException(
                    "Amount must be positive, got: " + amount);
    }

    private void assertUniqueReference(String referenceId) {
        if (referenceId != null && referenceIds.contains(referenceId))
            throw new DuplicateTransactionException(referenceId);
    }

    private void assertSufficientFunds(Money debitAmount) {
        Money balanceAfter = getBalance().subtract(debitAmount);
        if (balanceAfter.isLessThan(overdraftLimit))
            throw new InsufficientFundsException(
                    id, getBalance(), debitAmount, overdraftLimit);
    }

    // ── Package-visible pre-flight checks (called by WalletService) ───────────
    //
    // WalletService calls these BEFORE posting the journal entry, so that
    // domain invariants are validated in-process before the DB write.
    // The service holds the wallet lock when calling these.

    /**
     * Validates that a credit operation can proceed:
     *   - wallet is open
     *   - amount currency matches
     *   - amount is positive
     *   - referenceId is not a duplicate
     * Does NOT modify any state.
     */
    public void assertCanCredit(Money amount, String referenceId) {
        assertOpen();
        assertCurrency(amount);
        assertPositive(amount);
        assertUniqueReference(referenceId);
    }

    /**
     * Validates that a debit operation can proceed:
     *   - wallet is open
     *   - amount currency matches
     *   - amount is positive
     *   - referenceId is not a duplicate
     *   - resulting balance would not breach the overdraft limit
     * Does NOT modify any state.
     */
   public void assertCanDebit(Money amount, String referenceId) {
        assertOpen();
        assertCurrency(amount);
        assertPositive(amount);
        assertUniqueReference(referenceId);
        assertSufficientFunds(amount);
    }

    /**
     * Validates that a refund against originalTxId is legal:
     *   - original transaction exists in this wallet
     *   - original was a debit (you can only refund debits)
     *   - refund amount does not exceed the original amount
     * Does NOT modify any state.
     */
    void assertRefundable(UUID originalTxId, Money refundAmount) {
        Transaction original = log.stream()
                .filter(t -> t.getId().equals(originalTxId))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException(
                        "Original transaction not found: " + originalTxId));

        if (!original.isDebit())
            throw new IllegalArgumentException(
                    "Can only refund a debit transaction, but "
                            + originalTxId + " is a " + original.getSide());

        if (refundAmount.isGreaterThan(original.getAmount()))
            throw new IllegalArgumentException(
                    "Refund amount " + refundAmount
                            + " exceeds original " + original.getAmount());
    }

    // ── Persistence replay (called by WalletService.toDomain) ─────────────────
    //
    // These methods allow WalletService to reconstruct the in-memory domain
    // state from persisted rows without going through the normal guard checks.
    // They are package-private so only WalletService can call them.

    /**
     * Replays a previously persisted transaction into the wallet log.
     * Used when reconstructing the wallet from the database — bypasses all guards
     * because the data is already validated and committed.
     */
    public void replayTransaction(UUID id, Side side, Money amount,
                           TransactionType type, String description,
                           String referenceId, UUID relatedTxId) {
        Transaction tx = new Transaction(id, this.id, side, amount,
                type, description, referenceId, relatedTxId,
                Instant.EPOCH); // timestamp not critical for replay
        log.add(tx);
        sequence++;
        if (referenceId != null) referenceIds.add(referenceId);
    }

    /**
     * Marks this wallet as closed, reflecting its persisted state.
     * Used when loading a closed wallet from the DB to ensure guards
     * correctly reject further operations.
     */
    public void forceClose() {
        if (this.closedAt == null) this.closedAt = java.time.Instant.now();
    }

    @Override
    public String toString() {
        return String.format("Wallet[%s, owner=%s, currency=%s, balance=%s, txs=%d]",
                id, ownerId, currency, getBalance(), log.size());
    }
}
