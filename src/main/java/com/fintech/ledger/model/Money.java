package com.fintech.ledger.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.*;

/**
 * Immutable value object representing a monetary amount with its currency.
 *
 * Design rules enforced by this class:
 *
 *   1. NEVER double or float — always BigDecimal.
 *   2. Scale is fixed to the currency's ISO 4217 minor unit
 *      (2 for USD/EUR, 0 for JPY, 3 for KWD). All arithmetic preserves scale.
 *   3. RoundingMode.HALF_EVEN (banker's rounding) throughout. Eliminates the
 *      systematic upward bias of HALF_UP over large transaction volumes.
 *   4. Amount may be negative (to represent a deficit or debit in context).
 *      Guards like isPositive() make intent explicit at call sites.
 *   5. Cross-currency arithmetic is forbidden. Convert first via convertTo().
 *   6. Allocation (splitting) uses the largest-remainder method so parts
 *      always sum EXACTLY to the original — no lost or gained cent.
 *   7. equals() uses compareTo(), so Money.of("2.0","USD") and
 *      Money.of("2.00","USD") are equal despite different BigDecimal scales.
 *
 * Usage:
 *   Money price = Money.of("19.99", "USD");
 *   Money tax   = price.percent(new BigDecimal("8.5"));   // USD 1.70
 *   Money total = price.add(tax);                         // USD 21.69
 *   Money[] installments = total.allocate(3);             // [7.23, 7.23, 7.23]
 */
@Slf4j
@Getter
public final class Money implements Comparable<Money> {

    // ── Constants ──────────────────────────────────────────────────────────────

    /** Rounding mode used for all arithmetic. Eliminates systematic bias. */
    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    /**
     * MathContext for percentage/rate calculations.
     * 10 significant digits is more than enough for any realistic monetary rate.
     */
    private static final MathContext RATE_CONTEXT = new MathContext(10, ROUNDING);

    // ── State (both fields are non-null by construction) ───────────────────────

    private final BigDecimal amount;
    private final Currency   currency;

    // ── Private constructor ────────────────────────────────────────────────────

    private Money(BigDecimal amount, Currency currency) {
        Objects.requireNonNull(amount,   "amount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");

//        assertValidCurrency();
        int scale = currency.getDefaultFractionDigits();

        if(scale < 0) {
            throw new IllegalArgumentException("Invalid currency");

        }

        // scale < 0 means "no defined scale" (rare exotic currencies) — skip setScale
        this.amount  = scale >= 0 ? amount.setScale(scale, ROUNDING) : amount;
        this.currency = currency;
    }

    // ── Factories ──────────────────────────────────────────────────────────────

    /**
     * Primary factory. {@code amount} is a BigDecimal — no precision lost.
     *
     *   Money.of(new BigDecimal("19.99"), "USD")
     */
    public static Money of(BigDecimal amount, String currencyCode) {
        return new Money(amount, Currency.getInstance(currencyCode));
    }

    /**
     * String factory — the preferred way to express literal amounts.
     * Always pass a string literal, never a double literal:
     *
     *   Money.of("19.99", "USD")    CORRECT
     *   Money.of(19.99,   "USD")    WRONG — double is already imprecise
     */
    public static Money of(String amount, String currencyCode) {
        return of(new BigDecimal(amount), currencyCode);
    }



    public static Money ofCents(long cents, String currencyCode) {
        Currency c = Currency.getInstance(currencyCode);
        int scale = c.getDefaultFractionDigits();
        BigDecimal bd = BigDecimal.valueOf(cents).movePointLeft(scale);
        return new Money(bd, c);
    }



    /**
     * Minor-unit (cents) factory — for payment processors that send integers.
     * Stripe, Adyen, and most card networks transmit amounts in minor units.
     *
     *   Money.ofMinorUnits(1999, "USD")  →  USD 19.99
     *   Money.ofMinorUnits(500,  "JPY")  →  JPY 500   (JPY has 0 decimal places)
     *   Money.ofMinorUnits(1000, "KWD")  →  KWD 1.000 (KWD has 3 decimal places)
     */
    public static Money ofMinorUnits(long minorUnits, String currencyCode) {
        Currency c    = Currency.getInstance(currencyCode);
        int scale     = Math.max(c.getDefaultFractionDigits(), 0);
        BigDecimal bd = BigDecimal.valueOf(minorUnits).movePointLeft(scale);
        return new Money(bd, c);
    }

