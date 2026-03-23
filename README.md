# Fintech Ledger — Java / Spring Boot

A production-ready **double-entry bookkeeping engine** and **multi-currency wallet system** for fintech applications.

Built on **Spring Boot 3.2** · **JPA / Hibernate** · **H2** (dev) · **PostgreSQL** (prod) · **Java 21**

---

## Quick Start

```bash
mvn spring-boot:run
```


| URL                                     | What you get                                 |
| --------------------------------------- | -------------------------------------------- |
| `http://localhost:8080`                 | Browser dashboard — all endpoints in one UI |
| `http://localhost:8080/swagger-ui.html` | Swagger / OpenAPI interactive docs           |
| `http://localhost:8080/h2-console`      | H2 database browser (dev only)               |
| `http://localhost:8080/api-docs`        | Raw OpenAPI JSON spec                        |


> H2 connection — JDBC URL: `jdbc:h2:mem:ledgerdb` · User: `sa` · Password: _(empty)_

On startup, `DataInitializer` seeds an Acme Corp ledger scenario **and** an Alice/Bob wallet demo so every endpoint is immediately exercisable from Swagger or the dashboard.

---

## Project Structure

```
src/main/java/com/fintech/ledger/
│
├── model/                          Core value objects and JPA entities
│   ├── ledger/
│   │   ├── Account.java
│   │   ├── LedgerEntry.java
│   │   ├── JournalEntry.java
│   │   ├── TrialBalance.java
│   │   └── AccountBalance.java
│   ├── wallet/
│   │   ├── Wallet.java
│   │   ├── Transaction.java
│   │   ├── StatementLine.java
│   │   └── WalletSnapshot.java
│   └── Money.java                  Immutable. Always BigDecimal, never double/float.
│
├── enums/
│   ├── Side.java                   DEBIT | CREDIT
│   └── AccountType.java            ASSET | LIABILITY | EQUITY | REVENUE | EXPENSE
│
├── service/
│   ├── LedgerService.java          All ledger business logic.
│   └── WalletService.java          @Service. Per-wallet locking, FX conversions.
│
├── repository/                     Spring Data JPA + custom JPQL queries.
│   ├── AccountRepository.java
│   ├── JournalEntryRepository.java
│   └── LedgerEntryRepository.java  Sum-by-side, asOf, and history queries.
│
├── api/
│   ├── LedgerController.java       10 REST endpoints.
│   ├── WalletController.java       15 REST endpoints.
│   └── GlobalExceptionHandler.java RFC 9457 ProblemDetail — covers both subsystems.
│
├── exception/
│   ├── AccountNotFoundException.java
│   ├── DuplicateReferenceException.java
│   └── ImbalancedEntryException.java
│
├── config/
│   └── DataInitializer.java        Seeds Acme Corp + Alice/Bob wallets on startup.
│
└── LedgerApplication.java
```

---

## The Two Subsystems

### Ledger

A full double-entry accounting engine. Every financial event is recorded as a **journal entry** with two or more lines where total debits always equal total credits. The `ledger_entries` table is append-only — rows are never updated or deleted. Balances are always computed by summing entries, never stored.

### Wallet

A multi-currency wallet with an append-only transaction log, overdraft protection, idempotency guards, peer-to-peer transfers, and FX currency conversions. Designed as the user-facing payments layer that sits on top of the accounting foundation.

---

## Core Invariants

### Ledger


| # | Rule                                                           | Where enforced                           |
| - | -------------------------------------------------------------- | ---------------------------------------- |
| 1 | **Debits must equal credits** on every journal entry           | `JournalEntry.post()`                    |
| 2 | **Append-only** — ledger entries are never updated or deleted | No`UPDATE`/`DELETE` methods              |
| 3 | **Balances are never stored** — always computed from entries  | `LedgerService.computeBalance()`         |
| 4 | **Idempotency** — duplicate `referenceId` rejected with `409` | `LedgerService.post()` and `.transfer()` |
| 5 | **Amounts are always positive** — direction encoded in `Side` | `LedgerEntry` constructor                |
| 6 | **Currency must match** across all lines in an entry           | `LedgerEntry` constructor                |

### Wallet


