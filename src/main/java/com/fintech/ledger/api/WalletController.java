package com.fintech.ledger.api;

import com.fintech.ledger.dtos.wallet.*;
import com.fintech.ledger.enums.TransactionType;
import com.fintech.ledger.model.Money;
import com.fintech.ledger.model.wallet.StatementLine;
import com.fintech.ledger.model.wallet.Transaction;
import com.fintech.ledger.model.wallet.Wallet;
import com.fintech.ledger.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * REST API for the Wallet subsystem.
 *
 * Base path: /api/v1/wallets
 *
 * Endpoints:
 *   POST   /wallets                              — create wallet
 *   GET    /wallets/{id}                         — get wallet info
 *   GET    /wallets/{id}/balance                 — current balance
 *   GET    /wallets/{id}/balance?asOf=           — historical balance
 *   GET    /wallets/{id}/statement               — full statement with running balance
 *   GET    /wallets/{id}/transactions            — raw transaction log
 *   POST   /wallets/{id}/deposit                 — deposit money
 *   POST   /wallets/{id}/withdraw                — withdraw money
 *   POST   /wallets/{id}/send                    — outbound payment
 *   POST   /wallets/{id}/receive                 — inbound payment
 *   POST   /wallets/{id}/fee                     — charge a fee
 *   POST   /wallets/{id}/refund/{txId}           — refund a transaction
 *   POST   /wallets/transfer                     — wallet-to-wallet transfer
 *   POST   /wallets/convert                      — FX conversion between wallets
 *   DELETE /wallets/{id}                         — close wallet
 */
@RestController
@RequestMapping("/api/v1/wallets")
@Tag(name = "Wallet", description = "Multi-currency wallet with append-only ledger")
@RequiredArgsConstructor

public class WalletController {

    private final WalletService walletService;