    /**
     * Zero factory — useful as a stream accumulator.
     *
     *   Money total = items.stream()
     *       .map(Item::getPrice)
     *       .reduce(Money.zero("USD"), Money::add);
     */
    public static Money zero(String currencyCode) {
        return of(BigDecimal.ZERO, currencyCode);
    }

    /**
     * Jackson JSON deserialisation: { "amount": "19.99", "currency": "USD" }
     * Accepts a string amount to avoid any double parsing.
     */
    @JsonCreator
    public static Money fromJson(
            @JsonProperty("amount")   String amount,
            @JsonProperty("currency") String currency) {
        return of(amount, currency);
    }

    // ── Basic arithmetic ───────────────────────────────────────────────────────

    /** Returns a new Money equal to {@code this + other}. */
    public Money add(Money other) {
        assertSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    /** Returns a new Money equal to {@code this - other}. */
    public Money subtract(Money other) {
        assertSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    /**
     * Returns a new Money equal to {@code this * factor}.
     * The factor is a dimensionless multiplier (e.g. {@code new BigDecimal("0.029")}
     * for a 2.9% rate). The result is rescaled to the currency's minor unit.
     *
     *   Money fee = price.multiply(new BigDecimal("0.029"));
     */
    public Money multiply(BigDecimal factor) {
        return new Money(amount.multiply(factor, RATE_CONTEXT), currency);
    }

    /**
     * Returns a new Money equal to {@code this / divisor}.
     * Uses HALF_EVEN rounding. Prefer {@link #allocate(int)} if you need the
     * parts to sum back to exactly the original amount.
     */
    public Money divide(BigDecimal divisor) {
        return new Money(
                amount.divide(divisor, currency.getDefaultFractionDigits(), ROUNDING),
                currency
        );
    }

    /** Returns a new Money with the sign flipped. */
    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    /** Returns a new Money with the absolute value. */
    public Money abs() {
        return new Money(amount.abs(), currency);
    }

    // ── Percentage helpers ─────────────────────────────────────────────────────

    /**
     * Returns {@code percentage}% of this amount.
     *
     *   Money.of("200.00", "USD").percent(new BigDecimal("8.5"))
     *   →  USD 17.00
     */
    public Money percent(BigDecimal percentage) {
        return multiply(percentage.divide(new BigDecimal("100"), RATE_CONTEXT));
    }

    /**
     * Returns this amount plus {@code percentage}% of itself (e.g. add VAT).
     *
     *   price.addPercent(new BigDecimal("20"))   // price + 20% VAT
     */
    public Money addPercent(BigDecimal percentage) {
        return add(percent(percentage));
    }

    /**
     * Returns this amount minus {@code percentage}% of itself (e.g. discount).
     *
     *   price.subtractPercent(new BigDecimal("10"))  // 10% off
     */
    public Money subtractPercent(BigDecimal percentage) {
        return subtract(percent(percentage));
    }

    // ── Allocation (guaranteed-exact splitting) ────────────────────────────────

    /**
     * Splits this amount into {@code n} nearly-equal parts that sum EXACTLY
     * to the original. Uses the largest-remainder method.
     *
     * Example:
     *   Money.of("10.00", "USD").allocate(3)
     *   →  [USD 3.34, USD 3.33, USD 3.33]
     *   sum = USD 10.00  ✓
     *
     * The larger parts come first. Never use divide() + multiply-back for this;
     * that loses the remainder cent.
     *
     * @param n number of parts, must be >= 1
     */
    public Money[] allocate(int n) {
        if (n <= 0)
            throw new IllegalArgumentException("allocate: n must be >= 1, got " + n);

        int scale = Math.max(currency.getDefaultFractionDigits(), 0);
        BigDecimal low  = amount.divide(BigDecimal.valueOf(n), scale, RoundingMode.DOWN);
        BigDecimal high = low.add(BigDecimal.ONE.movePointLeft(scale));

        // How many "high" parts do we need?
        long total   = amount.movePointRight(scale).setScale(0, ROUNDING).longValue();
        long lowVal  = low.movePointRight(scale).setScale(0, ROUNDING).longValue();
        long highCount = total - (lowVal * n);

        Money highMoney = new Money(high, currency);
        Money lowMoney  = new Money(low,  currency);

        Money[] parts = new Money[n];
        for (int i = 0; i < n; i++) {
            parts[i] = i < highCount ? highMoney : lowMoney;
        }
        return parts;
    }

    /**
     * Splits this amount proportionally to the given ratios. Parts sum EXACTLY
     * to the original. Larger-remainder parts come first.
     *
     * Example:
     *   Money.of("100.00", "USD").allocate(70, 30)
     *   →  [USD 70.00, USD 30.00]
     *
     *   Money.of("10.00", "USD").allocate(1, 1, 1)
     *   →  [USD 3.34, USD 3.33, USD 3.33]
     *
     * @param ratios non-negative longs; must not all be zero
     */
    public Money[] allocate(long... ratios) {
        if (ratios == null || ratios.length == 0)
            throw new IllegalArgumentException("allocate: ratios must not be empty");

        long totalRatio = 0;
        for (long r : ratios) {
            if (r < 0) throw new IllegalArgumentException(
                    "allocate: ratios must be non-negative, got " + r);
            totalRatio += r;
        }
        if (totalRatio == 0)
            throw new IllegalArgumentException("allocate: sum of ratios must be > 0");

        int scale  = Math.max(currency.getDefaultFractionDigits(), 0);
        long minor = amount.movePointRight(scale).setScale(0, ROUNDING).longValue();

        long[] shares     = new long[ratios.length];
        long[] remainders = new long[ratios.length];
        long allocated    = 0;

        for (int i = 0; i < ratios.length; i++) {
            long raw       = minor * ratios[i];
            shares[i]      = raw / totalRatio;
            remainders[i]  = raw % totalRatio;
            allocated     += shares[i];
        }

        // Distribute leftover minor units to those with the largest remainders
        long leftover = minor - allocated;
        Integer[] idx = new Integer[ratios.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Long.compare(remainders[b], remainders[a]));
        for (int i = 0; i < Math.abs(leftover); i++) {
            shares[idx[i]] += leftover > 0 ? 1 : -1;
        }

        Money[] parts = new Money[ratios.length];
        for (int i = 0; i < ratios.length; i++) {
            parts[i] = Money.ofMinorUnits(shares[i], currency.getCurrencyCode());
        }
        return parts;
    }

    // ── Foreign exchange ───────────────────────────────────────────────────────

    /**
     * Converts this amount to another currency at the given exchange rate.
     * Rate meaning: 1 unit of this currency = {@code rate} units of target.
     *
     *   Money.of("100.00", "USD").convertTo("EUR", new BigDecimal("0.92"))
     *   →  EUR 92.00
     *
     * Always persist the rate used at conversion time for audit purposes.
     *
     * @param targetCurrencyCode ISO 4217 code of the target currency
     * @param rate               positive exchange rate
     */
    public Money convertTo(String targetCurrencyCode, BigDecimal rate) {
        if (rate.compareTo(BigDecimal.ZERO) <= 0)
            throw new IllegalArgumentException(
                    "Exchange rate must be positive, got: " + rate);
        return Money.of(amount.multiply(rate, RATE_CONTEXT), targetCurrencyCode);
    }

    // ── Min / max ──────────────────────────────────────────────────────────────

    /** Returns the larger of {@code this} and {@code other}. */
    public Money max(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount) >= 0 ? this : other;
    }

    /** Returns the smaller of {@code this} and {@code other}. */
    public Money min(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount) <= 0 ? this : other;
    }

