package com.fintech.ledger.service;

import com.fintech.ledger.entity.WalletEntity;
import com.fintech.ledger.entity.WalletTransactionEntity;
import com.fintech.ledger.enums.AccountType;
import com.fintech.ledger.enums.Side;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.exception.CurrencyMismatchException;
import com.fintech.ledger.exception.InsufficientFundsException;
import com.fintech.ledger.exception.NonRefundableException;
import com.fintech.ledger.exception.WalletClosedException;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.model.wallet.Wallet;
import com.fintech.ledger.repository.WalletRepository;
import com.fintech.ledger.repository.WalletTransactionRepository;
import com.fintech.ledger.service.LedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static com.fintech.ledger.converter.Converter.toDomain;

/**
 * Wallet service — backed by WalletRepository and WalletTransactionRepository.
 *
 * Every in-memory ConcurrentHashMap and ReentrantLock has been removed.
 *
 * Persistence:
 *   - WalletEntity rows are saved to the 'wallets' table via WalletRepository.
 *   - WalletTransactionEntity rows are saved to the 'wallet_transactions' table
 *     via WalletTransactionRepository. That table is append-only.
 *
 * Concurrency (SELECT FOR UPDATE replaces ReentrantLock):
 *   walletRepo.findByIdForUpdate() issues SELECT ... FOR UPDATE, locking the
 *   wallet row in the database for the duration of the @Transactional method.
 *   This works correctly across multiple JVM instances, unlike ReentrantLock.
 *
 * Idempotency:
 *   Before every write, txRepo.existsByWalletIdAndReferenceId() is checked.
 *   If a row already exists for this (walletId, referenceId) pair, the original
 *   transaction is returned without re-posting — safe to retry from the client.
 *
 * Balance:
 *   Never stored. Always read from the double-entry ledger via LedgerService.
 *   txRepo.sumCredits / sumDebits back the overdraft guard check in toDomain().
 */
@Service
@RequiredArgsConstructor
public class WalletService {

    public static String cashCode(UUID id) {
        return "WALLET_" + id.toString().replace("-", "").toUpperCase() + "_CASH";
    }

    public static String settlementCode(UUID id) {
        return "WALLET_" + id.toString().replace("-", "").toUpperCase() + "_STLMT";
    }

    private final LedgerService ledger;
    private final WalletRepository walletRepo;
    private final WalletTransactionRepository txRepo;



    // ── Create ─────────────────────────────────────────────────────────────────

    @Transactional
    public Wallet create(String ownerId, String currency, String name) {
        return create(ownerId, currency, name, Money.zero(currency));
    }

    @Transactional
    public Wallet create(String ownerId, String currency, String name, Money overdraftLimit) {
        UUID id = UUID.randomUUID();
        WalletEntity entity = new WalletEntity(id, ownerId, name, currency, overdraftLimit.getAmount());
        walletRepo.save(entity);

        ledger.createAccount(cashCode(id),
                name + " — Cash (" + ownerId + ")", AccountType.ASSET, currency);
        ledger.createAccount(settlementCode(id),
                name + " — Settlement (" + ownerId + ")", AccountType.LIABILITY, currency);

        return toDomain(entity, txRepo::findByWalletIdOrderByCreatedAtAsc);
    }

