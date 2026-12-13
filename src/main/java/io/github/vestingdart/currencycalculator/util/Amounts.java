package io.github.vestingdart.currencycalculator.util;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Pattern;

/**
 * Parsing and formatting of amounts the way people type and read them.
 *
 * <p>Parsing accepts English and German notation: {@code 1234.5}, {@code 1,234.5},
 * {@code 1234,5}, {@code 1.234,5}, {@code 1 234,5} and {@code 1'234.5}.
 */
public final class Amounts {

    /** Largest amount we accept; bigger numbers are almost certainly typos. */
    public static final double MAX = 1e15;

    private static final Pattern NUMBER = Pattern.compile("[0-9.,]+");
    /** {@code 1,000,000} or {@code 2,500}: commas that can only be thousands separators. */
    private static final Pattern GROUPED_COMMAS = Pattern.compile("[1-9]\\d{0,2}(,\\d{3})+");
    /** {@code 1.000.000}: repeated dots can only be (German) thousands separators. */
    private static final Pattern GROUPED_DOTS = Pattern.compile("[1-9]\\d{0,2}(\\.\\d{3}){2,}");

    private Amounts() {
    }

    /**
     * Parses an amount. With both separators the last one is the decimal separator
     * ({@code 1.234,5} and {@code 1,234.5}). A comma followed by groups of three digits is a
     * thousands separator ({@code 2,500} = 2500), any other single comma a decimal separator
     * ({@code 2,5} = 2.5). A single dot is always a decimal point.
     *
     * @return the amount, or empty if the text is not a number between 0 and {@link #MAX}
     */
    public static OptionalDouble parse(String text) {
        if (text == null) {
            return OptionalDouble.empty();
        }
        String s = text.trim().replace(" ", "").replace(" ", "").replace("_", "").replace("'", "");
        if (s.isEmpty() || !NUMBER.matcher(s).matches()) {
            return OptionalDouble.empty();
        }
        int lastComma = s.lastIndexOf(',');
        int lastDot = s.lastIndexOf('.');
        String normalized;
        if (lastComma >= 0 && lastDot >= 0) {
            normalized = lastComma > lastDot
                    ? s.replace(".", "").replace(',', '.')   // 1.234,56
                    : s.replace(",", "");                    // 1,234.56
        } else if (GROUPED_COMMAS.matcher(s).matches()) {
            normalized = s.replace(",", "");                 // 1,000,000
        } else if (GROUPED_DOTS.matcher(s).matches()) {
            normalized = s.replace(".", "");                 // 1.000.000
        } else if (lastComma >= 0) {
            normalized = s.replace(',', '.');                // 1,5
        } else {
            normalized = s;
        }
        try {
            double value = Double.parseDouble(normalized);
            return Double.isFinite(value) && value >= 0 && value <= MAX ? OptionalDouble.of(value) : OptionalDouble.empty();
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }

    /**
     * Formats a price for people: two decimals from 10 upwards, up to four between 1 and 10
     * (exchange rates like EUR/USD need them) and four significant digits below 1.
     * Examples: {@code 3,456.78}, {@code 40.40}, {@code 1.0786}, {@code 0.006198}.
     */
    public static String format(double value) {
        if (!Double.isFinite(value)) {
            return String.valueOf(value);
        }
        double abs = Math.abs(value);
        if (abs == 0) {
            return "0";
        }
        if (abs >= 10) {
            return String.format(Locale.US, "%,.2f", value);
        }
        BigDecimal decimal;
        if (abs >= 1) {
            decimal = BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
            if (decimal.scale() < 2) {
                decimal = decimal.setScale(2, RoundingMode.UNNECESSARY);
            }
        } else {
            decimal = BigDecimal.valueOf(value).round(new MathContext(4, RoundingMode.HALF_UP));
        }
        return decimal.toPlainString();
    }

    /**
     * Formats an amount of money: always two decimals from 1 upwards ({@code 107.53}),
     * four significant digits below ({@code 0.9300}).
     */
    public static String money(double value) {
        if (!Double.isFinite(value)) {
            return String.valueOf(value);
        }
        if (Math.abs(value) >= 1 || value == 0) {
            return String.format(Locale.US, "%,.2f", value);
        }
        return format(value);
    }

    /** Formats a number the user typed without padding it: {@code 100}, {@code 2.5}, {@code 1,250}. */
    public static String plain(double value) {
        if (!Double.isFinite(value)) {
            return String.valueOf(value);
        }
        BigDecimal decimal = BigDecimal.valueOf(value).setScale(8, RoundingMode.HALF_UP).stripTrailingZeros();
        if (decimal.scale() < 0) {
            decimal = decimal.setScale(0, RoundingMode.UNNECESSARY);
        }
        // The sign is added separately: the integer part of -0.5 is 0, and "0" has no sign.
        String sign = decimal.signum() < 0 ? "-" : "";
        decimal = decimal.abs();
        String integerPart = String.format(Locale.US, "%,d", decimal.toBigInteger());
        String text = decimal.toPlainString();
        int dot = text.indexOf('.');
        return sign + (dot < 0 ? integerPart : integerPart + text.substring(dot));
    }

    /** Formats a percentage with sign, e.g. {@code +0.45%} or {@code -1.20%}. */
    public static String percent(double value) {
        return String.format(Locale.US, "%+.2f%%", value);
    }
}
