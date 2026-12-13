package io.github.vestingdart.currencycalculator.model;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/**
 * The chart ranges offered by the dashboard ("1D", "1W", ...).
 *
 * <p>{@code intraday} tells providers whether the chart should use intraday bars (minutes / hours)
 * or daily-or-longer bars. {@code cacheTtl} is how long a fetched series may be reused.
 */
public enum HistoryRange {
    D1("1D", Duration.ofDays(1), true, Duration.ofMinutes(1)),
    W1("1W", Duration.ofDays(7), true, Duration.ofMinutes(5)),
    M1("1M", Duration.ofDays(31), true, Duration.ofMinutes(15)),
    M3("3M", Duration.ofDays(92), false, Duration.ofMinutes(30)),
    Y1("1Y", Duration.ofDays(366), false, Duration.ofHours(1)),
    Y5("5Y", Duration.ofDays(5 * 366), false, Duration.ofHours(3)),
    MAX("MAX", Duration.ofDays(60 * 366), false, Duration.ofHours(6));

    private final String label;
    private final Duration span;
    private final boolean intraday;
    private final Duration cacheTtl;

    HistoryRange(String label, Duration span, boolean intraday, Duration cacheTtl) {
        this.label = label;
        this.span = span;
        this.intraday = intraday;
        this.cacheTtl = cacheTtl;
    }

    /** Label as used in URLs and in the UI, e.g. {@code "1M"}. */
    public String label() {
        return label;
    }

    /** Approximate time span covered by the range (MAX is capped at 60 years). */
    public Duration span() {
        return span;
    }

    /** {@code true} if the range is drawn from intraday bars (minutes / hours). */
    public boolean intraday() {
        return intraday;
    }

    /** How long a fetched series for this range may be served from the cache. */
    public Duration cacheTtl() {
        return cacheTtl;
    }

    /** Parses labels like {@code "1d"}, {@code "1M"}, {@code "max"} (case-insensitive, also accepts enum names). */
    public static Optional<HistoryRange> parse(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String wanted = text.trim().toUpperCase(Locale.ROOT);
        for (HistoryRange range : values()) {
            if (range.label.equals(wanted) || range.name().equals(wanted)) {
                return Optional.of(range);
            }
        }
        return Optional.empty();
    }
}
