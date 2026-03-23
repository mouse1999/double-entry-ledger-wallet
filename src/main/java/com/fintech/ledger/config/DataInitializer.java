package com.fintech.ledger.config;

import com.fintech.ledger.enums.AccountType;
import com.fintech.ledger.model.*;
import com.fintech.ledger.model.ledger.Account;
import com.fintech.ledger.model.ledger.TrialBalance;
import com.fintech.ledger.service.LedgerService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * Seeds a realistic chart of accounts and sample transactions on startup.
 *
 * Scenario: Acme Corp (software consultancy)
 *   1. Owner invests $10,000          DR Cash        | CR Equity
 *   2. Pay January rent $2,000        DR Rent Exp    | CR Cash
 *   3. Issue $5,000 invoice           DR AR          | CR Revenue
 *   4. Client pays invoice            DR Cash        | CR AR
 *   5. Pay salaries $3,000            DR Salary Exp  | CR Cash
 *   6. Accrue income tax $500         DR Tax Exp     | CR Tax Payable
 *
 * FIX #6:  removed unused prepaid/ap/retained account variables.
 * FIX #7:  guarded by ledger.seed-data.enabled so tests can disable it
 *           via application-test.properties without modifying production code.
 */
@Component
@Slf4j
public class DataInitializer implements CommandLineRunner {

    private final LedgerService ledger;

    // FIX #7/#8: set to false in src/test/resources/application-test.properties
    @Value("${ledger.seed-data.enabled:true}")
    private boolean seedEnabled;

    public DataInitializer(LedgerService ledger) {
        this.ledger = ledger;
    }

    @Override
    public void run(String... args) {
        if (!seedEnabled) {
            log.info("Seed data disabled (ledger.seed-data.enabled=false) — skipping.");
            return;
        }

        log.info("════ Seeding chart of accounts ══════════════════════════════");

        // ── Assets ────────────────────────────────────────────────────────────
        Account cash   = ledger.createAccount("CASH",       "Cash & Cash Equivalents", AccountType.ASSET,     "USD");
        Account ar     = ledger.createAccount("AR",         "Accounts Receivable",     AccountType.ASSET,     "USD");

        // ── Liabilities ───────────────────────────────────────────────────────
        Account taxPayable = ledger.createAccount("TAX_PAYABLE", "Tax Payable",        AccountType.LIABILITY, "USD");

        // ── Equity ────────────────────────────────────────────────────────────
        Account equity = ledger.createAccount("EQUITY",    "Owner's Equity",           AccountType.EQUITY,    "USD");

        // ── Revenue ───────────────────────────────────────────────────────────
        Account revenue = ledger.createAccount("REVENUE",  "Service Revenue",          AccountType.REVENUE,   "USD");

        // ── Expenses ──────────────────────────────────────────────────────────
        Account rentExp    = ledger.createAccount("EXP_RENT",   "Rent Expense",         AccountType.EXPENSE,   "USD");
        Account salaryExp  = ledger.createAccount("EXP_SALARY", "Salary Expense",       AccountType.EXPENSE,   "USD");
        Account taxExp     = ledger.createAccount("EXP_TAX",    "Income Tax Expense",   AccountType.EXPENSE,   "USD");

        log.info("Created {} accounts", ledger.getAllAccounts().size());
        log.info("════ Posting transactions ═══════════════════════════════════");

        // 1. Owner invests $10,000
        ledger.post("Owner investment — seed capital", "TXN-001", je ->
            je.debit (cash,   Money.of("10000.00", "USD"))
              .credit(equity, Money.of("10000.00", "USD"))
        );

        // 2. Rent $2,000
        ledger.post("Rent payment — January", "TXN-002", je ->
            je.debit (rentExp, Money.of("2000.00", "USD"))
              .credit(cash,    Money.of("2000.00", "USD"))
        );

        // 3. Invoice $5,000
        ledger.post("Invoice #INV-001 — consulting services", "TXN-003", je ->
            je.debit (ar,      Money.of("5000.00", "USD"))
              .credit(revenue, Money.of("5000.00", "USD"))
        );

        // 4. Client pays invoice
        ledger.post("Payment received for INV-001", "TXN-004", je ->
            je.debit (cash, Money.of("5000.00", "USD"))
              .credit(ar,   Money.of("5000.00", "USD"))
        );

        // 5. Salaries $3,000
        ledger.post("Payroll — January", "TXN-005", je ->
            je.debit (salaryExp, Money.of("3000.00", "USD"))
              .credit(cash,      Money.of("3000.00", "USD"))
        );

        // 6. Accrue tax $500
        ledger.post("Accrue income tax — January", "TXN-006", je ->
            je.debit (taxExp,    Money.of("500.00", "USD"))
              .credit(taxPayable,Money.of("500.00", "USD"))
        );

        // ── Print trial balance ───────────────────────────────────────────────
        TrialBalance tb = ledger.getTrialBalance("USD");
        System.out.println("\n" + tb + "\n");

        log.info("════ Account balances ═══════════════════════════════════════");
        for (Account a : ledger.getAllAccounts()) {
            log.info("  {}", ledger.getBalance(a.getCode()));
        }

        log.info("════════════════════════════════════════════════════════════");
        log.info("Swagger UI : http://localhost:8080/swagger-ui.html");
        log.info("H2 Console : http://localhost:8080/h2-console");
        log.info("           JDBC URL: jdbc:h2:mem:ledgerdb");
        log.info("════════════════════════════════════════════════════════════");
    }
}
