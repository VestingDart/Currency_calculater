package io.github.vestingdart.currencycalculator.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The current price of one asset, normalised to US dollars.
 *
 * <p>Because every asset has a USD price, any pair can be computed:
 * {@code price of A in B = A.usd() / B.usd()}.
 *
 * @param asset       asset code
 * @param usd         price of one unit of the asset in USD
 * @param previousUsd previous session close in USD, {@code null} if unknown
 * @param time        when the source observed the price
 * @param source      id of the provider that delivered the price
 * @param freshness   live / delayed / daily / simulated
 * @param updatedAt   when this application last fetched it
 * @param intradayUsd today's intraday points in USD for sparklines (may be empty)
 */
public record Quote(
        String asset,
        double usd,
        Double previousUsd,
        Instant time,
        String source,
        Freshness freshness,
        Instant updatedAt,
        List<PricePoint> intradayUsd) {

    public Quote {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(freshness, "freshness");
        Objects.requireNonNull(updatedAt, "updatedAt");
        intradayUsd = intradayUsd == null ? List.of() : List.copyOf(intradayUsd);
    }

    /** The fixed quote of the US dollar itself. */
    public static Quote usd(Instant now) {
        return new Quote(Asset.USD, 1.0, 1.0, now, "fixed", Freshness.LIVE, now, List.of());
    }

    /** Relative change against the previous close in percent, or {@code null} if unknown. */
    public Double changePercent() {
        if (previousUsd == null || previousUsd == 0) {
            return null;
        }
        return (usd / previousUsd - 1.0) * 100.0;
    }
}