    // ── Predicates ─────────────────────────────────────────────────────────────

    public boolean isPositive()            { return amount.compareTo(BigDecimal.ZERO) > 0; }
    public boolean isNegative()            { return amount.compareTo(BigDecimal.ZERO) < 0; }
    public boolean isZero()                { return amount.compareTo(BigDecimal.ZERO) == 0; }
    public boolean isNonNegative()         { return amount.compareTo(BigDecimal.ZERO) >= 0; }
    public boolean isNonPositive()         { return amount.compareTo(BigDecimal.ZERO) <= 0; }

    public boolean isGreaterThan(Money o)          { assertSameCurrency(o); return amount.compareTo(o.amount) > 0; }
    public boolean isGreaterThanOrEqualTo(Money o) { assertSameCurrency(o); return amount.compareTo(o.amount) >= 0; }
    public boolean isLessThan(Money o)             { assertSameCurrency(o); return amount.compareTo(o.amount) < 0; }
    public boolean isLessThanOrEqualTo(Money o)    { assertSameCurrency(o); return amount.compareTo(o.amount) <= 0; }
    public boolean hasSameCurrency(Money o)        { return currency.equals(o.currency); }

    // ── Conversion ─────────────────────────────────────────────────────────────

    /**
     * Returns the amount in integer minor units (cents).
     * USD 19.99 → 1999L
     * JPY 500   → 500L
     */
    public long toMinorUnits() {
        int scale = Math.max(currency.getDefaultFractionDigits(), 0);
        return amount.movePointRight(scale).setScale(0, ROUNDING).longValue();
    }

