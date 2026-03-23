package com.fintech.ledger.service;

import com.fintech.ledger.enums.AccountType;
import com.fintech.ledger.enums.Side;
import com.fintech.ledger.exception.AccountNotFoundException;
import com.fintech.ledger.exception.DuplicateReferenceException;
import com.fintech.ledger.exception.ImbalancedEntryException;
import com.fintech.ledger.model.*;
import com.fintech.ledger.model.ledger.*;
import com.fintech.ledger.repository.AccountRepository;
import com.fintech.ledger.repository.JournalEntryRepository;
import com.fintech.ledger.repository.LedgerEntryRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pure Mockito unit test suite for LedgerService.
 *
 * Architecture:
 *   - AccountRepository      → @Mock
 *   - JournalEntryRepository → @Mock
 *   - LedgerEntryRepository  → @Mock
 *   - LedgerService          → @InjectMocks  (no Spring, no DB, no @Transactional)
 *
 * Every test stubs the exact repo calls that LedgerService makes, then
 * asserts on the returned domain objects and verifies call counts/arguments.
 *
 * Stub pattern used throughout:
 *   when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0))
 * — returns whatever the service passes in, so the returned object reflects
 *   the service's own construction logic.
 *
 * Groups:
 *   1.  Money arithmetic      — pure value-object tests, zero mocks needed
 *   2.  JournalEntry domain   — domain invariants, zero mocks needed
 *   3.  createAccount         — stub existsByCode + save
 *   4.  getAccount            — stub findByCode
 *   5.  Balance queries       — stub findByCode + sum queries + count
 *   6.  post()                — stub existsByReferenceId + save
 *   7.  transfer()            — stub findByCode x2 + existsByReferenceId + save
 *   8.  reverse()             — stub findById + save x2
 *   9.  Trial balance         — stub findAll + sum/count per account
 *  10.  Audit trail           — stub findByCode + findAccountHistory + findByReferenceId
 *  11.  closeAccount          — stub findByCode + sum/count (zero) + save
 *  12.  getAllAccounts         — stub findAll
 *  13.  Interaction counts    — verify no unexpected repo calls are made
 */
