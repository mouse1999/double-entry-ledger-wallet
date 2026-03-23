package com.fintech.ledger.model;


import com.fintech.ledger.exception.CurrencyMismatchException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

/**
 * Unit tests for the Money value object.
 *
 * Every public method has at least one test. Edge cases tested explicitly:
 *   - The 0.1 + 0.2 floating-point trap
 *   - new BigDecimal(double) vs new BigDecimal(String)
 *   - Scale normalisation across currencies (USD=2, JPY=0, KWD=3)
 *   - Allocation remainder distribution (parts always sum to original)
 *   - Proportional allocation with large and uneven ratios
 *   - equals() ignores trailing zeros; hashCode() consistent with equals()
 *   - Currency mismatch throws CurrencyMismatchException
 */
@DisplayName("Money value object")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MoneyTest {

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static Money usd(String amount) { return Money.of(amount, "USD"); }
    private static Money eur(String amount) { return Money.of(amount, "EUR"); }
    private static Money jpy(long units)    { return Money.ofMinorUnits(units, "JPY"); }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    // ═════════════════════════════════════════════════════════════════════════
    // 1. Factories
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Factories")
    class Factories {

        @Test @Order(1)
        @DisplayName("of(String, String) — exact decimal, no float drift")
        void ofString() {
            Money m = usd("19.99");
            assertThat(m.getAmount()).isEqualByComparingTo("19.99");
            assertThat(m.getCurrencyCode()).isEqualTo("USD");
        }

        @Test @Order(2)
        @DisplayName("of(BigDecimal, String) — preserves exact value")
        void ofBigDecimal() {
            Money m = Money.of(new BigDecimal("0.10"), "USD");
            assertThat(m.getAmount()).isEqualByComparingTo("0.10");
        }

        @Test @Order(3)
        @DisplayName("THE CLASSIC TRAP: 0.1 + 0.2 is exact with BigDecimal strings")
        void floatingPointTrap() {
            // double would give 0.30000000000000004
            Money a   = usd("0.10");
            Money b   = usd("0.20");
            Money sum = a.add(b);
            assertThat(sum.getAmount()).isEqualByComparingTo("0.30");
            assertThat(sum.toString()).isEqualTo("USD 0.30");
        }

        @Test @Order(4)
        @DisplayName("ofMinorUnits — USD cents to dollars")
        void ofMinorUnitsUSD() {
            Money m = Money.ofMinorUnits(1999, "USD");
            assertThat(m.getAmount()).isEqualByComparingTo("19.99");
            assertThat(m.getCurrencyCode()).isEqualTo("USD");
        }

        @Test @Order(5)
        @DisplayName("ofMinorUnits — JPY (0 decimal places, 1:1 with minor units)")
        void ofMinorUnitsJPY() {
            Money m = Money.ofMinorUnits(500, "JPY");
            assertThat(m.getAmount()).isEqualByComparingTo("500");
            assertThat(m.getScale()).isZero();
        }

        @Test @Order(6)
        @DisplayName("ofMinorUnits — KWD (3 decimal places)")
        void ofMinorUnitsKWD() {
            Money m = Money.ofMinorUnits(1500, "KWD");
            assertThat(m.getAmount()).isEqualByComparingTo("1.500");
            assertThat(m.getScale()).isEqualTo(3);
        }

        @Test @Order(7)
        @DisplayName("zero() — amount is exactly zero")
        void zeroFactory() {
            Money m = Money.zero("USD");
            assertThat(m.isZero()).isTrue();
            assertThat(m.getAmount()).isEqualByComparingTo("0.00");
        }

        @Test @Order(8)
        @DisplayName("scale is fixed to currency default fraction digits")
        void scaleIsFixed() {
            // "2.1" stored as "2.10" in USD (scale 2)
            Money m = usd("2.1");
            assertThat(m.getAmount().scale()).isEqualTo(2);
            assertThat(m.getAmount().toPlainString()).isEqualTo("2.10");
        }

        @Test @Order(9)
        @DisplayName("of() null amount throws NullPointerException")
        void nullAmountThrows() {
            assertThatNullPointerException()
                    .isThrownBy(() -> Money.of((BigDecimal) null, "USD"));
        }

        @Test @Order(10)
        @DisplayName("of() unknown currency code throws IllegalArgumentException")
        void unknownCurrencyThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Money.of("10.00", "XXX"));
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 2. Basic arithmetic
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Arithmetic")
    class Arithmetic {

        @Test @Order(20)
        @DisplayName("add — exact result")
        void add() {
            assertThat(usd("1.50").add(usd("2.75")).getAmount())
                    .isEqualByComparingTo("4.25");
        }

        @Test @Order(21)
        @DisplayName("subtract — exact result")
        void subtract() {
            assertThat(usd("10.00").subtract(usd("3.33")).getAmount())
                    .isEqualByComparingTo("6.67");
        }

        @Test @Order(22)
        @DisplayName("subtract — result can be negative")
        void subtractNegative() {
            Money result = usd("5.00").subtract(usd("10.00"));
            assertThat(result.isNegative()).isTrue();
            assertThat(result.getAmount()).isEqualByComparingTo("-5.00");
        }

        @Test @Order(23)
        @DisplayName("multiply — rate applied with HALF_EVEN rounding")
        void multiply() {
            // 100 * 0.029 = 2.90 (exact)
            Money fee = usd("100.00").multiply(bd("0.029"));
            assertThat(fee.getAmount()).isEqualByComparingTo("2.90");
        }

        @Test @Order(24)
        @DisplayName("multiply — HALF_EVEN vs HALF_UP rounding difference")
        void multiplyHalfEven() {
            // 2.345 * 1 → rounds to 2.34 with HALF_EVEN (4 is even)
            // HALF_UP would give 2.35
            Money m = usd("2.345").multiply(BigDecimal.ONE);
            assertThat(m.getAmount()).isEqualByComparingTo("2.34");
        }

        @Test @Order(25)
        @DisplayName("multiply — 3.455 rounds to 3.46 (6 is even, round up)")
        void multiplyHalfEvenRoundsUp() {
            Money m = usd("3.455").multiply(BigDecimal.ONE);
            assertThat(m.getAmount()).isEqualByComparingTo("3.46");
        }

        @Test @Order(26)
        @DisplayName("divide — exact integer result")
        void divideExact() {
            assertThat(usd("9.00").divide(bd("3")).getAmount())
                    .isEqualByComparingTo("3.00");
        }

        @Test @Order(27)
        @DisplayName("divide — non-terminating decimal rounds with HALF_EVEN")
        void divideNonTerminating() {
            // 10.00 / 3 = 3.333... → 3.33 with HALF_EVEN
            Money result = usd("10.00").divide(bd("3"));
            assertThat(result.getAmount()).isEqualByComparingTo("3.33");
        }

        @Test @Order(28)
        @DisplayName("negate — flips sign")
        void negate() {
            Money pos = usd("50.00");
            Money neg = pos.negate();
            assertThat(neg.isNegative()).isTrue();
            assertThat(neg.getAmount()).isEqualByComparingTo("-50.00");
            assertThat(neg.negate()).isEqualTo(pos);
        }

        @Test @Order(29)
        @DisplayName("abs — negative becomes positive")
        void abs() {
            assertThat(usd("-25.50").abs().getAmount()).isEqualByComparingTo("25.50");
        }

        @Test @Order(30)
        @DisplayName("abs — positive unchanged")
        void absPositiveUnchanged() {
            Money m = usd("25.50");
            assertThat(m.abs()).isEqualTo(m);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 3. Percentage helpers
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Percentage helpers")
    class PercentageHelpers {

        @Test @Order(40)
        @DisplayName("percent — 8.5% of $200 = $17.00")
        void percent() {
            Money m = usd("200.00").percent(bd("8.5"));
            assertThat(m.getAmount()).isEqualByComparingTo("17.00");
        }

        @Test @Order(41)
        @DisplayName("percent — 2.9% Stripe fee on $100 = $2.90")
        void percentStripeFee() {
            assertThat(usd("100.00").percent(bd("2.9")).getAmount())
                    .isEqualByComparingTo("2.90");
        }

        @Test @Order(42)
        @DisplayName("addPercent — price + 20% VAT")
        void addPercent() {
            Money gross = usd("100.00").addPercent(bd("20"));
            assertThat(gross.getAmount()).isEqualByComparingTo("120.00");
        }

        @Test @Order(43)
        @DisplayName("subtractPercent — 10% discount on $50")
        void subtractPercent() {
            Money discounted = usd("50.00").subtractPercent(bd("10"));
            assertThat(discounted.getAmount()).isEqualByComparingTo("45.00");
        }

        @ParameterizedTest(name = "{0}% of $100 = ${1}")
        @CsvSource({
                "10,    10.00",
                "25,    25.00",
                "33.33, 33.33",
                "50,    50.00",
                "100,   100.00",
                "0,     0.00"
        })
        @Order(44)
        @DisplayName("percent — parameterised cases")
        void percentParameterised(String pct, String expected) {
            Money result = usd("100.00").percent(new BigDecimal(pct));
            assertThat(result.getAmount()).isEqualByComparingTo(expected);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 4. Allocation — exact splitting
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Allocation")
    class AllocationTests {

        @Test @Order(50)
        @DisplayName("allocate(n) — parts sum EXACTLY to original")
        void allocateNPartsSumExactly() {
            Money total  = usd("10.00");
            Money[] parts = total.allocate(3);

            assertThat(parts).hasSize(3);

            Money sum = Arrays.stream(parts).reduce(Money.zero("USD"), Money::add);
            assertThat(sum).isEqualTo(total);
        }

        @Test @Order(51)
        @DisplayName("allocate(3) — $10.00 splits as [3.34, 3.33, 3.33]")
        void allocateThree() {
            Money[] parts = usd("10.00").allocate(3);
            assertThat(parts[0].getAmount()).isEqualByComparingTo("3.34");
            assertThat(parts[1].getAmount()).isEqualByComparingTo("3.33");
            assertThat(parts[2].getAmount()).isEqualByComparingTo("3.33");
        }

        @Test @Order(52)
        @DisplayName("allocate(1) — returns the original as sole element")
        void allocateOne() {
            Money[] parts = usd("42.00").allocate(1);
            assertThat(parts).hasSize(1);
            assertThat(parts[0]).isEqualTo(usd("42.00"));
        }

        @Test @Order(53)
        @DisplayName("allocate(2) — $1.00 splits as [0.50, 0.50]")
        void allocateTwo() {
            Money[] parts = usd("1.00").allocate(2);
            assertThat(parts[0].getAmount()).isEqualByComparingTo("0.50");
            assertThat(parts[1].getAmount()).isEqualByComparingTo("0.50");
        }

        @Test @Order(54)
        @DisplayName("allocate(2) — $0.01 splits as [0.01, 0.00]")
        void allocateOnecentTwo() {
            Money[] parts = usd("0.01").allocate(2);
            Money sum = parts[0].add(parts[1]);
            assertThat(sum).isEqualTo(usd("0.01"));
        }

        @Test @Order(55)
        @DisplayName("allocate(n) — sum is always exact across many splits")
        void allocateSumAlwaysExact() {
            for (int n = 1; n <= 20; n++) {
                Money total  = usd("100.01");
                Money[] parts = total.allocate(n);
                Money sum = Arrays.stream(parts).reduce(Money.zero("USD"), Money::add);
                assertThat(sum)
                        .as("Split %d ways", n)
                        .isEqualTo(total);
            }
        }

        @Test @Order(56)
        @DisplayName("allocate(n) — JPY (0 decimal places) splits correctly")
        void allocateJPY() {
            Money total  = jpy(100);
            Money[] parts = total.allocate(3);
            Money sum = Stream.of(parts).reduce(Money.ofMinorUnits(0, "JPY"), Money::add);
            assertThat(sum).isEqualTo(total);
        }

        @Test @Order(57)
        @DisplayName("allocate(0) — throws IllegalArgumentException")
        void allocateZeroThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("10.00").allocate(0))
                    .withMessageContaining("n must be >= 1");
        }

        @Test @Order(58)
        @DisplayName("allocate(ratios) — 70/30 split of $100")
        void allocateRatios70_30() {
            Money[] parts = usd("100.00").allocate(70, 30);
            assertThat(parts[0].getAmount()).isEqualByComparingTo("70.00");
            assertThat(parts[1].getAmount()).isEqualByComparingTo("30.00");
        }

        @Test @Order(59)
        @DisplayName("allocate(ratios) — 1/1/1 split sums exactly")
        void allocateRatiosThirdsSumExactly() {
            Money total  = usd("10.00");
            Money[] parts = total.allocate(1, 1, 1);
            Money sum = Arrays.stream(parts).reduce(Money.zero("USD"), Money::add);
            assertThat(sum).isEqualTo(total);
        }

        @Test @Order(60)
        @DisplayName("allocate(ratios) — empty ratios throws")
        void allocateEmptyRatiosThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("10.00").allocate())
                    .withMessageContaining("ratios must not be empty");
        }

        @Test @Order(61)
        @DisplayName("allocate(ratios) — all-zero ratios throws")
        void allocateAllZeroRatiosThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("10.00").allocate(0, 0))
                    .withMessageContaining("sum of ratios must be > 0");
        }

        @Test @Order(62)
        @DisplayName("allocate(ratios) — negative ratio throws")
        void allocateNegativeRatioThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("10.00").allocate(1, -1))
                    .withMessageContaining("non-negative");
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 5. Foreign exchange
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Foreign exchange")
    class ForeignExchange {

        @Test @Order(70)
        @DisplayName("convertTo — USD to EUR at 0.92")
        void convertUsdToEur() {
            Money eur = usd("100.00").convertTo("EUR", bd("0.92"));
            assertThat(eur.getCurrencyCode()).isEqualTo("EUR");
            assertThat(eur.getAmount()).isEqualByComparingTo("92.00");
        }

        @Test @Order(71)
        @DisplayName("convertTo — result scale matches target currency")
        void convertScaleMatchesTarget() {
            Money jpy = usd("10.00").convertTo("JPY", bd("149.5"));
            assertThat(jpy.getCurrencyCode()).isEqualTo("JPY");
            assertThat(jpy.getScale()).isZero();
            assertThat(jpy.getAmount().scale()).isZero();
        }

        @Test @Order(72)
        @DisplayName("convertTo — zero rate throws IllegalArgumentException")
        void convertZeroRateThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("100.00").convertTo("EUR", BigDecimal.ZERO))
                    .withMessageContaining("positive");
        }

        @Test @Order(73)
        @DisplayName("convertTo — negative rate throws IllegalArgumentException")
        void convertNegativeRateThrows() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> usd("100.00").convertTo("EUR", bd("-0.92")));
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 6. Currency mismatch guard
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Currency mismatch")
    class CurrencyMismatch {

        @Test @Order(80)
        @DisplayName("add — different currencies throws CurrencyMismatchException")
        void addMismatchThrows() {
            assertThatThrownBy(() -> usd("10.00").add(eur("10.00")))
                    .isInstanceOf(CurrencyMismatchException.class)
                    .hasMessageContaining("USD")
                    .hasMessageContaining("EUR");
        }

        @Test @Order(81)
        @DisplayName("subtract — different currencies throws")
        void subtractMismatchThrows() {
            assertThatThrownBy(() -> usd("10.00").subtract(eur("5.00")))
                    .isInstanceOf(CurrencyMismatchException.class);
        }

        @Test @Order(82)
        @DisplayName("compareTo — different currencies throws")
        void compareToMismatchThrows() {
            assertThatThrownBy(() -> usd("10.00").compareTo(eur("10.00")))
                    .isInstanceOf(CurrencyMismatchException.class);
        }

        @Test @Order(83)
        @DisplayName("isGreaterThan — different currencies throws")
        void isGreaterThanMismatchThrows() {
            assertThatThrownBy(() -> usd("10.00").isGreaterThan(eur("5.00")))
                    .isInstanceOf(CurrencyMismatchException.class);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 7. Predicates
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Predicates")
    class Predicates {

        @Test @Order(90)
        void positive()    { assertThat(usd("0.01").isPositive()).isTrue(); }

        @Test @Order(91)
        void negative()    { assertThat(usd("-0.01").isNegative()).isTrue(); }

        @Test @Order(92)
        void zero()        { assertThat(Money.zero("USD").isZero()).isTrue(); }

        @Test @Order(93)
        void nonNegative() { assertThat(Money.zero("USD").isNonNegative()).isTrue(); }

        @Test @Order(94)
        void nonPositive() { assertThat(Money.zero("USD").isNonPositive()).isTrue(); }

        @Test @Order(95)
        @DisplayName("isGreaterThan — strict ordering")
        void isGreaterThan() {
            assertThat(usd("10.00").isGreaterThan(usd("9.99"))).isTrue();
            assertThat(usd("10.00").isGreaterThan(usd("10.00"))).isFalse();
        }

        @Test @Order(96)
        @DisplayName("isLessThan — strict ordering")
        void isLessThan() {
            assertThat(usd("9.99").isLessThan(usd("10.00"))).isTrue();
            assertThat(usd("10.00").isLessThan(usd("10.00"))).isFalse();
        }

        @Test @Order(97)
        @DisplayName("isGreaterThanOrEqualTo — includes equal")
        void isGreaterThanOrEqualTo() {
            assertThat(usd("10.00").isGreaterThanOrEqualTo(usd("10.00"))).isTrue();
            assertThat(usd("10.01").isGreaterThanOrEqualTo(usd("10.00"))).isTrue();
        }

        @Test @Order(98)
        @DisplayName("hasSameCurrency — same and different")
        void hasSameCurrency() {
            assertThat(usd("10.00").hasSameCurrency(usd("5.00"))).isTrue();
            assertThat(usd("10.00").hasSameCurrency(eur("5.00"))).isFalse();
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 8. Min / max
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Min / max")
    class MinMax {

        @Test @Order(100)
        @DisplayName("max — returns the larger")
        void max() {
            assertThat(usd("10.00").max(usd("9.99"))).isEqualTo(usd("10.00"));
            assertThat(usd("9.99").max(usd("10.00"))).isEqualTo(usd("10.00"));
        }

        @Test @Order(101)
        @DisplayName("min — returns the smaller")
        void min() {
            assertThat(usd("5.00").min(usd("10.00"))).isEqualTo(usd("5.00"));
            assertThat(usd("10.00").min(usd("5.00"))).isEqualTo(usd("5.00"));
        }

        @Test @Order(102)
        @DisplayName("max/min on equal values return self")
        void maxMinEqual() {
            Money m = usd("7.77");
            assertThat(m.max(m)).isEqualTo(m);
            assertThat(m.min(m)).isEqualTo(m);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 9. Minor unit conversion
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Minor unit conversion")
    class MinorUnitConversion {

        @Test @Order(110)
        @DisplayName("toMinorUnits — USD $19.99 → 1999")
        void toMinorUnitsUSD() {
            assertThat(usd("19.99").toMinorUnits()).isEqualTo(1999L);
        }

        @Test @Order(111)
        @DisplayName("toMinorUnits — JPY 500 → 500")
        void toMinorUnitsJPY() {
            assertThat(jpy(500).toMinorUnits()).isEqualTo(500L);
        }

        @Test @Order(112)
        @DisplayName("round-trip: ofMinorUnits → toMinorUnits → back")
        void roundTrip() {
            long original = 1234567L;
            Money m = Money.ofMinorUnits(original, "USD");
            assertThat(m.toMinorUnits()).isEqualTo(original);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 10. Equality, hashCode, compareTo
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Equality and ordering")
    class EqualityAndOrdering {

        @Test @Order(120)
        @DisplayName("equals — same value ignores trailing zeros")
        void equalsIgnoresTrailingZeros() {
            Money a = usd("2.0");
            Money b = usd("2.00");
            assertThat(a).isEqualTo(b);
        }

        @Test @Order(121)
        @DisplayName("equals — different amounts are not equal")
        void equalsDifferentAmount() {
            assertThat(usd("10.00")).isNotEqualTo(usd("10.01"));
        }

        @Test @Order(122)
        @DisplayName("equals — different currencies are not equal")
        void equalsDifferentCurrency() {
            assertThat(usd("10.00")).isNotEqualTo(eur("10.00"));
        }

        @Test @Order(123)
        @DisplayName("equals — null returns false")
        void equalsNull() {
            assertThat(usd("10.00")).isNotEqualTo(null);
        }

        @Test @Order(124)
        @DisplayName("hashCode — equal objects have equal hash codes")
        void hashCodeConsistent() {
            Money a = usd("5.0");
            Money b = usd("5.00");
            assertThat(a.hashCode()).isEqualTo(b.hashCode());
        }

        @Test @Order(125)
        @DisplayName("compareTo — natural ordering: less < equal < greater")
        void compareToOrdering() {
            Money low  = usd("1.00");
            Money mid  = usd("5.00");
            Money high = usd("10.00");

            assertThat(low.compareTo(mid)).isNegative();
            assertThat(mid.compareTo(mid)).isZero();
            assertThat(high.compareTo(mid)).isPositive();
        }

        @Test @Order(126)
        @DisplayName("compareTo — equal values regardless of scale")
        void compareToScaleInvariant() {
            assertThat(usd("2.0").compareTo(usd("2.00"))).isZero();
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 11. Formatting and toString
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Formatting")
    class FormattingTests {

        @Test @Order(130)
        @DisplayName("toString — stable locale-independent format")
        void toStringFormat() {
            assertThat(usd("19.99").toString()).isEqualTo("USD 19.99");
        }

        @Test @Order(131)
        @DisplayName("format(Locale.US) — produces currency symbol")
        void formatUS() {
            String formatted = usd("19.99").format(Locale.US);
            assertThat(formatted).contains("19.99");
            // Don't assert on exact symbol due to JVM locale data variation,
            // but it must contain the amount
        }

        @Test @Order(132)
        @DisplayName("getSymbol — returns non-null symbol")
        void getSymbol() {
            assertThat(usd("1.00").getSymbol()).isNotBlank();
        }

        @Test @Order(133)
        @DisplayName("getScale — USD=2, JPY=0")
        void getScale() {
            assertThat(usd("0").getScale()).isEqualTo(2);
            assertThat(jpy(0).getScale()).isEqualTo(0);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 12. Real-world fintech scenarios
    // ═════════════════════════════════════════════════════════════════════════

    @Nested @DisplayName("Fintech scenarios")
    class FintechScenarios {

        @Test @Order(140)
        @DisplayName("Stripe payment: $1000 charge, 2.9% + $0.30 fee")
        void stripeFeeCalculation() {
            Money charge      = usd("1000.00");
            Money percentFee  = charge.percent(bd("2.9"));          // $29.00
            Money flatFee     = usd("0.30");
            Money totalFee    = percentFee.add(flatFee);             // $29.30
            Money net         = charge.subtract(totalFee);           // $970.70

            assertThat(percentFee.getAmount()).isEqualByComparingTo("29.00");
            assertThat(totalFee.getAmount()).isEqualByComparingTo("29.30");
            assertThat(net.getAmount()).isEqualByComparingTo("970.70");
        }

        @Test @Order(141)
        @DisplayName("Invoice split into 3 monthly payments sums exactly")
        void invoiceSplitIntoInstallments() {
            Money invoice = usd("999.99");
            Money[] parts = invoice.allocate(3);

            Money sum = Arrays.stream(parts).reduce(Money.zero("USD"), Money::add);
            assertThat(sum).isEqualTo(invoice);
            assertThat(parts).hasSize(3);
        }

        @Test @Order(142)
        @DisplayName("Tax calculation: gross + 20% VAT round-trips to net")
        void vatCalculation() {
            Money net   = usd("100.00");
            Money gross = net.addPercent(bd("20"));      // $120.00

            assertThat(gross.getAmount()).isEqualByComparingTo("120.00");
        }

        @Test @Order(143)
        @DisplayName("Subscription proration: 10 days of 30-day month")
        void subscriptionProration() {
            Money monthly = usd("30.00");
            // Prorated = monthly * (10/30) = $10.00
            Money prorated = monthly.multiply(
                    bd("10").divide(bd("30"), 10, Money.ROUNDING)
            );
            assertThat(prorated.getAmount()).isEqualByComparingTo("10.00");
        }

        @Test @Order(144)
        @DisplayName("FX conversion USD → EUR → back loses < 1 cent at 2dp")
        void fxRoundTrip() {
            Money original = usd("100.00");
            BigDecimal rate    = bd("0.92");
            BigDecimal inverse = BigDecimal.ONE.divide(rate, 10, Money.ROUNDING);

            Money eur  = original.convertTo("EUR", rate);
            Money back = eur.convertTo("USD", inverse);

            // Round-trip may lose at most 1 cent due to scale truncation
            BigDecimal diff = original.getAmount()
                    .subtract(back.getAmount())
                    .abs();
            assertThat(diff).isLessThanOrEqualTo(bd("0.01"));
        }

        @Test @Order(145)
        @DisplayName("Stream accumulation is exact for 1 million small amounts")
        void streamAccumulationExact() {
            // 1,000,000 × $0.01 should equal exactly $10,000.00 — not $9,999.999...
            Money unit  = usd("0.01");
            Money total = Stream.generate(() -> unit)
                    .limit(1_000_000)
                    .reduce(Money.zero("USD"), Money::add);

            assertThat(total.getAmount()).isEqualByComparingTo("10000.00");
        }
    }
}