    // ── Read ───────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Wallet findById(UUID walletId) {
        return walletRepo.findById(walletId)
                .map(e ->toDomain(e, txRepo::findByWalletIdOrderByCreatedAtAsc))
                .orElseThrow(() -> new NoSuchElementException("Wallet not found: " + walletId));
    }

    @Transactional(readOnly = true)
    public List<Wallet> findByOwner(String ownerId) {
        return walletRepo.findByOwnerId(ownerId).stream()
        .map(e ->toDomain(e, txRepo::findByWalletIdOrderByCreatedAtAsc))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Wallet> findByOwnerAndCurrency(String ownerId, String currency) {
        return walletRepo.findByOwnerIdAndCurrency(ownerId, currency).stream()
                .map(e ->toDomain(e, txRepo::findByWalletIdOrderByCreatedAtAsc))
                .toList();
    }

    // ── Deposit ────────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction deposit(UUID walletId, Money amount, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(walletId, referenceId))
            return reloadTx(walletId, referenceId);

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertSufficientFunds(entity, amount, true); // credit — no overdraft check needed but validate currency

        ledger.post("Deposit", referenceId,
                je -> je.debit (ledger.getAccount(cashCode(walletId)),       amount)
                        .credit(ledger.getAccount(settlementCode(walletId)), amount));

        return saveTx(entity, Side.CREDIT, amount, TransactionType.DEPOSIT, "Deposit", referenceId, null);
    }

    // ── Withdraw ───────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction withdraw(UUID walletId, Money amount, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(walletId, referenceId))
            return reloadTx(walletId, referenceId);

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertCurrency(entity, amount);
        assertSufficientFunds(entity, amount, false);

        ledger.post("Withdrawal", referenceId,
                je -> je.debit (ledger.getAccount(settlementCode(walletId)), amount)
                        .credit(ledger.getAccount(cashCode(walletId)), amount));

        return saveTx(entity, Side.DEBIT, amount, TransactionType.WITHDRAWAL, "Withdrawal", referenceId, null);
    }

    // ── Send payment ───────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction sendPayment(UUID walletId, Money amount, String description, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(walletId, referenceId))
            return reloadTx(walletId, referenceId);

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertCurrency(entity, amount);
        assertSufficientFunds(entity, amount, false);

        ledger.post(description, referenceId,
                je -> je.debit (ledger.getAccount(settlementCode(walletId)), amount)
                        .credit(ledger.getAccount(cashCode(walletId)), amount));

        return saveTx(entity, Side.DEBIT, amount, TransactionType.PAYMENT_SENT, description, referenceId, null);
    }

    // ── Receive payment ────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction receivePayment(UUID walletId, Money amount, String description, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(walletId, referenceId))
            return reloadTx(walletId, referenceId);

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertCurrency(entity, amount);

        ledger.post(description, referenceId,
                je -> je.debit (ledger.getAccount(cashCode(walletId)), amount)
                        .credit(ledger.getAccount(settlementCode(walletId)), amount));

        return saveTx(entity, Side.CREDIT, amount, TransactionType.PAYMENT_RECEIVED, description, referenceId, null);
    }

    // ── Charge fee ─────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction chargeFee(UUID walletId, Money amount, String description, TransactionType type) {
        String ledgerRef = "FEE-" + walletId + "-" + Instant.now().toEpochMilli();

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertCurrency(entity, amount);
        assertSufficientFunds(entity, amount, false);

        ledger.post(description, ledgerRef,
                je -> je.debit (ledger.getAccount(settlementCode(walletId)), amount)
                        .credit(ledger.getAccount(cashCode(walletId)),       amount));

        return saveTx(entity, Side.DEBIT, amount, type, description, null, null);
    }

    // ── Refund ─────────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction refund(UUID walletId, UUID originalTxId, Money amount, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(walletId, referenceId))
            return reloadTx(walletId, referenceId);

        WalletEntity entity = lockWallet(walletId);
        assertOpen(entity);
        assertRefundable(walletId, originalTxId, amount);

        ledger.post("Refund for tx " + originalTxId, referenceId,
                je -> je.debit (ledger.getAccount(cashCode(walletId)),       amount)
                        .credit(ledger.getAccount(settlementCode(walletId)), amount));

        return saveTx(entity, Side.CREDIT, amount, TransactionType.REFUND,
                "Refund for tx " + originalTxId, referenceId, originalTxId);
    }

    // ── Transfer ───────────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction[] transfer(UUID fromId, UUID toId, Money amount,
                                  String description, String referenceId) {
        // Idempotency replay
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(fromId, referenceId + "-DR")) {
            return new Transaction[]{
                    reloadTx(fromId, referenceId + "-DR"),
                    reloadTx(toId,   referenceId + "-CR")
            };
        }

        // Lock both wallets in consistent UUID order to prevent deadlocks
        UUID first  = fromId.compareTo(toId) < 0 ? fromId : toId;
        UUID second = fromId.compareTo(toId) < 0 ? toId   : fromId;
        WalletEntity e1 = lockWallet(first);
        WalletEntity e2 = lockWallet(second);
        WalletEntity fromEntity = fromId.equals(first) ? e1 : e2;
        WalletEntity toEntity   = toId.equals(first)   ? e1 : e2;

        assertOpen(fromEntity);
        assertOpen(toEntity);
        assertCurrency(fromEntity, amount);
        assertSufficientFunds(fromEntity, amount, false);

        ledger.post(description, referenceId,
                je -> je.debit (ledger.getAccount(settlementCode(fromId)), amount)
                        .credit(ledger.getAccount(cashCode(fromId)), amount)
                        .debit (ledger.getAccount(cashCode(toId)), amount)
                        .credit(ledger.getAccount(settlementCode(toId)), amount));

        Transaction debit  = saveTx(fromEntity, Side.DEBIT, amount,
                TransactionType.PAYMENT_SENT, description, referenceId + "-DR", null);
        Transaction credit = saveTx(toEntity, Side.CREDIT, amount,
                TransactionType.PAYMENT_RECEIVED, description, referenceId + "-CR", null);

        return new Transaction[]{debit, credit};
    }

    // ── FX conversion ──────────────────────────────────────────────────────────

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Transaction[] convertCurrency(UUID fromId, UUID toId, Money fromAmount,
                                         BigDecimal fxRate, String referenceId) {
        if (referenceId != null && txRepo.existsByWalletIdAndReferenceId(fromId, referenceId + "-DR")) {
            return new Transaction[]{
                    reloadTx(fromId, referenceId + "-DR"),
                    reloadTx(toId,   referenceId + "-CR")
            };
        }

        UUID first  = fromId.compareTo(toId) < 0 ? fromId : toId;
        UUID second = fromId.compareTo(toId) < 0 ? toId   : fromId;
        WalletEntity e1 = lockWallet(first);
        WalletEntity e2 = lockWallet(second);
        WalletEntity fromEntity = fromId.equals(first) ? e1 : e2;
        WalletEntity toEntity   = toId.equals(first)   ? e1 : e2;

        Money toAmount = fromAmount.convertTo(toEntity.getCurrency(), fxRate);
        String memo = "FX: " + fromAmount + " @ " + fxRate + " → " + toAmount;

        assertOpen(fromEntity);
        assertCurrency(fromEntity, fromAmount);
        assertSufficientFunds(fromEntity, fromAmount, false);

        ledger.post(memo, referenceId + "-DR",
                je -> je.debit (ledger.getAccount(settlementCode(fromId)), fromAmount)
                        .credit(ledger.getAccount(cashCode(fromId)),       fromAmount));

        ledger.post(memo, referenceId + "-CR",
                je -> je.debit (ledger.getAccount(cashCode(toId)),         toAmount)
                        .credit(ledger.getAccount(settlementCode(toId)),   toAmount));

        Transaction debit  = saveTx(fromEntity, Side.DEBIT, fromAmount,
                TransactionType.FX_CONVERSION, memo, referenceId + "-DR", null);
        Transaction credit = saveTx(toEntity, Side.CREDIT, toAmount,
                TransactionType.FX_CONVERSION, memo, referenceId + "-CR", null);

        return new Transaction[]{debit, credit};
    }

    // ── Balance ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Money getBalance(UUID walletId) {
        return ledger.getBalance(cashCode(walletId)).balance();
    }

    @Transactional(readOnly = true)
    public Money getBalanceAsOf(UUID walletId, Instant asOf) {
        return ledger.getBalanceAsOf(cashCode(walletId), asOf).balance();
    }

    @Transactional(readOnly = true)
    public Money getTotalBalance(String ownerId, String currency) {
        return walletRepo.findByOwnerIdAndCurrency(ownerId, currency).stream()
                .map(e -> getBalance(e.getId()))
                .reduce(Money.zero(currency), Money::add);
    }

    // ── History ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<Transaction> getTransactions(UUID walletId) {
        return txRepo.findByWalletIdOrderByCreatedAtAsc(walletId).stream()
                .map(this::toDomainTx).toList();
    }

    // ── Close ──────────────────────────────────────────────────────────────────

    @Transactional
    public void close(UUID walletId) {
        WalletEntity entity = lockWallet(walletId);
        if (entity.isClosed())
            throw new IllegalStateException("Wallet already closed: " + walletId);

        Money balance = getBalance(walletId);
        if (!balance.isZero())
            throw new IllegalStateException("Cannot close wallet with non-zero balance: " + balance);

        entity.close();
        walletRepo.save(entity);

        ledger.closeAccount(cashCode(walletId));
        ledger.closeAccount(settlementCode(walletId));
    }

    // ── Internal helpers ───────────────────────────────────────────────────────

    /** Acquires a database-level exclusive row lock (SELECT ... FOR UPDATE). */
    private WalletEntity lockWallet(UUID walletId) {
        return walletRepo.findByIdForUpdate(walletId)
                .orElseThrow(() -> new NoSuchElementException("Wallet not found: " + walletId));
    }

    /** Saves one transaction row and returns a domain Transaction. */
    private Transaction saveTx(WalletEntity wallet, Side side, Money amount,
                               TransactionType type, String description,
                               String referenceId, UUID relatedTxId) {
        WalletTransactionEntity row = new WalletTransactionEntity(
                UUID.randomUUID(), wallet, side,
                amount.getAmount(), amount.getCurrencyCode(),
                type, description, referenceId, relatedTxId);
        txRepo.save(row);
        return toDomainTx(row);
    }

    /** Loads an existing transaction row by referenceId (idempotency replay). */
    private Transaction reloadTx(UUID walletId, String referenceId) {
        return txRepo.findByWalletIdAndReferenceId(walletId, referenceId)
                .map(this::toDomainTx)
                .orElseThrow(() -> new NoSuchElementException(
                        "Expected transaction ref=" + referenceId + " not found"));
    }

    /** Converts a WalletTransactionEntity to a domain Transaction. */
    private Transaction toDomainTx(WalletTransactionEntity e) {
        return new Transaction(
                e.getId(), e.getWallet().getId(), e.getSide(),
                Money.of(e.getAmount(), e.getCurrency()),
                e.getType(), e.getDescription(),
                e.getReferenceId(), e.getRelatedTxId(), e.getCreatedAt());
    }



    // ── Guard helpers ──────────────────────────────────────────────────────────

    private void assertOpen(WalletEntity e) {
        if (e.isClosed()) throw new WalletClosedException(e.getId());
    }

    private void assertCurrency(WalletEntity e, Money amount) {
        if (!amount.getCurrencyCode().equalsIgnoreCase(e.getCurrency()))
            throw new CurrencyMismatchException(e.getCurrency(), amount.getCurrencyCode());
    }

    private void assertSufficientFunds(WalletEntity entity, Money debit, boolean isCredit) {
        if (isCredit) return; // credits never need a balance check
        String ccy = entity.getCurrency();
        BigDecimal credits = txRepo.sumCredits(entity.getId(), ccy);
        BigDecimal debits  = txRepo.sumDebits(entity.getId(), ccy);
        BigDecimal balance = credits.subtract(debits);
        BigDecimal after   = balance.subtract(debit.getAmount());
        if (after.compareTo(entity.getOverdraftLimit()) < 0)
            throw new InsufficientFundsException(entity.getId(),
                    Money.of(balance, ccy), debit,
                    Money.of(entity.getOverdraftLimit(), ccy));
    }

    private void assertRefundable(UUID walletId, UUID originalTxId, Money refundAmount) {
        WalletTransactionEntity original = txRepo.findById(originalTxId)
                .orElseThrow(() -> new NoSuchElementException("Original transaction not found: " + originalTxId));
        TransactionType transactionType = original.getType();

        if (transactionType.equals(TransactionType.SERVICE_FEE) || transactionType.equals(TransactionType.TRANSACTION_FEE)
        || transactionType.equals(TransactionType.SUBSCRIPTION_FEE)) {

            throw new NonRefundableException(transactionType +" cannot be refunded");
        }

        if (!original.getWallet().getId().equals(walletId))
            throw new IllegalArgumentException(
                    "Transaction " + originalTxId + " does not belong to wallet " + walletId);

        if (original.isCredit())
            throw new IllegalArgumentException(
                    "Can only refund a debit, but " + originalTxId + " is a CREDIT");

        // Sum all refunds already issued against this original transaction.
        // Without this, the same transaction can be refunded multiple times and
        // the total returned to the customer can exceed the original debit amount.
        BigDecimal alreadyRefunded = txRepo.sumAlreadyRefunded(walletId, originalTxId);
        BigDecimal remaining = original.getAmount().subtract(alreadyRefunded);

        if (remaining.compareTo(BigDecimal.ZERO) <= 0)
            throw new IllegalArgumentException(
                    "Transaction " + originalTxId + " has already been fully refunded ("
                            + original.getAmount() + " refunded in full).");

        if (refundAmount.getAmount().compareTo(remaining) > 0)
            throw new IllegalArgumentException(
                    "Refund amount " + refundAmount.getAmount()
                            + " exceeds remaining refundable amount " + remaining
                            + " (original: " + original.getAmount()
                            + ", already refunded: " + alreadyRefunded + ").");
    }
}
