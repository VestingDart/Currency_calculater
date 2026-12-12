package io.github.vestingdart.currencycalculator.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A price exactly as a data provider reported it - in the provider's own currency.
 *
 * <p>Example: Yahoo Finance reports the DAX as {@code price=19500, currency="EUR"}. The
 * {@code MarketDataService} later turns this into a US-dollar based {@link Quote}.
 *
 * @param asset         asset code, e.g. {@code "XAU"}
 * @param price         price of ONE unit of the asset, expressed in {@code currency}
 * @param previousClose previous session's closing price in {@code currency}; {@code null} if unknown
 * @param currency      ISO 4217 code of the price currency. Sub-units must already be resolved by
 *                      the provider (e.g. US cents "USX" → divide by 100 and report "USD").
 * @param time          when the source observed this price
 * @param source        id of the provider that delivered the quote
 * @param freshness     whether this is a live, delayed or daily price
 * @param intraday      optional intraday price points of the current session (same currency), oldest
 *                      first; used for the small sparkline charts. Never {@code null}, may be empty.
 */
public record ProviderQuote(
        String asset,
        double price,
        Double previousClose,
        String currency,
        Instant time,
        String source,
        Freshness freshness,
        List<PricePoint> intraday) {

    public ProviderQuote {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(freshness, "freshness");
        if (!(price > 0) || !Double.isFinite(price)) {
            throw new IllegalArgumentException("Price of " + asset + " must be positive but was " + price);
        }
        if (previousClose != null && (!(previousClose > 0) || !Double.isFinite(previousClose))) {
            previousClose = null; // a broken previous close is not worth failing the whole quote
        }
        intraday = intraday == null ? List.of() : List.copyOf(intraday);
    }

    /** Convenience constructor without intraday points. */
    public ProviderQuote(String asset, double price, Double previousClose, String currency,
                         Instant time, String source, Freshness freshness) {
        this(asset, price, previousClose, currency, time, source, freshness, List.of());
    }
}