@ExtendWith(MockitoExtension.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LedgerServiceTest {

    // ── Mocked repositories ───────────────────────────────────────────────────
    @Mock private AccountRepository      accountRepo;
    @Mock private JournalEntryRepository journalEntryRepo;
    @Mock private LedgerEntryRepository  ledgerEntryRepo;

    // ── System under test (repos injected via constructor injection) ──────────
    @InjectMocks
    private LedgerService ledger;

    // ── Reusable domain fixtures (real Account objects, no DB) ────────────────
    private Account cashAccount;
    private Account revenueAccount;
    private Account expenseAccount;
    private Account equityAccount;
    private Account arAccount;

    @BeforeEach
    void setUp() {
        cashAccount    = new Account("CASH_T",   "Cash",                AccountType.ASSET,    "USD");
        revenueAccount = new Account("REV_T",    "Revenue",             AccountType.REVENUE,  "USD");
        expenseAccount = new Account("EXP_T",    "Expense",             AccountType.EXPENSE,  "USD");
        equityAccount  = new Account("EQUITY_T", "Owner Equity",        AccountType.EQUITY,   "USD");
        arAccount      = new Account("AR_T",     "Accounts Receivable", AccountType.ASSET,    "USD");
    }

    // ── Shared stub helpers ────────────────────────────────────────────────────

    /** Stub accountRepo.findByCode(UPPER_CODE) to return the given account. */
    private void stubFindByCode(String code, Account account) {
        when(accountRepo.findByCode(code.toUpperCase()))
                .thenReturn(Optional.of(account));
    }

    /** Stub DEBIT and CREDIT sums for an account to zero (fresh/empty account). */
    private void stubZeroBalance(Account account) {
        when(ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.DEBIT))
                .thenReturn(BigDecimal.ZERO);
        when(ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.CREDIT))
                .thenReturn(BigDecimal.ZERO);
        when(ledgerEntryRepo.countPostedByAccount(account.getId()))
                .thenReturn(0);
    }

    /** Stub DEBIT and CREDIT sums to specific string values, plus a non-zero count. */
    private void stubBalance(Account account, String debits, String credits) {
        when(ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.DEBIT))
                .thenReturn(new BigDecimal(debits));
        when(ledgerEntryRepo.sumByAccountAndSide(account.getId(), Side.CREDIT))
                .thenReturn(new BigDecimal(credits));
        when(ledgerEntryRepo.countPostedByAccount(account.getId()))
                .thenReturn(2);
    }

    /** Make journalEntryRepo.save() return its argument (pass-through). */
    private void stubJournalEntrySavePassThrough() {
        when(journalEntryRepo.save(any(JournalEntry.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    /** Make accountRepo.save() return its argument (pass-through). */
    private void stubAccountSavePassThrough() {
        when(accountRepo.save(any(Account.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    /**
     * Build a real, fully-posted JournalEntry using domain objects only.
     * Used in reversal tests to produce a realistic original entry.
     */
    private JournalEntry buildPostedEntry(String description, String refId,
                                          Account debitAcct, Account creditAcct,
                                          String amount) {
        JournalEntry je = new JournalEntry(description, refId);
        je.debit (debitAcct,  Money.of(amount, "USD"))
                .credit(creditAcct, Money.of(amount, "USD"));
        je.post();
        return je;
    }



    @Test
    @Order(1)
    @DisplayName("Money: 0.1 + 0.2 = exactly 0.30 — no floating-point error")
    void moneyAdditionIsExact() {
        Money sum = Money.of("0.10", "USD").add(Money.of("0.20", "USD"));

        assertThat(sum.getAmount()).isEqualByComparingTo(new BigDecimal("0.30"));
        assertThat(sum.toString()).isEqualTo("USD 0.30");
    }

    @Test
    @Order(2)
    @DisplayName("Money: adding different currencies throws IllegalArgumentException")
    void moneyCurrencyMismatchThrows() {
        assertThatThrownBy(() ->
                Money.of("100.00", "USD").add(Money.of("100.00", "EUR"))
        )
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Currency mismatch");
    }

    @Test
    @Order(3)
    @DisplayName("Money.ofCents: 1099 cents → USD 10.99")
    void moneyOfCents() {
        assertThat(Money.ofCents(1099, "USD").getAmount())
                .isEqualByComparingTo(new BigDecimal("10.99"));
    }

    @Test
    @Order(4)
    @DisplayName("Money.zero() produces isZero() == true")
    void moneyZeroFactory() {
        assertThat(Money.zero("USD").isZero()).isTrue();
    }

    @Test
    @Order(5)
    @DisplayName("Money.negate() and abs() round-trip correctly")
    void moneyNegateAbs() {
        Money m = Money.of("250.00", "USD");
        assertThat(m.negate().isNegative()).isTrue();
        assertThat(m.negate().abs()).isEqualTo(m);
    }



    @Test
    @Order(10)
    @DisplayName("JournalEntry: balanced entry posts and transitions to POSTED")
    void journalEntryPostsWhenBalanced() {
        JournalEntry je = new JournalEntry("Sale", "REF-001");
        je.debit (cashAccount,    Money.of("500.00", "USD"))
                .credit(revenueAccount, Money.of("500.00", "USD"));
        je.post();

        assertThat(je.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(je.getPostedAt()).isNotNull();
        assertThat(je.getLines()).hasSize(2);
    }

    @Test
    @Order(11)
    @DisplayName("JournalEntry: imbalanced entry throws ImbalancedEntryException on post()")
    void journalEntryImbalancedThrows() {
        JournalEntry je = new JournalEntry("Bad entry");
        je.debit (cashAccount,    Money.of("1000.00", "USD"))
                .credit(revenueAccount, Money.of( "999.00", "USD"));

        assertThatThrownBy(je::post)
                .isInstanceOf(ImbalancedEntryException.class)
                .hasMessageContaining("imbalanced");
    }

    @Test
    @Order(12)
    @DisplayName("JournalEntry: single-line entry throws on post() — needs at least 2 lines")
    void journalEntrySingleLineThrows() {
        JournalEntry je = new JournalEntry("One line only");
        je.debit(cashAccount, Money.of("100.00", "USD"));

        assertThatThrownBy(je::post)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 2 lines");
    }

    @Test
    @Order(13)
    @DisplayName("JournalEntry: zero-amount debit line throws IllegalArgumentException")
    void journalEntryZeroAmountThrows() {
        JournalEntry je = new JournalEntry("zero-test");

        assertThatThrownBy(() -> je.debit(cashAccount, Money.of("0.00", "USD")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive");
    }

    @Test
    @Order(14)
    @DisplayName("JournalEntry: negative-amount credit line throws IllegalArgumentException")
    void journalEntryNegativeAmountThrows() {
        JournalEntry je = new JournalEntry("neg-test");

        assertThatThrownBy(() -> je.credit(revenueAccount, Money.of("-50.00", "USD")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive");
    }

    @Test
    @Order(15)
    @DisplayName("JournalEntry: compound entry (2 debits + 1 credit) posts correctly")
    void journalEntryCompoundPosts() {
        Account ar2 = new Account("AR2_T", "AR 2", AccountType.ASSET, "USD");

        JournalEntry je = new JournalEntry("Split payment");
        je.debit (cashAccount,    Money.of("1000.00", "USD"))
                .debit (ar2,            Money.of( "500.00", "USD"))
                .credit(revenueAccount, Money.of("1500.00", "USD"));
        je.post();

        assertThat(je.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(je.getLines()).hasSize(3);
    }

    @Test
    @Order(16)
    @DisplayName("JournalEntry: mutating a POSTED entry throws immutability guard")
    void journalEntryImmutableAfterPost() {
        JournalEntry je = new JournalEntry("Immutable");
        je.debit (cashAccount,    Money.of("100.00", "USD"))
                .credit(revenueAccount, Money.of("100.00", "USD"));
        je.post();

        assertThatThrownBy(() -> je.debit(cashAccount, Money.of("50.00", "USD")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot modify");
    }

    @Test
    @Order(17)
    @DisplayName("JournalEntry: createReversal() on a DRAFT entry throws IllegalStateException")
    void journalEntryCannotReverseDraft() {
        JournalEntry draft = new JournalEntry("draft");

        assertThatThrownBy(() -> draft.createReversal("oops"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("POSTED");
    }


    @Test
    @Order(20)
    @DisplayName("createAccount: saves and returns account when code is unique")
    void createAccountSuccess() {
        when(accountRepo.existsByCode("CASH_T")).thenReturn(false);
        stubAccountSavePassThrough();

        Account result = ledger.createAccount("CASH_T", "Cash", AccountType.ASSET, "USD");

        assertThat(result.getCode()).isEqualTo("CASH_T");
        assertThat(result.getType()).isEqualTo(AccountType.ASSET);
        assertThat(result.getCurrency()).isEqualTo("USD");
        assertThat(result.isOpen()).isTrue();
        verify(accountRepo).save(any(Account.class));
    }

    @Test
    @Order(21)
    @DisplayName("createAccount: throws IllegalArgumentException when code already exists")
    void createAccountDuplicateCodeThrows() {
        when(accountRepo.existsByCode("CASH_T")).thenReturn(true);

        assertThatThrownBy(() ->
                ledger.createAccount("CASH_T", "Duplicate", AccountType.ASSET, "USD")
        )
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exists");

        verify(accountRepo, never()).save(any());
    }

    @Test
    @Order(22)
    @DisplayName("createAccount: code is upper-cased before the existence check and save")
    void createAccountCodeIsUppercased() {
        when(accountRepo.existsByCode("LOWERCASE")).thenReturn(false);
        stubAccountSavePassThrough();

        Account result = ledger.createAccount("lowercase", "Test", AccountType.ASSET, "USD");

        assertThat(result.getCode()).isEqualTo("LOWERCASE");
        verify(accountRepo).existsByCode("LOWERCASE");
    }



    @Test
    @Order(30)
    @DisplayName("getAccount: returns account when found by code")
    void getAccountFound() {
        stubFindByCode("CASH_T", cashAccount);

        Account result = ledger.getAccount("CASH_T");

        assertThat(result.getCode()).isEqualTo("CASH_T");
        verify(accountRepo).findByCode("CASH_T");
    }

    @Test
    @Order(31)
    @DisplayName("getAccount: throws AccountNotFoundException when code not found")
    void getAccountNotFound() {
        when(accountRepo.findByCode("MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ledger.getAccount("MISSING"))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("MISSING");
    }



    @Test
    @Order(40)
    @DisplayName("getBalance: ASSET account — balance = debits − credits = 700.00")
    void getBalanceAssetAccount() {
        stubFindByCode("CASH_T", cashAccount);
        stubBalance(cashAccount, "1000.00", "300.00");

        AccountBalance balance = ledger.getBalance("CASH_T");

        assertThat(balance.balance().getAmount()).isEqualByComparingTo("700.00");
        assertThat(balance.totalDebits().getAmount()).isEqualByComparingTo("1000.00");
        assertThat(balance.totalCredits().getAmount()).isEqualByComparingTo("300.00");
        assertThat(balance.isNormalBalance()).isTrue();
    }

    @Test
    @Order(41)
    @DisplayName("getBalance: REVENUE account — balance = credits − debits = 5000.00")
    void getBalanceRevenueAccount() {
        stubFindByCode("REV_T", revenueAccount);
        stubBalance(revenueAccount, "0.00", "5000.00");

        AccountBalance balance = ledger.getBalance("REV_T");

        assertThat(balance.balance().getAmount()).isEqualByComparingTo("5000.00");
        assertThat(balance.totalCredits().getAmount()).isEqualByComparingTo("5000.00");
        assertThat(balance.totalDebits().getAmount()).isEqualByComparingTo("0.00");
        assertThat(balance.isNormalBalance()).isTrue();
    }

    @Test
    @Order(42)
    @DisplayName("getBalance: fresh account returns all-zero balance")
    void getBalanceFreshAccount() {
        stubFindByCode("CASH_T", cashAccount);
        stubZeroBalance(cashAccount);

        AccountBalance balance = ledger.getBalance("CASH_T");

        assertThat(balance.balance().isZero()).isTrue();
        assertThat(balance.totalDebits().isZero()).isTrue();
        assertThat(balance.totalCredits().isZero()).isTrue();
        assertThat(balance.entryCount()).isZero();
    }

    @Test
    @Order(43)
    @DisplayName("getBalance: EXPENSE account balance increases with debits")
    void getBalanceExpenseAccount() {
        stubFindByCode("EXP_T", expenseAccount);
        stubBalance(expenseAccount, "2500.00", "0.00");

        AccountBalance balance = ledger.getBalance("EXP_T");

        assertThat(balance.balance().getAmount()).isEqualByComparingTo("2500.00");
        assertThat(balance.isNormalBalance()).isTrue();
    }

    @Test
    @Order(44)
    @DisplayName("getBalance: EQUITY account normal balance is the credit side")
    void getBalanceEquityAccount() {
        stubFindByCode("EQUITY_T", equityAccount);
        stubBalance(equityAccount, "0.00", "3000.00");

        AccountBalance balance = ledger.getBalance("EQUITY_T");

        assertThat(balance.balance().getAmount()).isEqualByComparingTo("3000.00");
        assertThat(balance.isNormalBalance()).isTrue();
    }

    @Test
    @Order(45)
    @DisplayName("getBalanceAsOf: calls asOf repo variants, NOT the current sum variants")
    void getBalanceAsOf() {
        Instant pastInstant = Instant.now().minusSeconds(3600);
        stubFindByCode("CASH_T", cashAccount);

        when(ledgerEntryRepo.sumByAccountAndSideAsOf(cashAccount.getId(), Side.DEBIT, pastInstant))
                .thenReturn(new BigDecimal("500.00"));
        when(ledgerEntryRepo.sumByAccountAndSideAsOf(cashAccount.getId(), Side.CREDIT, pastInstant))
                .thenReturn(new BigDecimal("0.00"));

        AccountBalance balance = ledger.getBalanceAsOf("CASH_T", pastInstant);

        assertThat(balance.balance().getAmount()).isEqualByComparingTo("500.00");
        assertThat(balance.asOf()).isEqualTo(pastInstant);

        verify(ledgerEntryRepo).sumByAccountAndSideAsOf(cashAccount.getId(), Side.DEBIT,  pastInstant);
        verify(ledgerEntryRepo).sumByAccountAndSideAsOf(cashAccount.getId(), Side.CREDIT, pastInstant);
        verify(ledgerEntryRepo, never()).sumByAccountAndSide(any(), any());
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 6. post() — stubs: existsByReferenceId, journalEntryRepo.save
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(50)
    @DisplayName("post: saves POSTED entry with correct status and referenceId")
    void postSavesBalancedEntry() {
        when(journalEntryRepo.existsByReferenceId("REF-001")).thenReturn(false);
        stubJournalEntrySavePassThrough();

        JournalEntry result = ledger.post("Test sale", "REF-001", je ->
                je.debit (cashAccount,    Money.of("1000.00", "USD"))
                        .credit(revenueAccount, Money.of("1000.00", "USD"))
        );

        assertThat(result.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(result.getReferenceId()).isEqualTo("REF-001");
        assertThat(result.getPostedAt()).isNotNull();
        assertThat(result.getLines()).hasSize(2);
        verify(journalEntryRepo).save(any(JournalEntry.class));
    }

    @Test
    @Order(51)
    @DisplayName("post: throws DuplicateReferenceException without saving when referenceId already used")
    void postDuplicateReferenceIdThrows() {
        when(journalEntryRepo.existsByReferenceId("REF-DUP")).thenReturn(true);

        assertThatThrownBy(() ->
                ledger.post("Duplicate", "REF-DUP", je ->
                        je.debit (cashAccount,    Money.of("100.00", "USD"))
                                .credit(revenueAccount, Money.of("100.00", "USD"))
                )
        )
                .isInstanceOf(DuplicateReferenceException.class)
                .hasMessageContaining("REF-DUP");

        verify(journalEntryRepo, never()).save(any());
    }

    @Test
    @Order(52)
    @DisplayName("post: null referenceId skips existsByReferenceId check entirely")
    void postNullReferenceIdSkipsCheck() {
        stubJournalEntrySavePassThrough();

        ledger.post("Manual entry", (String) null, je ->
                je.debit (cashAccount,    Money.of("100.00", "USD"))
                        .credit(revenueAccount, Money.of("100.00", "USD"))
        );

        verify(journalEntryRepo, never()).existsByReferenceId(any());
        verify(journalEntryRepo).save(any(JournalEntry.class));
    }

    @Test
    @Order(53)
    @DisplayName("post: imbalanced entry throws before save is ever called")
    void postImbalancedEntryNeverSaves() {
        when(journalEntryRepo.existsByReferenceId("REF-BAD")).thenReturn(false);

        assertThatThrownBy(() ->
                ledger.post("Imbalanced", "REF-BAD", je ->
                        je.debit (cashAccount,    Money.of("1000.00", "USD"))
                                .credit(revenueAccount, Money.of( "999.00", "USD"))
                )
        ).isInstanceOf(ImbalancedEntryException.class);

        verify(journalEntryRepo, never()).save(any());
    }

    @Test
    @Order(54)
    @DisplayName("post: ArgumentCaptor confirms correct debit/credit sides and amounts on saved entry")
    void postLineSidesAreCorrect() {
        when(journalEntryRepo.existsByReferenceId(any())).thenReturn(false);
        stubJournalEntrySavePassThrough();

        ArgumentCaptor<JournalEntry> captor = ArgumentCaptor.forClass(JournalEntry.class);

        ledger.post("Capture test", "REF-CAP", je ->
                je.debit (cashAccount,    Money.of("750.00", "USD"))
                        .credit(revenueAccount, Money.of("750.00", "USD"))
        );

        verify(journalEntryRepo).save(captor.capture());
        JournalEntry saved = captor.getValue();

        LedgerEntry debitLine  = saved.getLines().get(0);
        LedgerEntry creditLine = saved.getLines().get(1);

        assertThat(debitLine.getSide()).isEqualTo(Side.DEBIT);
        assertThat(debitLine.getAmount().getAmount()).isEqualByComparingTo("750.00");
        assertThat(debitLine.getAccount().getCode()).isEqualTo("CASH_T");

        assertThat(creditLine.getSide()).isEqualTo(Side.CREDIT);
        assertThat(creditLine.getAmount().getAmount()).isEqualByComparingTo("750.00");
        assertThat(creditLine.getAccount().getCode()).isEqualTo("REV_T");
    }

    @Test
    @Order(55)
    @DisplayName("post(description, builder): two-arg overload posts with null referenceId")
    void postTwoArgOverloadUsesNullRef() {
        stubJournalEntrySavePassThrough();

        JournalEntry result = ledger.post("No ref", je ->
                je.debit (cashAccount,    Money.of("200.00", "USD"))
                        .credit(revenueAccount, Money.of("200.00", "USD"))
        );

        assertThat(result.getReferenceId()).isNull();
        assertThat(result.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        verify(journalEntryRepo, never()).existsByReferenceId(any());
    }



    @Test
    @Order(60)
    @DisplayName("transfer: creates POSTED entry — debit source, credit destination")
    void transferCreatesCorrectEntry() {
        stubFindByCode("CASH_T", cashAccount);
        stubFindByCode("EXP_T",  expenseAccount);
        when(journalEntryRepo.existsByReferenceId("TRF-001")).thenReturn(false);
        stubJournalEntrySavePassThrough();

        JournalEntry result = ledger.transfer(
                "CASH_T", "EXP_T",
                Money.of("1500.00", "USD"),
                "Pay supplier", "TRF-001"
        );

        assertThat(result.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(result.getReferenceId()).isEqualTo("TRF-001");

        List<LedgerEntry> lines = result.getLines();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).getSide()).isEqualTo(Side.DEBIT);
        assertThat(lines.get(0).getAccount().getCode()).isEqualTo("CASH_T");
        assertThat(lines.get(0).getAmount().getAmount()).isEqualByComparingTo("1500.00");
        assertThat(lines.get(1).getSide()).isEqualTo(Side.CREDIT);
        assertThat(lines.get(1).getAccount().getCode()).isEqualTo("EXP_T");
    }

    @Test
    @Order(61)
    @DisplayName("transfer: throws DuplicateReferenceException on duplicate referenceId without saving")
    void transferDuplicateReferenceIdThrows() {
        stubFindByCode("CASH_T", cashAccount);
        stubFindByCode("EXP_T",  expenseAccount);
        when(journalEntryRepo.existsByReferenceId("TRF-DUP")).thenReturn(true);

        assertThatThrownBy(() ->
                ledger.transfer("CASH_T", "EXP_T",
                        Money.of("100.00", "USD"), "Duplicate", "TRF-DUP")
        )
                .isInstanceOf(DuplicateReferenceException.class);

        verify(journalEntryRepo, never()).save(any());
    }

    @Test
    @Order(62)
    @DisplayName("transfer: throws IllegalArgumentException when accounts have different currencies")
    void transferCurrencyMismatchThrows() {
        Account eurAccount = new Account("EUR_T", "Euro Account", AccountType.ASSET, "EUR");
        stubFindByCode("CASH_T", cashAccount);  // USD
        stubFindByCode("EUR_T",  eurAccount);   // EUR

        assertThatThrownBy(() ->
                ledger.transfer("CASH_T", "EUR_T",
                        Money.of("100.00", "USD"), "Cross-currency", null)
        )
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("currencies");

        verify(journalEntryRepo, never()).save(any());
    }

    @Test
    @Order(63)
    @DisplayName("transfer: null referenceId skips idempotency check and still saves")
    void transferNullReferenceIdSkipsCheck() {
        stubFindByCode("CASH_T", cashAccount);
        stubFindByCode("EXP_T",  expenseAccount);
        stubJournalEntrySavePassThrough();

        ledger.transfer("CASH_T", "EXP_T",
                Money.of("50.00", "USD"), "Ad-hoc", null);

        verify(journalEntryRepo, never()).existsByReferenceId(any());
        verify(journalEntryRepo).save(any(JournalEntry.class));
    }



    @Test
    @Order(70)
    @DisplayName("reverse: returns POSTED reversal with swapped debit/credit lines")
    void reverseCreatesReversalEntry() {
        JournalEntry original = buildPostedEntry(
                "Original sale", "ORIG-001", cashAccount, revenueAccount, "1000.00");

        when(journalEntryRepo.findById(original.getId())).thenReturn(Optional.of(original));
        when(journalEntryRepo.save(any(JournalEntry.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        JournalEntry reversal = ledger.reverse(original.getId(), "Customer cancelled");

        assertThat(reversal.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(reversal.getReversesEntryId()).isEqualTo(original.getId());
        assertThat(reversal.getReferenceId()).isEqualTo("REV:" + original.getId());

        // Lines must be mirror image: Credit cash, Debit revenue
        LedgerEntry creditLine = reversal.getLines().stream()
                .filter(l -> l.getSide() == Side.CREDIT).findFirst().orElseThrow();
        LedgerEntry debitLine  = reversal.getLines().stream()
                .filter(l -> l.getSide() == Side.DEBIT).findFirst().orElseThrow();

        assertThat(creditLine.getAccount().getCode()).isEqualTo("CASH_T");
        assertThat(debitLine.getAccount().getCode()).isEqualTo("REV_T");
        assertThat(creditLine.getAmount().getAmount()).isEqualByComparingTo("1000.00");
    }

    @Test
    @Order(71)
    @DisplayName("reverse: original entry status changes to REVERSED in memory")
    void reverseMarksOriginalAsReversed() {
        JournalEntry original = buildPostedEntry(
                "To reverse", "ORIG-002", cashAccount, revenueAccount, "500.00");

        when(journalEntryRepo.findById(original.getId())).thenReturn(Optional.of(original));
        when(journalEntryRepo.save(any(JournalEntry.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        ledger.reverse(original.getId(), "Error");

        assertThat(original.getStatus()).isEqualTo(JournalEntry.Status.REVERSED);
        // save() called exactly twice: once for original, once for reversal
        verify(journalEntryRepo, times(2)).save(any(JournalEntry.class));
    }

    @Test
    @Order(72)
    @DisplayName("reverse: throws NoSuchElementException when journal entry id not found")
    void reverseEntryNotFoundThrows() {
        UUID missingId = UUID.randomUUID();
        when(journalEntryRepo.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ledger.reverse(missingId, "reason"))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining(missingId.toString());
    }

    @Test
    @Order(73)
    @DisplayName("reverse: throws when called a second time on an already-REVERSED entry")
    void reverseAlreadyReversedThrows() {
        JournalEntry original = buildPostedEntry(
                "To reverse twice", "ORIG-003", cashAccount, revenueAccount, "200.00");

        when(journalEntryRepo.findById(original.getId())).thenReturn(Optional.of(original));
        when(journalEntryRepo.save(any(JournalEntry.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        ledger.reverse(original.getId(), "First");

        assertThatThrownBy(() -> ledger.reverse(original.getId(), "Second"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REVERSED");
    }


    @Test
    @Order(80)
    @DisplayName("getTrialBalance: total debits == total credits (books are balanced)")
    void trialBalanceIsBalanced() {
        when(accountRepo.findAll()).thenReturn(List.of(cashAccount, revenueAccount));

        // Cash: DR 1000, CR 0
        when(ledgerEntryRepo.sumByAccountAndSide(cashAccount.getId(), Side.DEBIT))
                .thenReturn(new BigDecimal("1000.00"));
        when(ledgerEntryRepo.sumByAccountAndSide(cashAccount.getId(), Side.CREDIT))
                .thenReturn(BigDecimal.ZERO);
        when(ledgerEntryRepo.countPostedByAccount(cashAccount.getId())).thenReturn(1);

        // Revenue: DR 0, CR 1000
        when(ledgerEntryRepo.sumByAccountAndSide(revenueAccount.getId(), Side.DEBIT))
                .thenReturn(BigDecimal.ZERO);
        when(ledgerEntryRepo.sumByAccountAndSide(revenueAccount.getId(), Side.CREDIT))
                .thenReturn(new BigDecimal("1000.00"));
        when(ledgerEntryRepo.countPostedByAccount(revenueAccount.getId())).thenReturn(1);

        TrialBalance tb = ledger.getTrialBalance("USD");

        assertThat(tb.isBalanced()).isTrue();
        assertThat(tb.totalDebits().getAmount()).isEqualByComparingTo("1000.00");
        assertThat(tb.totalCredits().getAmount()).isEqualByComparingTo("1000.00");
        assertThat(tb.getImbalance().isZero()).isTrue();
        assertThat(tb.accounts()).hasSize(2);
    }

    @Test
    @Order(81)
    @DisplayName("getTrialBalance: accounts in a different currency are excluded")
    void trialBalanceFiltersByCurrency() {
        Account eurAccount = new Account("EUR_T", "Euro Cash", AccountType.ASSET, "EUR");
        when(accountRepo.findAll()).thenReturn(List.of(cashAccount, eurAccount));

        when(ledgerEntryRepo.sumByAccountAndSide(cashAccount.getId(), Side.DEBIT))
                .thenReturn(new BigDecimal("500.00"));
        when(ledgerEntryRepo.sumByAccountAndSide(cashAccount.getId(), Side.CREDIT))
                .thenReturn(new BigDecimal("500.00"));
        when(ledgerEntryRepo.countPostedByAccount(cashAccount.getId())).thenReturn(1);

        TrialBalance tb = ledger.getTrialBalance("USD");

        assertThat(tb.accounts()).hasSize(1);
        assertThat(tb.accounts().get(0).account().getCode()).isEqualTo("CASH_T");
    }

    @Test
    @Order(82)
    @DisplayName("getTrialBalance: empty account list returns zero-zero balanced trial balance")
    void trialBalanceEmptyAccounts() {
        when(accountRepo.findAll()).thenReturn(Collections.emptyList());

        TrialBalance tb = ledger.getTrialBalance("USD");

        assertThat(tb.isBalanced()).isTrue();
        assertThat(tb.totalDebits().isZero()).isTrue();
        assertThat(tb.totalCredits().isZero()).isTrue();
        assertThat(tb.accounts()).isEmpty();
    }



    @Test
    @Order(90)
    @DisplayName("getAccountHistory: delegates to ledgerEntryRepo with the account's UUID")
    void getAccountHistoryDelegatesToRepo() {
        stubFindByCode("CASH_T", cashAccount);

        JournalEntry je = buildPostedEntry("T1", "H-001", cashAccount, revenueAccount, "100.00");
        LedgerEntry  debitLine = je.getLines().get(0);

        when(ledgerEntryRepo.findAccountHistory(cashAccount.getId()))
                .thenReturn(List.of(debitLine));

        List<LedgerEntry> history = ledger.getAccountHistory("CASH_T");

        assertThat(history).hasSize(1);
        assertThat(history.get(0).getSide()).isEqualTo(Side.DEBIT);
        assertThat(history.get(0).getAmount().getAmount()).isEqualByComparingTo("100.00");
        verify(ledgerEntryRepo).findAccountHistory(cashAccount.getId());
    }

    @Test
    @Order(91)
    @DisplayName("findByReferenceId: returns wrapped present Optional when found")
    void findByReferenceIdPresent() {
        JournalEntry je = buildPostedEntry("Found", "FIND-001", cashAccount, revenueAccount, "42.00");
        when(journalEntryRepo.findByReferenceId("FIND-001")).thenReturn(Optional.of(je));

        Optional<JournalEntry> result = ledger.findByReferenceId("FIND-001");

        assertThat(result).isPresent();
        assertThat(result.get().getDescription()).isEqualTo("Found");
        assertThat(result.get().getReferenceId()).isEqualTo("FIND-001");
    }

    @Test
    @Order(92)
    @DisplayName("findByReferenceId: returns empty Optional when not found")
    void findByReferenceIdNotFound() {
        when(journalEntryRepo.findByReferenceId("GHOST")).thenReturn(Optional.empty());

        assertThat(ledger.findByReferenceId("GHOST")).isEmpty();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 11. closeAccount — stubs: findByCode + sum/count (zero) + save
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(100)
    @DisplayName("closeAccount: marks account closed and saves when balance is zero")
    void closeAccountSuccess() {
        stubFindByCode("CASH_T", cashAccount);
        stubZeroBalance(cashAccount);
        stubAccountSavePassThrough();

        Account result = ledger.closeAccount("CASH_T");

        assertThat(result.isClosed()).isTrue();
        assertThat(result.getClosedAt()).isNotNull();
        verify(accountRepo).save(cashAccount);
    }

    @Test
    @Order(101)
    @DisplayName("closeAccount: throws IllegalStateException when balance is non-zero")
    void closeAccountNonZeroThrows() {
        stubFindByCode("CASH_T", cashAccount);
        stubBalance(cashAccount, "700.00", "0.00");

        assertThatThrownBy(() -> ledger.closeAccount("CASH_T"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("non-zero balance");

        verify(accountRepo, never()).save(any());
    }

    @Test
    @Order(102)
    @DisplayName("closeAccount: throws AccountNotFoundException when account does not exist")
    void closeAccountNotFoundThrows() {
        when(accountRepo.findByCode("GHOST")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ledger.closeAccount("GHOST"))
                .isInstanceOf(AccountNotFoundException.class);
    }


    @Test
    @Order(110)
    @DisplayName("getAllAccounts: returns all accounts from the repository")
    void getAllAccountsDelegates() {
        when(accountRepo.findAll())
                .thenReturn(List.of(cashAccount, revenueAccount, expenseAccount));

        List<Account> accounts = ledger.getAllAccounts();

        assertThat(accounts).hasSize(3);
        assertThat(accounts).containsExactly(cashAccount, revenueAccount, expenseAccount);
        verify(accountRepo).findAll();
    }

    @Test
    @Order(120)
    @DisplayName("post with referenceId: exactly one existsByReferenceId call, exactly one save")
    void postCallCountVerification() {
        when(journalEntryRepo.existsByReferenceId("EXACT-001")).thenReturn(false);
        stubJournalEntrySavePassThrough();

        ledger.post("Exact count test", "EXACT-001", je ->
                je.debit (cashAccount,    Money.of("300.00", "USD"))
                        .credit(revenueAccount, Money.of("300.00", "USD"))
        );

        verify(journalEntryRepo, times(1)).existsByReferenceId("EXACT-001");
        verify(journalEntryRepo, times(1)).save(any(JournalEntry.class));
        verifyNoInteractions(accountRepo, ledgerEntryRepo);
    }

    @Test
    @Order(121)
    @DisplayName("getBalance: exactly two sum queries and one count query — no extra calls")
    void getBalanceQueryCountVerification() {
        stubFindByCode("CASH_T", cashAccount);
        stubBalance(cashAccount, "500.00", "200.00");

        ledger.getBalance("CASH_T");

        verify(ledgerEntryRepo, times(1)).sumByAccountAndSide(cashAccount.getId(), Side.DEBIT);
        verify(ledgerEntryRepo, times(1)).sumByAccountAndSide(cashAccount.getId(), Side.CREDIT);
        verify(ledgerEntryRepo, times(1)).countPostedByAccount(cashAccount.getId());
        verifyNoMoreInteractions(ledgerEntryRepo);
    }

    @Test
    @Order(122)
    @DisplayName("createAccount duplicate: existsByCode called but save never called")
    void createAccountDuplicateCallCount() {
        when(accountRepo.existsByCode("CASH_T")).thenReturn(true);

        assertThatThrownBy(() ->
                ledger.createAccount("CASH_T", "Dup", AccountType.ASSET, "USD")
        ).isInstanceOf(IllegalArgumentException.class);

        verify(accountRepo, times(1)).existsByCode("CASH_T");
        verify(accountRepo, never()).save(any());
        verifyNoInteractions(journalEntryRepo, ledgerEntryRepo);
    }
}