    // ── Formatting ─────────────────────────────────────────────────────────────

    /**
     * Locale-aware format using the JVM default locale.
     * USD (en-US): "$19.99"    EUR (de-DE): "19,99 €"
     */
    public String format() {
        return format(Locale.getDefault());
    }

    /**
     * Locale-aware format using the specified locale.
     *
     *   money.format(Locale.US)      →  "$19.99"
     *   money.format(Locale.GERMANY) →  "19,99 €"
     *   money.format(Locale.JAPAN)   →  "¥500"
     */
    public String format(Locale locale) {
        NumberFormat nf = NumberFormat.getCurrencyInstance(locale);
        nf.setCurrency(currency);
        return nf.format(amount);
    }

    /**
     * Stable, locale-independent string suitable for logging and storage.
     * Format: "USD 19.99"
     */
    @Override
    public String toString() {
        return currency.getCurrencyCode() + " " + amount.toPlainString();
    }

    // ── Accessors ──────────────────────────────────────────────────────────────

    /** Raw BigDecimal — for JPA mappings and external API calls. */
    @JsonProperty("amount")
    public BigDecimal getAmount()   { return amount; }


    /** ISO 4217 currency code, e.g. "USD". */
    @JsonProperty("currency")
    public String getCurrencyCode() { return currency.getCurrencyCode(); }

    /** Currency symbol in the default locale, e.g. "$". */
    public String getSymbol()       { return currency.getSymbol(); }

    /** Number of decimal places for this currency (2 for USD, 0 for JPY). */
    public int getScale()           { return currency.getDefaultFractionDigits(); }

    // ── Comparable ─────────────────────────────────────────────────────────────

    @Override
    public int compareTo(Money other) {
        assertSameCurrency(other);
        return amount.compareTo(other.amount);
    }

    // ── Object ─────────────────────────────────────────────────────────────────

    /**
     * Two Money values are equal when their numeric amounts are equal
     * (ignoring trailing zeros) and currencies match.
     *
     *   Money.of("2.0", "USD").equals(Money.of("2.00", "USD"))  →  true
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Money m)) return false;
        return amount.compareTo(m.amount) == 0 && currency.equals(m.currency);
    }

    /** Normalises trailing zeros so equal values hash equally. */
    @Override
    public int hashCode() {
        return Objects.hash(amount.stripTrailingZeros(), currency);
    }

    // ── Internal guard ─────────────────────────────────────────────────────────

    private void assertSameCurrency(Money other) {
        if (!currency.equals(other.currency))
            throw new CurrencyMismatchException(currency, other.currency);
    }

    // ── Nested exception ───────────────────────────────────────────────────────

    /** Thrown when arithmetic is attempted across different currencies. */
    public static final class CurrencyMismatchException extends IllegalArgumentException {
        public CurrencyMismatchException(Currency a, Currency b) {
            super("Cannot mix currencies: " + a.getCurrencyCode()
                    + " and " + b.getCurrencyCode()
                    + ". Convert to a common currency first.");
        }
    }
}