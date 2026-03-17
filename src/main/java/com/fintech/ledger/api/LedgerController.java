package com.fintech.ledger.api;

import com.fintech.ledger.model.*;
import com.fintech.ledger.service.LedgerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

// FIX #5: removed unused `import org.springframework.http.ResponseEntity`

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Double-Entry Ledger", description = "Accounts, journal entries, balances, and trial balance")
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    // ── Accounts ───────────────────────────────────────────────────────────────

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a new ledger account")
    public AccountResponse createAccount(@Valid @RequestBody CreateAccountRequest req) {
        Account account = ledgerService.createAccount(
            req.code(), req.name(), req.type(), req.currency());
        return AccountResponse.from(account);
    }

    @GetMapping("/accounts")
    @Operation(summary = "List all accounts")
    public List<AccountResponse> listAccounts() {
        return ledgerService.getAllAccounts().stream()
            .map(AccountResponse::from)
            .toList();
    }

    @GetMapping("/accounts/{code}")
    @Operation(summary = "Get account by code")
    public AccountResponse getAccount(@PathVariable String code) {
        return AccountResponse.from(ledgerService.getAccount(code));
    }

    @GetMapping("/accounts/{code}/balance")
    @Operation(summary = "Get current balance (or historical balance with ?asOf=...)")
    public BalanceResponse getBalance(
            @PathVariable String code,
            @RequestParam(required = false) Instant asOf) {
        AccountBalance balance = asOf != null
            ? ledgerService.getBalanceAsOf(code, asOf)
            : ledgerService.getBalance(code);
        return BalanceResponse.from(balance);
    }

    @GetMapping("/accounts/{code}/history")
    @Operation(summary = "Full transaction history (audit trail) for an account")
    public List<LedgerEntryResponse> getHistory(@PathVariable String code) {
        return ledgerService.getAccountHistory(code).stream()
            .map(LedgerEntryResponse::from)
            .toList();
    }

    @DeleteMapping("/accounts/{code}")
    @Operation(summary = "Close an account (only allowed when balance is zero)")
    public AccountResponse closeAccount(@PathVariable String code) {
        return AccountResponse.from(ledgerService.closeAccount(code));
    }

    // ── Journal entries ────────────────────────────────────────────────────────

    @PostMapping("/journal-entries")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Post a compound journal entry (2+ lines)")
    public JournalEntryResponse postEntry(@Valid @RequestBody PostEntryRequest req) {
        JournalEntry entry = ledgerService.post(
            req.description(),
            req.referenceId(),
            je -> req.lines().forEach(line -> {
                Account account = ledgerService.getAccount(line.accountCode());
                Money   amount  = Money.of(line.amount(), line.currency());
                if (line.side() == Side.DEBIT) je.debit(account, amount);
                else                           je.credit(account, amount);
            })
        );
        return JournalEntryResponse.from(entry);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Simple two-account transfer")
    public JournalEntryResponse transfer(@Valid @RequestBody TransferRequest req) {
        Money amount = Money.of(req.amount(), req.currency());
        JournalEntry entry = ledgerService.transfer(
            req.fromAccount(), req.toAccount(), amount,
            req.description(), req.referenceId());
        return JournalEntryResponse.from(entry);
    }

    @PostMapping("/journal-entries/{id}/reverse")
    @Operation(summary = "Reverse a posted journal entry")
    public JournalEntryResponse reverse(
            @PathVariable UUID id,
            @RequestParam @NotBlank String reason) {
        return JournalEntryResponse.from(ledgerService.reverse(id, reason));
    }

    // ── Trial balance ──────────────────────────────────────────────────────────

    @GetMapping("/trial-balance")
    @Operation(summary = "Trial balance — total debits MUST equal total credits")
    public TrialBalanceResponse getTrialBalance(
            @RequestParam(defaultValue = "USD") String currency) {
        return TrialBalanceResponse.from(ledgerService.getTrialBalance(currency));
    }

    // ── Request DTOs ───────────────────────────────────────────────────────────

    public record CreateAccountRequest(
        @NotBlank                       String      code,
        @NotBlank                       String      name,
        @NotNull                        AccountType type,
        @NotBlank @Size(min=3, max=3)   String      currency
    ) {}

    public record PostEntryRequest(
        @NotBlank                       String          description,
                                        String          referenceId,   // nullable = no idempotency
        // FIX #14: @NotEmpty is redundant — @Size(min=2) is the real constraint
        @NotNull @Size(min=2, message="A journal entry requires at least 2 lines")
                                        List<LineRequest> lines
    ) {}

    public record LineRequest(
        @NotBlank                               String      accountCode,
        @NotNull                                Side        side,
        @NotNull @DecimalMin("0.01")            BigDecimal  amount,
        @NotBlank @Size(min=3, max=3)           String      currency
    ) {}

    public record TransferRequest(
        @NotBlank                       String      fromAccount,
        @NotBlank                       String      toAccount,
        @NotNull  @DecimalMin("0.01")   BigDecimal  amount,
        @NotBlank @Size(min=3, max=3)   String      currency,
        @NotBlank                       String      description,
                                        String      referenceId
    ) {}

    // ── Response DTOs ──────────────────────────────────────────────────────────

    public record AccountResponse(
            UUID id, String code, String name,
            AccountType type, String currency,
            String status, Instant createdAt) {
        static AccountResponse from(Account a) {
            return new AccountResponse(
                a.getId(), a.getCode(), a.getName(),
                a.getType(), a.getCurrency(),
                a.isOpen() ? "OPEN" : "CLOSED",
                a.getCreatedAt());
        }
    }

    public record BalanceResponse(
            String accountCode, String currency,
            BigDecimal totalDebits, BigDecimal totalCredits,
            BigDecimal balance, boolean normalBalance, Instant asOf) {
        static BalanceResponse from(AccountBalance b) {
            return new BalanceResponse(
                b.account().getCode(), b.account().getCurrency(),
                b.totalDebits().getAmount(), b.totalCredits().getAmount(),
                b.balance().getAmount(), b.isNormalBalance(), b.asOf());
        }
    }

    public record JournalEntryResponse(
            UUID id, String description, String referenceId,
            String status, Instant postedAt,
            List<LedgerEntryResponse> lines) {
        static JournalEntryResponse from(JournalEntry je) {
            return new JournalEntryResponse(
                je.getId(), je.getDescription(), je.getReferenceId(),
                je.getStatus().name(), je.getPostedAt(),
                je.getLines().stream().map(LedgerEntryResponse::from).toList());
        }
    }

    public record LedgerEntryResponse(
            UUID id, String accountCode,
            String side, BigDecimal amount, String currency) {
        static LedgerEntryResponse from(LedgerEntry le) {
            return new LedgerEntryResponse(
                le.getId(), le.getAccount().getCode(),
                le.getSide().name(), le.getRawAmount(), le.getCurrency());
        }
    }

    public record TrialBalanceResponse(
            List<BalanceResponse> accounts,
            BigDecimal totalDebits, BigDecimal totalCredits,
            boolean balanced, Instant asOf) {
        static TrialBalanceResponse from(TrialBalance tb) {
            return new TrialBalanceResponse(
                tb.accounts().stream().map(BalanceResponse::from).toList(),
                tb.totalDebits().getAmount(), tb.totalCredits().getAmount(),
                tb.isBalanced(), tb.asOf());
        }
    }
}