| # | Rule                                                                          | Where enforced                   |
| - | ----------------------------------------------------------------------------- | -------------------------------- |
| 1 | **Append-only** — transactions are never updated or deleted                  | No`UPDATE`/`DELETE` methods      |
| 2 | **Overdraft prevention** — debit rejected if balance would fall below limit  | `Wallet.assertSufficientFunds()` |
| 3 | **Idempotency** — duplicate `referenceId` per wallet rejected                | `Wallet.assertUniqueReference()` |
| 4 | **Currency integrity** — all transactions must match the wallet's currency   | `Wallet.assertCurrency()`        |
| 5 | **Closed wallet** — no transactions accepted after `close()`                 | `Wallet.assertOpen()`            |
| 6 | **Concurrency safety** — per-wallet `ReentrantLock` prevents race conditions | `WalletService.withLock()`       |

---

## REST API

### Ledger — base path `/api/v1`

#### Accounts


| Method   | Path                       | Description                               |
| -------- | -------------------------- | ----------------------------------------- |
| `POST`   | `/accounts`                | Create a new ledger account               |
| `GET`    | `/accounts`                | List all accounts                         |
| `GET`    | `/accounts/{code}`         | Get account by code                       |
| `GET`    | `/accounts/{code}/balance` | Current balance (`?asOf=` for historical) |
| `GET`    | `/accounts/{code}/history` | Full audit trail                          |
| `DELETE` | `/accounts/{code}`         | Close account (balance must be zero)      |

#### Journal Entries, Transfers, Reports


| Method | Path                            | Description                                    |
| ------ | ------------------------------- | ---------------------------------------------- |
| `POST` | `/journal-entries`              | Post a compound entry (2+ lines, must balance) |
| `POST` | `/journal-entries/{id}/reverse` | Reverse a posted entry (`?reason=...`)         |
| `POST` | `/transfers`                    | Convenience two-account transfer               |
| `GET`  | `/trial-balance`                | Trial balance by currency (`?currency=USD`)    |

---

### Wallet — base path `/api/v1/wallets`

#### Lifecycle and Queries


| Method   | Path                         | Description                                                |
| -------- | ---------------------------- | ---------------------------------------------------------- |
| `POST`   | `/wallets`                   | Create a wallet (optional`overdraftLimit` for credit line) |
| `GET`    | `/wallets/{id}`              | Wallet details and current balance                         |
| `GET`    | `/wallets/owner/{ownerId}`   | List all wallets for an owner                              |
| `GET`    | `/wallets/{id}/balance`      | Balance (`?asOf=` for point-in-time)                       |
| `GET`    | `/wallets/{id}/statement`    | Statement with running balance after each transaction      |
| `GET`    | `/wallets/{id}/transactions` | Raw transaction log                                        |
| `DELETE` | `/wallets/{id}`              | Close wallet (balance must be zero)                        |

#### Single-Wallet Operations


| Method | Path                          | Description                                         |
| ------ | ----------------------------- | --------------------------------------------------- |
| `POST` | `/wallets/{id}/deposit`       | Credit — cash in                                   |
| `POST` | `/wallets/{id}/withdraw`      | Debit — cash out                                   |
| `POST` | `/wallets/{id}/send`          | Debit — outbound payment                           |
| `POST` | `/wallets/{id}/receive`       | Credit — inbound payment                           |
| `POST` | `/wallets/{id}/fee`           | Debit — platform or processing fee                 |
| `POST` | `/wallets/{id}/refund/{txId}` | Credit — refund a previous debit (full or partial) |

#### Cross-Wallet Operations


| Method | Path                | Description                                       |
| ------ | ------------------- | ------------------------------------------------- |
| `POST` | `/wallets/transfer` | Transfer between two wallets in the same currency |
| `POST` | `/wallets/convert`  | FX conversion between wallets (`fxRate` required) |

---

## Request & Response Examples

### Create a ledger account

```http
POST /api/v1/accounts
Content-Type: application/json

{
  "code": "CASH",
  "name": "Cash & Cash Equivalents",
  "type": "ASSET",
  "currency": "USD"
}
```

### Post a compound journal entry

```http
POST /api/v1/journal-entries
Content-Type: application/json

{
  "description": "Customer invoice #42",
  "referenceId": "INV-42",
  "lines": [
    { "accountCode": "AR",      "side": "DEBIT",  "amount": 5000.00, "currency": "USD" },
    { "accountCode": "REVENUE", "side": "CREDIT", "amount": 5000.00, "currency": "USD" }
  ]
}
```

> `referenceId` is the idempotency key. The same `referenceId` twice returns `409 Conflict`.

### Create a wallet with a credit line

