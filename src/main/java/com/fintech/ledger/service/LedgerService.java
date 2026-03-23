package com.fintech.ledger.service;

import com.fintech.ledger.enums.AccountType;
import com.fintech.ledger.enums.Side;
import com.fintech.ledger.exception.AccountNotFoundException;
import com.fintech.ledger.exception.DuplicateReferenceException;
import com.fintech.ledger.model.*;
import com.fintech.ledger.model.ledger.*;
import com.fintech.ledger.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/**
 * Core ledger service — all public operations on accounts and journal entries.
 *
 * Design decisions:
 *  - Class-level @Transactional(readOnly=true) covers all query methods.
 *  - Mutation methods override with @Transactional(isolation=READ_COMMITTED).
 *  - post() accepts a Consumer<JournalEntry> so callers build compound entries
 *    without touching the persistence layer directly.
 *  - referenceId is the idempotency key: duplicate posting throws immediately.
 *  - Balances are NEVER stored — always computed from LedgerEntry rows.
 */
@Service
@Transactional(readOnly = true)
public class LedgerService {

    private final AccountRepository      accountRepo;
    private final JournalEntryRepository journalEntryRepo;
    private final LedgerEntryRepository  ledgerEntryRepo;

    public LedgerService(
            AccountRepository      accountRepo,
            JournalEntryRepository journalEntryRepo,
            LedgerEntryRepository  ledgerEntryRepo) {
        this.accountRepo      = accountRepo;
        this.journalEntryRepo = journalEntryRepo;
        this.ledgerEntryRepo  = ledgerEntryRepo;
    }

    // ── Account management ─────────────────────────────────────────────────────

    @Transactional
    public Account createAccount(String code, String name, AccountType type, String currency) {
        String upperCode = code.toUpperCase().trim();
        if (accountRepo.existsByCode(upperCode))
            throw new IllegalArgumentException("Account code already exists: " + upperCode);
        return accountRepo.save(new Account(code, name, type, currency));
    }

    public Account getAccount(String code) {
        return accountRepo.findByCode(code.toUpperCase().trim())
            .orElseThrow(() -> new AccountNotFoundException(code));
    }

    public List<Account> getAllAccounts() {
        return accountRepo.findAll();
    }

    @Transactional
    public Account closeAccount(String code) {
        Account account = getAccount(code);
        AccountBalance balance = getBalance(code);
        if (!balance.balance().isZero())
            throw new IllegalStateException(
                "Cannot close account with non-zero balance: " + balance.balance());
        account.close();
        return accountRepo.save(account);
    }

    // ── Journal entry posting ──────────────────────────────────────────────────

    /**
     * Post a journal entry built via a callback.
     *
     * Usage:
     * <pre>
     *   ledger.post("Pay invoice #42", "INV-42", je -> {
     *       je.debit(ap,   Money.of("500.00", "USD"));
     *       je.credit(cash, Money.of("500.00", "USD"));
     *   });
     * </pre>
     *
     * @param description  Human-readable description
     * @param referenceId  Idempotency key — must be globally unique; null = no idempotency
     * @param builder      Callback that adds debit/credit lines
     * @return The saved, posted JournalEntry
     * @throws DuplicateReferenceException if referenceId was used before
//     * @throws ImbalancedEntryException    if SUM(debits) != SUM(credits)
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public JournalEntry post(String description, String referenceId,
                             Consumer<JournalEntry> builder) {
        if (referenceId != null && journalEntryRepo.existsByReferenceId(referenceId))
            throw new DuplicateReferenceException(referenceId);

        JournalEntry entry = new JournalEntry(description, referenceId);
        builder.accept(entry);
        entry.post();   // enforces balance invariant — throws on violation

        return journalEntryRepo.save(entry);
    }

    /** Post without an idempotency key (use only for manual/correction entries). */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public JournalEntry post(String description, Consumer<JournalEntry> builder) {
        return post(description, null, builder);
    }

