package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.Freshness;

import java.time.Instant;

/**
 * The price of one asset expressed in another one, e.g. "1 XAU = 3451.23 EUR".
 *
 * @param base         the asset that is priced (XAU)
 * @param quote        the asset the price is expressed in (EUR)
 * @param rate         how many {@code quote} you get for one {@code base}
 * @param previous     the same rate at the previous close, {@code null} if unknown
 * @param time         the older of the two underlying price times
 * @param freshness    the worse freshness of both legs
 * @param baseSource   provider of the base price
 * @param quoteSource  provider of the quote price
 */
public record PairQuote(
        String base,
        String quote,
        double rate,
        Double previous,
        Instant time,
        Freshness freshness,
        String baseSource,
        String quoteSource) {

    /** Change against the previous close in percent, or {@code null} if unknown. */
    public Double changePercent() {
        if (previous == null || previous == 0) {
            return null;
        }
        return (rate / previous - 1.0) * 100.0;
    }

    /** The inverse pair (EUR/XAU from XAU/EUR). */
    public PairQuote inverse() {
        return new PairQuote(quote, base, 1.0 / rate, previous == null ? null : 1.0 / previous,
                time, freshness, quoteSource, baseSource);
    }
}