    // ── Lifecycle ──────────────────────────────────────────────────────────────

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a new wallet")
    public WalletResponse create(@Valid @RequestBody CreateWalletRequest req) {
        Money overdraftLimit = req.overdraftLimit() != null
                ? Money.of(req.overdraftLimit(), req.currency())
                : Money.zero(req.currency());

        Wallet wallet = walletService.create(
                req.ownerId(), req.currency(), req.name(), overdraftLimit);
        return WalletResponse.from(wallet);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get wallet details")
    public WalletResponse getWallet(@PathVariable UUID id) {
        return WalletResponse.from(walletService.findById(id));
    }

    @GetMapping("/owner/{ownerId}")
    @Operation(summary = "List all wallets for an owner")
    public List<WalletResponse> listByOwner(@PathVariable String ownerId) {
        return walletService.findByOwner(ownerId).stream()
                .map(WalletResponse::from)
                .toList();
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Close a wallet (balance must be zero)")
    public WalletResponse close(@PathVariable UUID id) {
        walletService.close(id);
        return WalletResponse.from(walletService.findById(id));
    }

    // ── Balance & history ──────────────────────────────────────────────────────

    @GetMapping("/{id}/balance")
    @Operation(summary = "Get balance — optionally at a point in time with ?asOf=")
    public BalanceResponse getBalance(
            @PathVariable UUID id,
            @RequestParam(required = false) Instant asOf) {
        Money balance = asOf != null
                ? walletService.getBalanceAsOf(id, asOf)
                : walletService.getBalance(id);
        Wallet w = walletService.findById(id);
        // getTotalCredits/Debits read from the in-memory domain log (mirrors the ledger)
        return new BalanceResponse(id, balance.getCurrencyCode(),
                balance.getAmount(),
                w.getTotalCredits().getAmount(),
                w.getTotalDebits().getAmount(),
                asOf != null ? asOf : Instant.now());
    }

    @GetMapping("/{id}/statement")
    @Operation(summary = "Get full statement with running balance after each transaction")
    public List<StatementLineResponse> getStatement(@PathVariable UUID id) {
        return walletService.findById(id).getStatement().stream()
                .map(StatementLineResponse::from)
                .toList();
    }

    @GetMapping("/{id}/transactions")
    @Operation(summary = "Get raw transaction log")
    public List<TransactionResponse> getTransactions(@PathVariable UUID id) {
        return walletService.findById(id).getLog().stream()
                .map(TransactionResponse::from)
                .toList();
    }

    // ── Single-wallet operations ───────────────────────────────────────────────

    @PostMapping("/{id}/deposit")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Deposit money into a wallet")
    public TransactionResponse deposit(
            @PathVariable UUID id,
            @Valid @RequestBody MoneyOperationRequest req) {
        Transaction tx = walletService.deposit(
                id, Money.of(req.amount(), req.currency()), req.referenceId());
        return TransactionResponse.from(tx);
    }

    @PostMapping("/{id}/withdraw")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Withdraw money from a wallet")
    public TransactionResponse withdraw(
            @PathVariable UUID id,
            @Valid @RequestBody MoneyOperationRequest req) {
        Transaction tx = walletService.withdraw(
                id, Money.of(req.amount(), req.currency()), req.referenceId());
        return TransactionResponse.from(tx);
    }

    @PostMapping("/{id}/send")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Record an outbound payment from a wallet")
    public TransactionResponse sendPayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentRequest req) {
        Transaction tx = walletService.sendPayment(
                id, Money.of(req.amount(), req.currency()),
                req.description(), req.referenceId());
        return TransactionResponse.from(tx);
    }

    @PostMapping("/{id}/receive")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Record an inbound payment to a wallet")
    public TransactionResponse receivePayment(
            @PathVariable UUID id,
            @Valid @RequestBody PaymentRequest req) {
        Transaction tx = walletService.receivePayment(
                id, Money.of(req.amount(), req.currency()),
                req.description(), req.referenceId());
        return TransactionResponse.from(tx);
    }

    @PostMapping("/{id}/fee")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Charge a fee to a wallet")
    public TransactionResponse chargeFee(
            @PathVariable UUID id,
            @Valid @RequestBody FeeRequest req) {
        Transaction tx = walletService.chargeFee(
                id, Money.of(req.amount(), req.currency()), req.description(), req.transactionType());
        return TransactionResponse.from(tx);
    }

    @PostMapping("/{id}/refund/{txId}")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Refund a previous debit transaction (full or partial)")
    public TransactionResponse refund(
            @PathVariable UUID id,
            @PathVariable UUID txId,
            @Valid @RequestBody RefundRequest req) {
        Transaction tx = walletService.refund(
                id, txId, Money.of(req.amount(), req.currency()), req.referenceId());
        return TransactionResponse.from(tx);
    }

    // ── Cross-wallet operations ────────────────────────────────────────────────

    @PostMapping("/transfer")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Transfer between two wallets in the same currency")
    public TransferResponse transfer(@Valid @RequestBody TransferRequest req) {
        Transaction[] txs = walletService.transfer(
                req.fromWalletId(), req.toWalletId(),
                Money.of(req.amount(), req.currency()),
                req.description(), req.referenceId());
        return new TransferResponse(
                TransactionResponse.from(txs[0]),
                TransactionResponse.from(txs[1]));
    }

    @PostMapping("/convert")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "FX conversion between two wallets owned by the same user")
    public TransferResponse convert(@Valid @RequestBody ConvertRequest req) {
        Transaction[] txs = walletService.convertCurrency(
                req.fromWalletId(), req.toWalletId(),
                Money.of(req.amount(), req.fromCurrency()),
                req.fxRate(), req.referenceId());
        return new TransferResponse(
                TransactionResponse.from(txs[0]),
                TransactionResponse.from(txs[1]));
    }

    // ── Request DTOs ───────────────────────────────────────────────────────────

    public record CreateWalletRequest(
            @NotBlank String ownerId,
            @NotBlank String name,
            @NotBlank @Size(min=3,max=3) String currency,
            BigDecimal overdraftLimit   // null = no overdraft
    ) {}

    public record MoneyOperationRequest(
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String currency,
            String referenceId
    ) {}

    public record PaymentRequest(
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String currency,
            @NotBlank String description,
            String referenceId
    ) {}

    public record FeeRequest(
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String currency,
            @NotBlank String description,
            @NotNull TransactionType transactionType
            ) {}

    public record RefundRequest(
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String currency,
            String referenceId
    ) {}

    public record TransferRequest(
            @NotNull UUID fromWalletId,
            @NotNull UUID toWalletId,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String currency,
            @NotBlank String description,
            String referenceId
    ) {}

    public record ConvertRequest(
            @NotNull UUID fromWalletId,
            @NotNull UUID toWalletId,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(min=3,max=3) String fromCurrency,
            @NotNull @DecimalMin("0.000001") BigDecimal fxRate,
            String referenceId
    ) {}










}