```http
POST /api/v1/wallets
Content-Type: application/json

{
  "ownerId": "user-42",
  "name": "Main USD Account",
  "currency": "USD",
  "overdraftLimit": "-500.00"
}
```

### Deposit into a wallet

```http
POST /api/v1/wallets/{id}/deposit
Content-Type: application/json

{
  "amount": "1000.00",
  "currency": "USD",
  "referenceId": "DEP-2024-001"
}
```

### Wallet-to-wallet transfer

```http
POST /api/v1/wallets/transfer
Content-Type: application/json

{
  "fromWalletId": "3fa85f64-...",
  "toWalletId":   "7fb96e75-...",
  "amount":       "250.00",
  "currency":     "USD",
  "description":  "Rent split",
  "referenceId":  "TRF-2024-001"
}
```

### FX conversion between wallets

```http
POST /api/v1/wallets/convert
Content-Type: application/json

{
  "fromWalletId": "3fa85f64-...",
  "toWalletId":   "9cd07f23-...",
  "amount":       "100.00",
  "fromCurrency": "EUR",
  "fxRate":       "1.0870",
  "referenceId":  "FX-2024-001"
}
```

### Get wallet statement

```http
GET /api/v1/wallets/{id}/statement
```

```json
[
  {
    "transaction": { "side": "CREDIT", "type": "DEPOSIT", "amount": 1000.00 },
    "balanceAfter": 1000.00,
    "currency": "USD"
  },
  {
    "transaction": { "side": "DEBIT", "type": "PAYMENT_SENT", "amount": 250.00 },
    "balanceAfter": 750.00,
    "currency": "USD"
  }
]
```

### Trial balance

```http
GET /api/v1/trial-balance?currency=USD
```

```json
{
  "totalDebits":  20500.00,
  "totalCredits": 20500.00,
  "balanced": true,
  "asOf": "2024-06-01T12:00:00Z"
}
```

> `"balanced": false` means there is a bug in the engine — this should never happen.

---

## Error Responses