    /**
     * Convenience: simple two-account transfer.
     * Debits fromAccount and credits toAccount by amount.
     * FIX #12: no inner @Transactional needed — propagation=REQUIRED joins this transaction.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public JournalEntry transfer(String fromAccountCode, String toAccountCode,
                                 Money amount, String description, String referenceId) {
        Account from = getAccount(fromAccountCode);
        Account to   = getAccount(toAccountCode);

        // Validate same currency before creating the entry
        if (!from.getCurrency().equals(to.getCurrency()))
            throw new IllegalArgumentException(
                "Cannot transfer between different currencies: "
                + from.getCurrency() + " → " + to.getCurrency());

        if (referenceId != null && journalEntryRepo.existsByReferenceId(referenceId))
            throw new DuplicateReferenceException(referenceId);

        JournalEntry entry = new JournalEntry(description, referenceId);
        entry.debit(from, amount).credit(to, amount);
        entry.post();
        return journalEntryRepo.save(entry);
    }

    // ── Reversal ───────────────────────────────────────────────────────────────

    /**
     * Reverses a posted journal entry.
     * Creates a mirror entry (all debits↔credits swapped) and marks the
     * original as REVERSED.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public JournalEntry reverse(UUID journalEntryId, String reason) {
        JournalEntry original = journalEntryRepo.findById(journalEntryId)
            .orElseThrow(() -> new NoSuchElementException(
                "Journal entry not found: " + journalEntryId));

        // createReversal() marks original as REVERSED and builds the mirror
        JournalEntry reversal = original.createReversal(reason);
        reversal.post();

        journalEntryRepo.save(original);   // persist REVERSED status on original
        return journalEntryRepo.save(reversal);
    }

    // ── Balance queries ────────────────────────────────────────────────────────

    /** Current balance — computed from all posted entries. */
    public AccountBalance getBalance(String accountCode) {
        return computeBalance(getAccount(accountCode), null);
    }

    /** Balance as of a specific instant — for historical queries and reconciliation. */
    public AccountBalance getBalanceAsOf(String accountCode, Instant asOf) {
        return computeBalance(getAccount(accountCode), asOf);
    }

    private AccountBalance computeBalance(Account account, Instant asOf) {
        BigDecimal rawDebits;
        BigDecimal rawCredits;
        int count;

        if (asOf == null) {
            rawDebits  = ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.DEBIT);
            rawCredits = ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.CREDIT);
            count      = ledgerEntryRepo.countPostedByAccount(account.getId());
        } else {
            rawDebits  = ledgerEntryRepo.sumByAccountAndSideAsOf(account.getId(), Side.DEBIT,  asOf);
            rawCredits = ledgerEntryRepo.sumByAccountAndSideAsOf(account.getId(), Side.CREDIT, asOf);
            count      = 0;
        }

        String currency    = account.getCurrency();
        Money  totalDebits = Money.of(rawDebits,  currency);
        Money  totalCredits= Money.of(rawCredits, currency);
        Money  balance     = account.getType().signedBalance(totalDebits, totalCredits);

        return new AccountBalance(
            account, totalDebits, totalCredits, balance, count,
            asOf != null ? asOf : Instant.now()
        );
    }

    // ── Trial balance ──────────────────────────────────────────────────────────

    /**
     * Trial balance across all accounts in a given currency.
     * totalDebits MUST equal totalCredits — deviation signals an engine bug.
     */
    public TrialBalance getTrialBalance(String currency) {
        String cur = currency.toUpperCase().trim();

        List<AccountBalance> balances = accountRepo.findAll().stream()
            .filter(a -> a.getCurrency().equals(cur))
            .map(a -> computeBalance(a, null))
            .toList();

        Money totalDebits  = balances.stream()
            .map(AccountBalance::totalDebits)
            .reduce(Money.zero(cur), Money::add);

        Money totalCredits = balances.stream()
            .map(AccountBalance::totalCredits)
            .reduce(Money.zero(cur), Money::add);

        return new TrialBalance(balances, totalDebits, totalCredits, Instant.now());
    }

    // ── Audit trail ───────────────────────────────────────────────────────────

    public List<LedgerEntry> getAccountHistory(String accountCode) {
        return ledgerEntryRepo.findAccountHistory(getAccount(accountCode).getId());
    }

    public Optional<JournalEntry> findByReferenceId(String referenceId) {
        return journalEntryRepo.findByReferenceId(referenceId);
    }

    public List<JournalEntry> getEntriesBetween(Instant from, Instant to) {
        return journalEntryRepo.findPostedBetween(from, to);
    }
}
