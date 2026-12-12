package io.github.vestingdart.currencycalculator.provider.currencyapi;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.AbstractHttpProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Free daily exchange rates for 200+ currencies, metals and cryptocurrencies by
 * <a href="https://github.com/fawazahmed0/exchange-api">fawazahmed0/exchange-api</a> (CC0, no key,
 * no rate limit). Used as the last fallback because it covers nearly everything, but only daily.
 *
 * <p>Response format of {@code /v1/currencies/usd.min.json}:
 * <pre>{"date":"2026-12-12","usd":{"eur":0.92709095,"xau":0.0002681383,"btc":2.0842174e-05, ...}}</pre>
 * Every value is "units of X per 1 USD", so the USD price of X is {@code 1 / value}.
 *
 * <p>The README asks clients to fall back from jsDelivr to Cloudflare Pages, which we do.
 * The previous day's file is used as "previous close"; it never changes, so it is kept in memory.
 */
public final class CurrencyApiProvider extends AbstractHttpProvider {

    public static final String ID = "currencyapi";

    private static final String JSDELIVR = "https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@%s/v1/currencies/usd.min.json";
    private static final String CLOUDFLARE = "https://%s.currency-api.pages.dev/v1/currencies/usd.min.json";

    /** Immutable past snapshots, keyed by date. Only a few days are ever kept. */
    private final Map<LocalDate, JsonNode> pastSnapshots = new ConcurrentHashMap<>();

    public CurrencyApiProvider(HttpFetcher http, Clock clock) {
        super(http, new RateLimiter(2, 4), clock);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Currency API (fawazahmed0)";
    }

    @Override
    public String website() {
        return "https://github.com/fawazahmed0/exchange-api";
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        JsonNode latest = fetchSnapshot("latest");
        LocalDate date = parseDate(latest);
        JsonNode latestRates = latest.path("usd");
        if (!latestRates.isObject()) {
            throw new ProviderException(ID, "Response has no 'usd' object");
        }

        // The previous day's snapshot gives us a "previous close" - optional, quotes work without it.
        JsonNode previousRates = previousSnapshot(date).map(node -> node.path("usd")).orElse(null);

        Map<String, ProviderQuote> quotes = new HashMap<>();
        for (Asset asset : assets) {
            Optional<String> symbol = asset.sourceSymbol(ID);
            if (symbol.isEmpty()) {
                continue;
            }
            Optional<Double> perUsd = Json.number(latestRates, symbol.get()).filter(v -> v > 0);
            if (perUsd.isEmpty()) {
                continue; // not in today's file - the next provider may know it
            }
            Double previous = previousRates == null ? null
                    : Json.number(previousRates, symbol.get()).filter(v -> v > 0).map(v -> 1.0 / v).orElse(null);
            quotes.put(asset.code(), new ProviderQuote(
                    asset.code(),
                    1.0 / perUsd.get(),
                    previous,
                    Asset.USD,
                    date.atStartOfDay(ZoneOffset.UTC).toInstant(),
                    ID,
                    Freshness.DAILY));
        }
        return quotes;
    }

    private Optional<JsonNode> previousSnapshot(LocalDate date) {
        LocalDate previousDay = date.minusDays(1);
        JsonNode cached = pastSnapshots.get(previousDay);
        if (cached != null) {
            return Optional.of(cached);
        }
        try {
            JsonNode snapshot = fetchSnapshot(previousDay.toString());
            pastSnapshots.keySet().removeIf(day -> day.isBefore(previousDay.minusDays(7)));
            pastSnapshots.put(previousDay, snapshot);
            return Optional.of(snapshot);
        } catch (ProviderException e) {
            return Optional.empty();
        }
    }

    /** Fetches a snapshot from jsDelivr and falls back to Cloudflare Pages, as the API's README asks. */
    private JsonNode fetchSnapshot(String version) throws ProviderException {
        try {
            return getJson(URI.create(JSDELIVR.formatted(version)), Map.of());
        } catch (ProviderException primaryFailure) {
            try {
                return getJson(URI.create(CLOUDFLARE.formatted(version)), Map.of());
            } catch (ProviderException fallbackFailure) {
                fallbackFailure.addSuppressed(primaryFailure);
                throw fallbackFailure;
            }
        }
    }

    private static LocalDate parseDate(JsonNode snapshot) throws ProviderException {
        String date = Json.text(snapshot, "date")
                .orElseThrow(() -> new ProviderException(ID, "Response has no 'date'"));
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new ProviderException(ID, "Unexpected date format '" + date + "'", e);
        }
    }
}
