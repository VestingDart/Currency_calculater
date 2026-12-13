package io.github.vestingdart.currencycalculator.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class AmountsTest {

    // ---------------------------------------------------------------- parse

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "100          | 100",
            "0.5          | 0.5",
            ".5           | 0.5",
            "1,5          | 1.5",      // German decimal comma
            "12,34        | 12.34",
            "0,500        | 0.5",      // a leading 0 is never followed by a thousands separator
            "2,500        | 2500",     // a comma before three digits groups thousands
            "1,000,000    | 1000000",
            "1.000.000    | 1000000",  // German thousands dots
            "1.000        | 1",        // a single dot is always a decimal point
            "1,234.56     | 1234.56",
            "1.234,56     | 1234.56",
            "1 234,5      | 1234.5",
            "1'234.5      | 1234.5",   // Swiss
            "1_000        | 1000",
            "'  42  '     | 42",
            "0            | 0",
            "1000000000000000 | 1e15"}) // the largest amount accepted
    void readsEnglishAndGermanNotation(String text, double expected) {
        assertThat(Amounts.parse(text)).hasValue(expected);
    }

    @Test
    void acceptsNonBreakingSpacesAsThousandsSeparators() {
        assertThat(Amounts.parse("1 234,5")).hasValue(1234.5); // as copied from a web page
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "abc", "-5", "+5", "1e5", "1,2,3", "1.2.3", ".", ",", "5 EUR", "1000000000000001",
            "2.000.000.000.000.000"})
    void rejectsWhatIsNoAmount(String text) {
        assertThat(Amounts.parse(text)).isEmpty();
    }

    // ---------------------------------------------------------------- format

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "3456.789     | 3,456.79",
            "40.4         | 40.40",
            "10           | 10.00",
            "9.99996      | 10.00",
            "1.0786       | 1.0786",   // exchange rates need four decimals
            "1.5          | 1.50",
            "2            | 2.00",
            "0.006198     | 0.006198", // four significant digits below 1
            "0.000289236  | 0.0002892",
            "0            | 0",
            "-3456.789    | -3,456.79",
            "-1.5         | -1.50",
            "-0.5         | -0.5"})
    void formatsPricesForPeople(double value, String expected) {
        assertThat(Amounts.format(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "107.534      | 107.53",
            "1            | 1.00",
            "0            | 0.00",
            "1234567.891  | 1,234,567.89",
            "0.930012     | 0.9300",
            "-0.5         | -0.5",
            "-12.5        | -12.50"})
    void formatsMoneyWithTwoDecimals(double value, String expected) {
        assertThat(Amounts.money(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "100          | 100",
            "2.5          | 2.5",
            "1250         | 1,250",
            "1234.5       | 1,234.5",
            "1000000      | 1,000,000",
            "0            | 0",
            "0.123456789  | 0.12345679",
            "-1250.5      | -1,250.5",
            "-0.5         | -0.5"}) // the sign used to get lost: the integer part of -0.5 is 0
    void formatsTypedNumbersWithoutPadding(double value, String expected) {
        assertThat(Amounts.plain(value)).isEqualTo(expected);
    }

    @Test
    void keepsNonFiniteValuesReadable() {
        assertThat(Amounts.format(Double.NaN)).isEqualTo("NaN");
        assertThat(Amounts.money(Double.POSITIVE_INFINITY)).isEqualTo("Infinity");
        assertThat(Amounts.plain(Double.NaN)).isEqualTo("NaN");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "0.45         | +0.45%",
            "-1.2         | -1.20%",
            "0            | +0.00%",
            "12.345       | +12.35%"})
    void formatsPercentagesWithSign(double value, String expected) {
        assertThat(Amounts.percent(value)).isEqualTo(expected);
    }
}
