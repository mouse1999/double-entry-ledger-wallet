# Double-Entry Ledger — Java / Spring Boot

A production-ready double-entry bookkeeping engine for fintech applications.
Built on Spring Boot 3, JPA/Hibernate, and H2 (dev) / PostgreSQL (prod).

## Architecture

```
com.fintech.ledger
├── model/
│   ├── Money.java           ← Immutable value object. Always BigDecimal, never double.
│   ├── Side.java            ← DEBIT | CREDIT
│   ├── AccountType.java     ← ASSET | LIABILITY | EQUITY | REVENUE | EXPENSE
│   ├── Account.java         ← JPA entity. Never deleted, only closed.
│   ├── JournalEntry.java    ← Aggregate root. Enforces debit == credit invariant.
│   ├── LedgerEntry.java     ← Append-only line item. Never updated or deleted.
│   ├── AccountBalance.java  ← Computed projection (not persisted).
│   └── TrialBalance.java    ← Computed across all accounts.
├── service/
│   └── LedgerService.java   ← All business logic lives here.
├── repository/              ← Spring Data JPA repositories + custom JPQL queries.
├── api/
│   ├── LedgerController.java     ← REST endpoints.
│   └── GlobalExceptionHandler.java
└── config/
    └── DataInitializer.java ← Seeds demo data on startup.
```

## Core Invariants

| # | Rule | Where enforced |
|---|------|----------------|
| 1 | **Debits must equal credits** on every journal entry | `JournalEntry.post()` |
| 2 | **Append-only** — ledger entries are never updated or deleted | DB schema, no update methods |
| 3 | **Balances are never stored** — always computed from entries | `LedgerService.computeBalance()` |
| 4 | **Idempotency** — duplicate `referenceId` is rejected | `LedgerService.post()` |
| 5 | **Amount is always positive** — direction is `Side` | `LedgerEntry` constructor |
| 6 | **Currency must match** across lines and accounts | `LedgerEntry` constructor |

## Quick Start

```bash
./mvnw spring-boot:run
```

- Swagger UI:  http://localhost:8080/swagger-ui.html
- H2 Console: http://localhost:8080/h2-console  (JDBC URL: `jdbc:h2:mem:ledgerdb`)

## REST API

### Create accounts
```http
POST /api/v1/accounts
{
  "code": "CASH",
  "name": "Cash & Cash Equivalents",
  "type": "ASSET",
  "currency": "USD"
}
```

### Post a journal entry
```http
POST /api/v1/journal-entries
{
  "description": "Customer payment received",
  "referenceId": "PAY-2024-001",
  "lines": [
    { "accountCode": "CASH",    "side": "DEBIT",  "amount": 1000.00, "currency": "USD" },
    { "accountCode": "REVENUE", "side": "CREDIT", "amount": 1000.00, "currency": "USD" }
  ]
}
```

### Simple transfer
```http
POST /api/v1/transfers
{
  "fromAccount": "CASH",
  "toAccount":   "EXP_RENT",
  "amount":      2000.00,
  "currency":    "USD",
  "description": "January rent",
  "referenceId": "RENT-2024-01"
}
```

### Get balance
```http
GET /api/v1/accounts/CASH/balance
GET /api/v1/accounts/CASH/balance?asOf=2024-01-31T23:59:59Z
```

### Get trial balance
```http
GET /api/v1/trial-balance?currency=USD
```

### Reverse an entry
```http
POST /api/v1/journal-entries/{id}/reverse?reason=Customer+refund
```

## The Double-Entry Model in Code

```java
// Every posting follows this pattern in LedgerService:
ledgerService.post("Customer invoice", "INV-001", je ->
    je.debit (accountsReceivable, Money.of("5000.00", "USD"))
      .credit(revenue,            Money.of("5000.00", "USD"))
);

// The framework validates: totalDebits == totalCredits
// If not: ImbalancedEntryException is thrown before anything is saved.
```

## Account Type Balance Rules

| Type        | Normal balance | Balance formula        |
|-------------|---------------|------------------------|
| ASSET       | Debit          | Debits − Credits       |
| EXPENSE     | Debit          | Debits − Credits       |
| LIABILITY   | Credit         | Credits − Debits       |
| EQUITY      | Credit         | Credits − Debits       |
| REVENUE     | Credit         | Credits − Debits       |

## Production: Switch to PostgreSQL

1. Apply `src/main/resources/schema-postgres.sql`
2. Update `application.properties`:

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/ledger
spring.datasource.username=ledger_user
spring.datasource.password=secret
spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect
spring.jpa.hibernate.ddl-auto=validate
```

## Running Tests

```bash
./mvnw test
```

Tests cover:
- Exact BigDecimal arithmetic (no floating point drift)
- Imbalanced entry rejection
- Compound entries (3+ lines)
- Idempotency key enforcement
- Reversal netting accounts back to zero
- Trial balance always balanced
- Account lifecycle (open/close)
