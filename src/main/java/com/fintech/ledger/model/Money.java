package com.fintech.ledger.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Immutable value object representing a monetary amount with currency.
 *
 * Rules:
 *  - Always BigDecimal — never double/float.
 *  - Scale fixed to the currency's default fraction digits (2 for USD).
 *  - Arithmetic operations enforce same-currency constraint.
 *  - RoundingMode.HALF_EVEN (banker's rounding) used throughout.
 */
public final class Money implements Comparable<Money> {

    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    private final BigDecimal amount;
    private final Currency  currency;

    private Money(BigDecimal amount, Currency currency) {
        int scale    = currency.getDefaultFractionDigits();
        this.amount  = amount.setScale(scale, ROUNDING);
        this.currency = currency;
    }

    // ── Factories ──────────────────────────────────────────────────────────────

    public static Money of(BigDecimal amount, String currencyCode) {
        return new Money(amount, Currency.getInstance(currencyCode));
    }

    public static Money of(String amount, String currencyCode) {
        return of(new BigDecimal(amount), currencyCode);
    }

    public static Money ofCents(long cents, String currencyCode) {
        Currency c    = Currency.getInstance(currencyCode);
        int scale     = c.getDefaultFractionDigits();
        BigDecimal bd = BigDecimal.valueOf(cents).movePointLeft(scale);
        return new Money(bd, c);
    }

    public static Money zero(String currencyCode) {
        return of(BigDecimal.ZERO, currencyCode);
    }

    // ── Arithmetic ─────────────────────────────────────────────────────────────

    public Money add(Money other) {
        assertSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money subtract(Money other) {
        assertSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public Money abs() {
        return new Money(amount.abs(), currency);
    }

    public Money multiply(BigDecimal factor) {
        return new Money(amount.multiply(factor), currency);
    }

    // ── Predicates ─────────────────────────────────────────────────────────────

    public boolean isPositive()    { return amount.compareTo(BigDecimal.ZERO) > 0; }
    public boolean isNegative()    { return amount.compareTo(BigDecimal.ZERO) < 0; }
    public boolean isZero()        { return amount.compareTo(BigDecimal.ZERO) == 0; }
    public boolean isNonNegative() { return amount.compareTo(BigDecimal.ZERO) >= 0; }

    public boolean isGreaterThan(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount) > 0;
    }

    public boolean isLessThan(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount) < 0;
    }

    @Override
    public int compareTo(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount);
    }

    // ── Accessors ──────────────────────────────────────────────────────────────

    public BigDecimal getAmount()   { return amount; }
    public Currency getCurrency()   { return currency; }
    public String getCurrencyCode() { return currency.getCurrencyCode(); }

    // ── Internal ───────────────────────────────────────────────────────────────

    private void assertSameCurrency(Money other) {
        if (!currency.equals(other.currency))
            throw new IllegalArgumentException(
                "Currency mismatch: " + currency + " vs " + other.currency);
    }

    // ── Object ─────────────────────────────────────────────────────────────────

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Money m)) return false;
        return amount.compareTo(m.amount) == 0 && currency.equals(m.currency);
    }

    @Override
    public int hashCode() {
        return Objects.hash(amount.stripTrailingZeros(), currency);
    }

    @Override
    public String toString() {
        return currency.getCurrencyCode() + " " + amount.toPlainString();
    }
}