All errors use [RFC 9457 ProblemDetail](https://datatracker.ietf.org/doc/html/rfc9457).


| Exception                         | HTTP  | Trigger                                                                                                            |
| --------------------------------- | ----- | ------------------------------------------------------------------------------------------------------------------ |
| `AccountNotFoundException`        | `404` | Account code not found                                                                                             |
| `NoSuchElementException`          | `404` | Wallet or journal entry UUID not found                                                                             |
| `DuplicateReferenceException`     | `409` | Ledger`referenceId` already posted                                                                                 |
| `DuplicateTransactionException`   | `409` | Wallet`referenceId` already used on this wallet                                                                    |
| `ImbalancedEntryException`        | `422` | Journal entry debits ≠ credits                                                                                    |
| `InsufficientFundsException`      | `422` | Wallet debit would breach overdraft limit — body includes`walletId`, `currentBalance`, `debitAmount`, `shortfall` |
| `WalletClosedException`           | `422` | Wallet is closed                                                                                                   |
| `IllegalStateException`           | `422` | Invalid state transition (close non-zero account, reverse twice)                                                   |
| `CurrencyMismatchException`       | `400` | Transaction currency ≠ wallet currency                                                                            |
| `IllegalArgumentException`        | `400` | Duplicate account code, bad amount                                                                                 |
| `MethodArgumentNotValidException` | `400` | Bean validation failure on request body                                                                            |

---

## Demo Data

`DataInitializer` runs on startup and seeds both subsystems.

### Acme Corp — Ledger


| Ref     | Description       | DR         | CR          | Amount  |
| ------- | ----------------- | ---------- | ----------- | ------- |
| TXN-001 | Owner investment  | CASH       | EQUITY      | $10,000 |
| TXN-002 | January rent      | EXP_RENT   | CASH        | $2,000  |
| TXN-003 | Invoice #INV-001  | AR         | REVENUE     | $5,000  |
| TXN-004 | Collect INV-001   | CASH       | AR          | $5,000  |
| TXN-005 | January payroll   | EXP_SALARY | CASH        | $3,000  |
| TXN-006 | Accrue income tax | EXP_TAX    | TAX_PAYABLE | $500    |

The trial balance is printed to console on startup — books balance immediately.

### Alice & Bob — Wallets


| Owner | Wallet      | Seeded          | Operations                              |
| ----- | ----------- | --------------- | --------------------------------------- |
| alice | USD Main    | $5,000 deposit  | Transfer$250 to Bob; $2.99 platform fee |
| alice | EUR Account | €1,000 deposit | —                                      |
| bob   | USD Main    | $2,000 deposit  | Receives $250 from Alice                |

To disable seed data (tests, staging):

```properties
ledger.seed-data.enabled=false
```

---

## The Money Value Object

`Money` is the foundation of every financial calculation. It wraps `BigDecimal` with currency awareness and enforces correct rounding.

```java
// Always use string literals — never double literals
Money price = Money.of("19.99", "USD");          // CORRECT
Money wrong = Money.of(19.99,   "USD");          // WRONG — double already imprecise

// 0.1 + 0.2 = exactly 0.30 (not 0.30000000000000004)
Money sum = Money.of("0.10", "USD").add(Money.of("0.20", "USD"));

// Percentage helpers
Money tax   = price.percent(new BigDecimal("8.5"));   // USD 1.70
Money total = price.add(tax);                          // USD 21.69
Money disc  = price.subtractPercent(new BigDecimal("10")); // USD 17.99

// Allocation — parts always sum EXACTLY to the original (no lost cents)
Money[] parts = total.allocate(3);    // [7.23, 7.23, 7.23] — sum = 21.69 exactly

// Minor units — for Stripe, Adyen, card networks
Money m   = Money.ofMinorUnits(1999, "USD");  // USD 19.99
long  c   = m.toMinorUnits();                 // 1999

// FX — explicit rate, never implicit
Money eur = usd.convertTo("EUR", new BigDecimal("0.92")); // EUR 92.00
```

Key guarantees:

- `RoundingMode.HALF_EVEN` (banker's rounding) everywhere — no systematic bias
- Cross-currency arithmetic throws `CurrencyMismatchException`
- `equals()` uses `compareTo()` — `"2.0"` equals `"2.00"`
- Scale is always fixed to the currency's ISO 4217 minor unit
- Serialises to/from JSON as `{ "amount": "19.99", "currency": "USD" }`

---

## Wallet Transaction Types


| Type               | Direction       | When used                                                    |
| ------------------ | --------------- | ------------------------------------------------------------ |
| `DEPOSIT`          | Credit          | Cash in — bank transfer, card top-up                        |
| `WITHDRAWAL`       | Debit           | Cash out — to bank account                                  |
| `PAYMENT_SENT`     | Debit           | Outbound payment to another party                            |
| `PAYMENT_RECEIVED` | Credit          | Inbound payment from another party                           |
| `FEE`              | Debit           | Platform or processing fee                                   |
| `REFUND`           | Credit          | Reversal of a previous debit;`relatedTxId` links to original |
| `FX_CONVERSION`    | Debit or Credit | One leg of a currency conversion                             |
| `ADJUSTMENT`       | Either          | Manual correction                                            |

---

## Account Type Balance Rules


| Type        | Normal balance | Formula             |
| ----------- | -------------- | ------------------- |
| `ASSET`     | Debit          | `Debits − Credits` |
| `EXPENSE`   | Debit          | `Debits − Credits` |
| `LIABILITY` | Credit         | `Credits − Debits` |
| `EQUITY`    | Credit         | `Credits − Debits` |
| `REVENUE`   | Credit         | `Credits − Debits` |

A positive balance always means the account is moving in its expected direction.

---

## Journal Entry Status Flow

```
DRAFT ──── post() ────► POSTED ──── createReversal() ────► REVERSED
```

`DRAFT` exists only in memory during the `Consumer<JournalEntry>` callback and is never
persisted until `post()` succeeds. Once `POSTED`, an entry is immutable — corrections
require a new reversing entry.

---

## Test Suite

```bash
mvn test
```

**193 tests** across three test classes — no Spring context needed for unit tests.


| File                | Tests | What is covered                                                                    |
| ------------------- | ----- | ---------------------------------------------------------------------------------- |
| `LedgerServiceTest` | 52    | `LedgerService` — all repos `@Mock`, service `@InjectMocks`, call counts verified |
| `MoneyTest`         | 79    | `Money` — arithmetic, rounding, allocation, FX, formatting, edge cases            |
| `WalletTest`        | 62    | `Wallet` + `WalletService` — including a 50-thread concurrency race test          |

### LedgerServiceTest breakdown


| Group               | Tests |
| ------------------- | ----- |
| Money arithmetic    | 5     |
| JournalEntry domain | 7     |
| `createAccount`     | 3     |
| `getAccount`        | 2     |
| Balance queries     | 6     |
| `post()`            | 6     |
| `transfer()`        | 4     |
| `reverse()`         | 4     |
| Trial balance       | 3     |
| Audit trail         | 3     |
| `closeAccount`      | 3     |
| `getAllAccounts`    | 1     |
| Interaction counts  | 3     |

### MoneyTest breakdown


| Group                                 | Tests |
| ------------------------------------- | ----- |
| Factories (incl. 0.1+0.2 double trap) | 10    |
| Arithmetic                            | 11    |
| Percentage helpers (parameterised)    | 9     |
| Allocation — equal splits            | 10    |
| Allocation — proportional splits     | 7     |
| Foreign exchange                      | 4     |
| Currency mismatch                     | 4     |
| Predicates                            | 9     |
| Min / max                             | 3     |
| Minor unit conversion                 | 3     |
| Equality, hashCode, compareTo         | 7     |
| Formatting                            | 2     |

### WalletTest breakdown


| Group                                    | Tests |
| ---------------------------------------- | ----- |
| Construction                             | 6     |
| `credit()`                               | 7     |
| `debit()` + overdraft guard              | 9     |
| Balance computation                      | 5     |
| Statement / running balance              | 4     |
| Idempotency                              | 6     |
| Refunds                                  | 6     |
| Snapshots                                | 2     |
| Wallet lifecycle                         | 5     |
| Currency mismatch                        | 2     |
| `WalletService` — transfers, FX, totals | 7     |
| Concurrency — 50-thread race condition  | 2     |

---

## Browser Dashboard

`src/main/resources/static/index.html` is served at `http://localhost:8080`.

- Sidebar with all 25 endpoints grouped by subsystem, each badged `GET` / `POST` / `DELETE`
- Dynamic line builder for compound journal entries — add as many debit/credit lines as needed
- Syntax-highlighted JSON response viewer with HTTP status and latency
- Configurable base URL in the top bar — point it at any environment
- `Cmd / Ctrl + Enter` sends the current request
- Toast notifications for success and error responses

---

## Production — Switch to PostgreSQL

**1. Apply the schema:**

```bash
psql -d ledger -f src/main/resources/schema-postgres.sql
```

**2. Update `application.properties`:**

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/ledger
spring.datasource.username=ledger_user
spring.datasource.password=secret
spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect
spring.jpa.hibernate.ddl-auto=validate
spring.jpa.show-sql=false
ledger.seed-data.enabled=false
```

The PostgreSQL schema includes immutability triggers that enforce the append-only
rule at the database level — even a direct SQL `UPDATE` or `DELETE` on `ledger_entries`
will be rejected by the database trigger.

For production wallet persistence, replace the in-memory `ConcurrentHashMap` in
`WalletService` with a JPA repository and `@Transactional` + `SELECT FOR UPDATE` locking.

---

## Key Design Decisions

**`BigDecimal` everywhere, `double` nowhere.**
`0.1 + 0.2` in IEEE 754 = `0.30000000000000004`. At transaction scale this is real money.
`Money` uses `BigDecimal` with `RoundingMode.HALF_EVEN` (banker's rounding) — it eliminates
the systematic upward bias of `HALF_UP` over millions of operations.

**Append-only ledger.**
`ledger_entries` rows are never modified. The current balance is always `SUM(amount) WHERE side = 'DEBIT'`.
This guarantees a complete audit trail, correct point-in-time balance at any past date,
and zero risk of a stale cached balance.

**Balances are computed, never stored.**
There is no `balance` column anywhere in the schema. Storing a balance creates a dual-write
problem — the entry and the balance must be written atomically, or they diverge.
Deriving from the log is always consistent by construction.

**Idempotency keys on every mutation.**
Networks fail and clients retry. Without idempotency, a retried payment charges the customer
twice. Every mutation accepts an optional `referenceId`. A duplicate key throws `409`
immediately — the client can safely retry without fear of double-posting.

**Per-wallet locking in `WalletService`.**
Without serialisation, two threads can simultaneously read a sufficient balance, both decide
to post, and together overdraw the wallet. A `ReentrantLock` per wallet serialises all writes.
Transfers acquire both locks in UUID order to prevent deadlocks.

**`Consumer<JournalEntry>` builder pattern.**
Callers build compound entries (2, 3, or more lines) in a single callback. The service owns
the idempotency check, balance validation, and save — callers never touch the persistence layer.
