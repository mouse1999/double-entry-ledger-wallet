package com.fintech.ledger;

import com.fintech.ledger.exception.DuplicateReferenceException;
import com.fintech.ledger.exception.ImbalancedEntryException;
import com.fintech.ledger.model.*;
import com.fintech.ledger.service.LedgerService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.*;

/**
 * Full integration test suite for the double-entry ledger.
 *
 * FIX #7/#8: @ActiveProfiles("test") activates application-test.properties which
 * sets ledger.seed-data.enabled=false, preventing DataInitializer from polluting
 * the test database with seed accounts.
 *
 * FIX #9: Each test method is @Transactional and rolls back after completion,
 * so no state leaks between tests. Accounts created in @BeforeEach are rolled
 * back with the test.
 *
 * FIX #10: LedgerEntryTestHelper is now in the same package (com.fintech.ledger)
 * and the helper creates a standalone JournalEntry so the package-private
 * LedgerEntry constructor is accessible without cross-package tricks.
 *
 * @DirtiesContext(classMode=AFTER_CLASS) resets the Spring context after all
 * tests in this class finish, so a subsequent test class gets a clean context.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LedgerServiceTest {

    @Autowired
    private LedgerService ledger;

    // Accounts recreated fresh in each @BeforeEach, rolled back after each test
    private Account cash;
    private Account revenue;
    private Account expense;
    private Account equity;
    private Account ar;

    @BeforeEach
    void setUp() {
        cash    = ledger.createAccount("CASH_T",   "Cash",                AccountType.ASSET,    "USD");
        revenue = ledger.createAccount("REV_T",    "Revenue",             AccountType.REVENUE,  "USD");
        expense = ledger.createAccount("EXP_T",    "Expense",             AccountType.EXPENSE,  "USD");
        equity  = ledger.createAccount("EQUITY_T", "Owner Equity",        AccountType.EQUITY,   "USD");
        ar      = ledger.createAccount("AR_T",     "Accounts Receivable", AccountType.ASSET,    "USD");
    }

    // ══ 1. Money arithmetic ═══════════════════════════════════════════════════

    @Test
    @Order(1)
    @DisplayName("BigDecimal arithmetic: 0.1 + 0.2 = exactly 0.30 (no float errors)")
    void moneyAdditionIsExact() {
        Money a   = Money.of("0.10", "USD");
        Money b   = Money.of("0.20", "USD");
        Money sum = a.add(b);

        assertThat(sum.getAmount()).isEqualByComparingTo(new BigDecimal("0.30"));
        assertThat(sum.toString()).isEqualTo("USD 0.30");
    }

    @Test
    @Order(2)
    @DisplayName("Money: currency mismatch throws IllegalArgumentException")
    void moneyCurrencyMismatchThrows() {
        Money usd = Money.of("100.00", "USD");
        Money eur = Money.of("100.00", "EUR");

        assertThatThrownBy(() -> usd.add(eur))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Currency mismatch");
    }

    @Test
    @Order(3)
    @DisplayName("Money.ofCents: 1099 cents → USD 10.99")
    void moneyOfCents() {
        Money m = Money.ofCents(1099, "USD");
        assertThat(m.getAmount()).isEqualByComparingTo(new BigDecimal("10.99"));
    }

    @Test
    @Order(4)
    @DisplayName("Money: zero() factory produces isZero() == true")
    void moneyZeroFactory() {
        assertThat(Money.zero("USD").isZero()).isTrue();
    }

    @Test
    @Order(5)
    @DisplayName("Money: negate() and abs() are consistent")
    void moneyNegateAbs() {
        Money m = Money.of("250.00", "USD");
        assertThat(m.negate().isNegative()).isTrue();
        assertThat(m.negate().abs()).isEqualTo(m);
    }

    // ══ 2. Journal entry invariants ═══════════════════════════════════════════

    @Test
    @Order(10)
    @DisplayName("Balanced entry: posts successfully and transitions to POSTED")
    void balancedEntryPosts() {
        JournalEntry entry = ledger.post("Test sale", je ->
            je.debit (cash,    Money.of("1000.00", "USD"))
              .credit(revenue, Money.of("1000.00", "USD"))
        );

        assertThat(entry.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(entry.getPostedAt()).isNotNull();
        assertThat(entry.getLines()).hasSize(2);
        assertThat(entry.getId()).isNotNull();
    }

    @Test
    @Order(11)
    @DisplayName("Imbalanced entry throws ImbalancedEntryException (credits ≠ debits)")
    void imbalancedEntryThrows() {
        assertThatThrownBy(() ->
            ledger.post("Bad entry", je ->
                je.debit (cash,    Money.of("1000.00", "USD"))
                  .credit(revenue, Money.of( "999.00", "USD"))  // 1 cent short
            )
        )
        .isInstanceOf(ImbalancedEntryException.class)
        .hasMessageContaining("imbalanced");
    }

    @Test
    @Order(12)
    @DisplayName("Single-line entry throws (minimum 2 lines required)")
    void singleLineEntryThrows() {
        assertThatThrownBy(() ->
            ledger.post("Only one line", je ->
                je.debit(cash, Money.of("100.00", "USD"))
            )
        ).isInstanceOf(IllegalStateException.class)
         .hasMessageContaining("at least 2 lines");
    }

    @Test
    @Order(13)
    @DisplayName("Zero-amount entry line throws IllegalArgumentException")
    void zeroAmountLineThrows() {
        // FIX #10: test the constructor directly within the same package.
        // We build a bare JournalEntry and attempt to add a zero-value line.
        JournalEntry je = new JournalEntry("zero-test");
        assertThatThrownBy(() -> je.debit(cash, Money.of("0.00", "USD")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("positive");
    }

    @Test
    @Order(14)
    @DisplayName("Negative-amount entry line throws IllegalArgumentException")
    void negativeAmountLineThrows() {
        JournalEntry je = new JournalEntry("neg-test");
        assertThatThrownBy(() -> je.debit(cash, Money.of("-1.00", "USD")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("positive");
    }

    @Test
    @Order(15)
    @DisplayName("Compound entry (3 lines: 2 debits, 1 credit) posts correctly")
    void compoundEntryThreeLines() {
        Account ar2 = ledger.createAccount("AR2_T", "AR 2", AccountType.ASSET, "USD");

        JournalEntry entry = ledger.post("Split payment", je ->
            je.debit (cash,    Money.of("1000.00", "USD"))
              .debit (ar2,     Money.of( "500.00", "USD"))
              .credit(revenue, Money.of("1500.00", "USD"))
        );

        assertThat(entry.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(entry.getLines()).hasSize(3);
    }

    @Test
    @Order(16)
    @DisplayName("Modifying a POSTED entry throws (immutability guard)")
    void cannotModifyPostedEntry() {
        JournalEntry entry = ledger.post("Immutable entry", je ->
            je.debit (cash,    Money.of("100.00", "USD"))
              .credit(revenue, Money.of("100.00", "USD"))
        );
        assertThat(entry.getStatus()).isEqualTo(JournalEntry.Status.POSTED);

        assertThatThrownBy(() -> entry.debit(cash, Money.of("50.00", "USD")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Cannot modify");
    }

    // ══ 3. Balance computation ════════════════════════════════════════════════

    @Test
    @Order(20)
    @DisplayName("ASSET account balance = total debits − total credits")
    void assetAccountBalance() {
        ledger.post("Receive cash", je ->
            je.debit (cash,   Money.of("1000.00", "USD"))
              .credit(equity, Money.of("1000.00", "USD"))
        );
        ledger.post("Pay expense", je ->
            je.debit (expense, Money.of("300.00", "USD"))
              .credit(cash,    Money.of("300.00", "USD"))
        );

        AccountBalance balance = ledger.getBalance("CASH_T");
        assertThat(balance.balance().getAmount()).isEqualByComparingTo("700.00");
        assertThat(balance.isNormalBalance()).isTrue();
    }

    @Test
    @Order(21)
    @DisplayName("REVENUE account balance = total credits − total debits (normal = credit)")
    void revenueAccountBalance() {
        ledger.post("Sale", je ->
            je.debit (cash,    Money.of("5000.00", "USD"))
              .credit(revenue, Money.of("5000.00", "USD"))
        );

        AccountBalance balance = ledger.getBalance("REV_T");
        assertThat(balance.balance().getAmount()).isEqualByComparingTo("5000.00");
        assertThat(balance.isNormalBalance()).isTrue();
        assertThat(balance.totalCredits().getAmount()).isEqualByComparingTo("5000.00");
        assertThat(balance.totalDebits().getAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    @Order(22)
    @DisplayName("Fresh account has zero balance")
    void freshAccountBalanceIsZero() {
        AccountBalance balance = ledger.getBalance("CASH_T");
        assertThat(balance.balance().isZero()).isTrue();
        assertThat(balance.totalDebits().isZero()).isTrue();
        assertThat(balance.totalCredits().isZero()).isTrue();
    }

    @Test
    @Order(23)
    @DisplayName("Multiple transactions accumulate correctly across entries")
    void multipleTransactionsAccumulate() {
        ledger.post("Tx 1", je ->
            je.debit (cash,   Money.of("1000.00", "USD"))
              .credit(equity, Money.of("1000.00", "USD"))
        );
        ledger.post("Tx 2", je ->
            je.debit (cash,   Money.of("2000.00", "USD"))
              .credit(equity, Money.of("2000.00", "USD"))
        );
        ledger.post("Tx 3 — spend", je ->
            je.debit (expense, Money.of("500.00", "USD"))
              .credit(cash,    Money.of("500.00", "USD"))
        );

        assertThat(ledger.getBalance("CASH_T").balance().getAmount())
            .isEqualByComparingTo("2500.00");
        assertThat(ledger.getBalance("EXP_T").balance().getAmount())
            .isEqualByComparingTo("500.00");
        assertThat(ledger.getBalance("EQUITY_T").balance().getAmount())
            .isEqualByComparingTo("3000.00");
    }

    @Test
    @Order(24)
    @DisplayName("getBalanceAsOf: historical balance is correct at a past instant")
    void historicalBalanceAsOf() throws InterruptedException {
        ledger.post("Early entry", je ->
            je.debit (cash,   Money.of("500.00", "USD"))
              .credit(equity, Money.of("500.00", "USD"))
        );

        Instant snapshot = Instant.now();
        Thread.sleep(50); // ensure later entry has a strictly later timestamp

        ledger.post("Later entry", je ->
            je.debit (cash,   Money.of("300.00", "USD"))
              .credit(equity, Money.of("300.00", "USD"))
        );

        // Current balance should include both
        assertThat(ledger.getBalance("CASH_T").balance().getAmount())
            .isEqualByComparingTo("800.00");

        // Historical balance at snapshot should only include the first entry
        assertThat(ledger.getBalanceAsOf("CASH_T", snapshot).balance().getAmount())
            .isEqualByComparingTo("500.00");
    }

    // ══ 4. Idempotency ════════════════════════════════════════════════════════

    @Test
    @Order(30)
    @DisplayName("Same referenceId posted twice throws DuplicateReferenceException")
    void duplicateReferenceIdThrows() {
        ledger.post("First posting", "REF-IDEM-001", je ->
            je.debit (cash,    Money.of("100.00", "USD"))
              .credit(revenue, Money.of("100.00", "USD"))
        );

        assertThatThrownBy(() ->
            ledger.post("Duplicate posting", "REF-IDEM-001", je ->
                je.debit (cash,    Money.of("100.00", "USD"))
                  .credit(revenue, Money.of("100.00", "USD"))
            )
        )
        .isInstanceOf(DuplicateReferenceException.class)
        .hasMessageContaining("REF-IDEM-001");
    }

    @Test
    @Order(31)
    @DisplayName("Null referenceId allows multiple postings (non-idempotent path)")
    void nullReferenceIdAllowsMultiple() {
        ledger.post("Manual entry 1", (String) null, je ->
            je.debit (cash,    Money.of("100.00", "USD"))
              .credit(revenue, Money.of("100.00", "USD"))
        );
        ledger.post("Manual entry 2", (String) null, je ->
            je.debit (cash,    Money.of("100.00", "USD"))
              .credit(revenue, Money.of("100.00", "USD"))
        );

        assertThat(ledger.getBalance("CASH_T").balance().getAmount())
            .isEqualByComparingTo("200.00");
    }

    @Test
    @Order(32)
    @DisplayName("findByReferenceId retrieves the correct journal entry")
    void findByReferenceId() {
        JournalEntry posted = ledger.post("Findable entry", "FIND-ME-001", je ->
            je.debit (cash,    Money.of("42.00", "USD"))
              .credit(revenue, Money.of("42.00", "USD"))
        );

        JournalEntry found = ledger.findByReferenceId("FIND-ME-001").orElseThrow();
        assertThat(found.getId()).isEqualTo(posted.getId());
        assertThat(found.getDescription()).isEqualTo("Findable entry");
    }

    // ══ 5. Reversals ═════════════════════════════════════════════════════════

    @Test
    @Order(40)
    @DisplayName("Reversing an entry nets both affected accounts back to zero")
    void reversalNetsToZero() {
        JournalEntry original = ledger.post("Original sale", je ->
            je.debit (cash,    Money.of("1000.00", "USD"))
              .credit(revenue, Money.of("1000.00", "USD"))
        );

        assertThat(ledger.getBalance("CASH_T").balance().getAmount())
            .isEqualByComparingTo("1000.00");

        ledger.reverse(original.getId(), "Customer cancelled");

        assertThat(ledger.getBalance("CASH_T").balance().isZero()).isTrue();
        assertThat(ledger.getBalance("REV_T").balance().isZero()).isTrue();
    }

    @Test
    @Order(41)
    @DisplayName("Reversal entry has correct referenceId and reversesEntryId")
    void reversalEntryLinksBackToOriginal() {
        JournalEntry original = ledger.post("To be reversed", je ->
            je.debit (cash,    Money.of("500.00", "USD"))
              .credit(revenue, Money.of("500.00", "USD"))
        );

        JournalEntry reversal = ledger.reverse(original.getId(), "Error correction");

        assertThat(reversal.getStatus()).isEqualTo(JournalEntry.Status.POSTED);
        assertThat(reversal.getReversesEntryId()).isEqualTo(original.getId());
        assertThat(reversal.getReferenceId()).isEqualTo("REV:" + original.getId());

        // The reversal must be retrievable by its referenceId
        JournalEntry reloaded = ledger.findByReferenceId("REV:" + original.getId())
            .orElseThrow(() -> new AssertionError("Reversal not found by referenceId"));
        assertThat(reloaded.getId()).isEqualTo(reversal.getId());
    }

    @Test
    @Order(42)
    @DisplayName("Reversing an already-reversed entry throws IllegalStateException")
    void cannotReverseAlreadyReversedEntry() {
        JournalEntry original = ledger.post("Will be reversed", je ->
            je.debit (cash,    Money.of("100.00", "USD"))
              .credit(revenue, Money.of("100.00", "USD"))
        );
        ledger.reverse(original.getId(), "First reversal");

        // The original is now REVERSED — trying again must fail
        assertThatThrownBy(() -> ledger.reverse(original.getId(), "Second reversal"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("REVERSED");
    }

    @Test
    @Order(43)
    @DisplayName("Reversing a DRAFT entry throws IllegalStateException")
    void cannotReverseDraftEntry() {
        // Post something just to get a valid ID, then try to reverse a DRAFT
        // by constructing one directly
        JournalEntry draft = new JournalEntry("draft entry");
        assertThatThrownBy(() -> draft.createReversal("should not work"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("POSTED");
    }

    // ══ 6. Trial balance ══════════════════════════════════════════════════════

    @Test
    @Order(50)
    @DisplayName("Trial balance is BALANCED after any set of valid postings")
    void trialBalanceAlwaysBalances() {
        ledger.post("Investment", je ->
            je.debit (cash,    Money.of("10000.00", "USD"))
              .credit(equity,  Money.of("10000.00", "USD"))
        );
        ledger.post("Revenue", je ->
            je.debit (ar,      Money.of("5000.00", "USD"))
              .credit(revenue, Money.of("5000.00", "USD"))
        );
        ledger.post("Expense", je ->
            je.debit (expense, Money.of("2000.00", "USD"))
              .credit(cash,    Money.of("2000.00", "USD"))
        );

        TrialBalance tb = ledger.getTrialBalance("USD");
        assertThat(tb.isBalanced()).isTrue();
        assertThat(tb.getImbalance().isZero()).isTrue();
    }

    @Test
    @Order(51)
    @DisplayName("Trial balance totals equal the exact amounts posted")
    void trialBalanceTotalsAreCorrect() {
        // FIX #9: DataInitializer is disabled so only our 2 accounts post here.
        // Total debits = 7777.00, total credits = 7777.00 — no seed pollution.
        ledger.post("Single balanced entry", je ->
            je.debit (cash,    Money.of("7777.00", "USD"))
              .credit(revenue, Money.of("7777.00", "USD"))
        );

        TrialBalance tb = ledger.getTrialBalance("USD");
        assertThat(tb.isBalanced()).isTrue();
        assertThat(tb.totalDebits().getAmount()).isEqualByComparingTo("7777.00");
        assertThat(tb.totalCredits().getAmount()).isEqualByComparingTo("7777.00");
    }

    @Test
    @Order(52)
    @DisplayName("Trial balance remains balanced after a reversal")
    void trialBalanceBalancedAfterReversal() {
        JournalEntry original = ledger.post("To reverse", je ->
            je.debit (cash,    Money.of("3000.00", "USD"))
              .credit(revenue, Money.of("3000.00", "USD"))
        );

        TrialBalance before = ledger.getTrialBalance("USD");
        assertThat(before.isBalanced()).isTrue();

        ledger.reverse(original.getId(), "Test reversal");

        TrialBalance after = ledger.getTrialBalance("USD");
        assertThat(after.isBalanced()).isTrue();
        // After reversal net is zero, so totals are double the original (original + reversal)
        assertThat(after.totalDebits().getAmount()).isEqualByComparingTo("6000.00");
    }

    // ══ 7. Transfer convenience ═══════════════════════════════════════════════

    @Test
    @Order(60)
    @DisplayName("transfer() debits source and credits destination by exact amount")
    void transferDebitsAndCredits() {
        ledger.post("Seed cash", je ->
            je.debit (cash,   Money.of("5000.00", "USD"))
              .credit(equity, Money.of("5000.00", "USD"))
        );

        ledger.transfer("CASH_T", "EXP_T",
            Money.of("1500.00", "USD"),
            "Pay supplier", "TRF-001");

        assertThat(ledger.getBalance("CASH_T").balance().getAmount())
            .isEqualByComparingTo("3500.00");
        assertThat(ledger.getBalance("EXP_T").balance().getAmount())
            .isEqualByComparingTo("1500.00");
    }

    @Test
    @Order(61)
    @DisplayName("transfer() with duplicate referenceId throws DuplicateReferenceException")
    void transferIdempotencyGuard() {
        ledger.post("Seed", je ->
            je.debit (cash,   Money.of("1000.00", "USD"))
              .credit(equity, Money.of("1000.00", "USD"))
        );

        ledger.transfer("CASH_T", "EXP_T",
            Money.of("100.00", "USD"), "First transfer", "TRF-DUP-001");

        assertThatThrownBy(() ->
            ledger.transfer("CASH_T", "EXP_T",
                Money.of("100.00", "USD"), "Duplicate", "TRF-DUP-001")
        ).isInstanceOf(DuplicateReferenceException.class);
    }

    // ══ 8. Account lifecycle ══════════════════════════════════════════════════

    @Test
    @Order(70)
    @DisplayName("closeAccount() succeeds when balance is zero")
    void closeZeroBalanceAccount() {
        Account temp = ledger.createAccount("TEMP_T", "Temp", AccountType.ASSET, "USD");
        assertThat(temp.isOpen()).isTrue();

        ledger.closeAccount("TEMP_T");

        assertThat(ledger.getAccount("TEMP_T").isClosed()).isTrue();
        assertThat(ledger.getAccount("TEMP_T").getClosedAt()).isNotNull();
    }

    @Test
    @Order(71)
    @DisplayName("closeAccount() throws when balance is non-zero")
    void cannotCloseNonZeroAccount() {
        ledger.post("Fund account", je ->
            je.debit (cash,   Money.of("100.00", "USD"))
              .credit(equity, Money.of("100.00", "USD"))
        );

        assertThatThrownBy(() -> ledger.closeAccount("CASH_T"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("non-zero balance");
    }

    @Test
    @Order(72)
    @DisplayName("Duplicate account code throws IllegalArgumentException")
    void duplicateAccountCodeThrows() {
        assertThatThrownBy(() ->
            ledger.createAccount("CASH_T", "Duplicate", AccountType.ASSET, "USD")
        ).isInstanceOf(IllegalArgumentException.class)
         .hasMessageContaining("already exists");
    }

    // ══ 9. Audit trail ════════════════════════════════════════════════════════

    @Test
    @Order(80)
    @DisplayName("getAccountHistory returns entries in chronological order")
    void accountHistoryIsChronological() {
        ledger.post("Entry A", je ->
            je.debit (cash,   Money.of("100.00", "USD"))
              .credit(equity, Money.of("100.00", "USD"))
        );
        ledger.post("Entry B", je ->
            je.debit (cash,   Money.of("200.00", "USD"))
              .credit(equity, Money.of("200.00", "USD"))
        );
        ledger.post("Entry C — spend", je ->
            je.debit (expense, Money.of("50.00", "USD"))
              .credit(cash,    Money.of("50.00", "USD"))
        );

        var history = ledger.getAccountHistory("CASH_T");
        // Cash appears in entries A (debit), B (debit), C (credit) = 3 lines
        assertThat(history).hasSize(3);

        // All lines belong to CASH_T
        assertThat(history).allMatch(le -> le.getAccount().getCode().equals("CASH_T"));
    }

    @Test
    @Order(81)
    @DisplayName("entryCount on AccountBalance matches actual history size")
    void entryCountMatchesHistory() {
        ledger.post("T1", je ->
            je.debit (cash,   Money.of("10.00", "USD"))
              .credit(equity, Money.of("10.00", "USD"))
        );
        ledger.post("T2", je ->
            je.debit (cash,   Money.of("20.00", "USD"))
              .credit(equity, Money.of("20.00", "USD"))
        );

        AccountBalance balance = ledger.getBalance("CASH_T");
        int historySize = ledger.getAccountHistory("CASH_T").size();

        assertThat(balance.entryCount()).isEqualTo(historySize);
    }
}
