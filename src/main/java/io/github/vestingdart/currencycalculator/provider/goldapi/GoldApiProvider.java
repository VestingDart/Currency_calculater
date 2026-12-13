package io.github.vestingdart.currencycalculator.provider.goldapi;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.AbstractHttpProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.provider.RateLimitedException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Free live spot prices for gold, silver, platinum, palladium and copper by
 * <a href="https://gold-api.com">gold-api.com</a> (no API key, no announced rate limit). Quotes
 * only: the API offers neither a previous close nor a history.
 *
 * <p>One request per metal, e.g. {@code https://api.gold-api.com/price/XAU}:
 * <pre>{"currency":"USD","currencySymbol":"$","exchangeRate":1,"name":"Gold","price":3741.85,
 *  "symbol":"XAU","updatedAt":"2026-12-12T11:59:41Z","updatedAtReadable":"a few seconds ago"}</pre>
 * This format could not be verified against the live API, so the parser is deliberately tolerant:
 * {@code price} may also be a numeric string, a missing {@code currency} means US dollars, and a
 * missing or unreadable {@code updatedAt} is replaced by the current time. An answer about another
 * symbol than the one requested is rejected.
 */
public final class GoldApiProvider extends AbstractHttpProvider {

    public static final String ID = "goldapi";

    private static final String PRICE_URL = "https://api.gold-api.com/price/%s";

    public GoldApiProvider(HttpFetcher http, Clock clock) {
        super(http, new RateLimiter(1, 3), clock);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Gold API";
    }

    @Override
    public String website() {
        return "https://gold-api.com";
    }

    /**
     * Fetches one price per asset. An asset that fails is skipped. After an HTTP 429 no further
     * requests are sent and the quotes fetched so far are returned.
     */
    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        Map<String, ProviderQuote> quotes = new HashMap<>();
        ProviderException firstFailure = null;
        for (Asset asset : assets) {
            Optional<String> symbol = asset.sourceSymbol(ID);
            if (symbol.isEmpty()) {
                continue;
            }
            try {
                quotes.put(asset.code(), fetchQuote(asset, symbol.get()));
            } catch (RateLimitedException e) {
                // The API wants us to slow down: every further request would fail as well. Keep
                // what we have - or report the rate limit if we have nothing.
                if (quotes.isEmpty()) {
                    throw e;
                }
                break;
            } catch (ProviderException e) {
                // Only this asset failed - the next provider in the chain may know it. If nothing
                // works at all, a fault of the API itself is the more important one to report.
                if (firstFailure == null || (e.isProviderFault() && !firstFailure.isProviderFault())) {
                    firstFailure = e;
                }
            }
        }
        if (quotes.isEmpty() && firstFailure != null) {
            throw firstFailure; // nothing worked at all
        }
        return quotes;
    }

    private ProviderQuote fetchQuote(Asset asset, String symbol) throws ProviderException {
        JsonNode json = getJson(PRICE_URL.formatted(encode(symbol)));

        // The format is not verified, so make sure the answer is about the metal we asked for.
        Optional<String> answeredSymbol = Json.text(json, "symbol");
        if (answeredSymbol.isPresent() && !answeredSymbol.get().trim().equalsIgnoreCase(symbol)) {
            throw new ProviderException(ID, "Asked for " + symbol + " but got a price for " + answeredSymbol.get());
        }
        double price = Json.number(json, "price")
                .filter(value -> value > 0)
                .orElseThrow(() -> ProviderException.noData(ID, "No price for " + symbol));
        String currency = Json.text(json, "currency")
                .map(code -> code.trim().toUpperCase(Locale.ROOT))
                .orElse(Asset.USD);
        Instant time = Json.text(json, "updatedAt")
                .flatMap(GoldApiProvider::parseTime)
                .orElseGet(clock::instant);

        return new ProviderQuote(asset.code(), price, null, currency, time, ID, Freshness.LIVE);
    }

    /** Parses an ISO-8601 time such as {@code 2026-12-12T11:59:41Z}; empty if the text has another format. */
    private static Optional<Instant> parseTime(String text) {
        try {
            return Optional.of(Instant.parse(text.trim()));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
