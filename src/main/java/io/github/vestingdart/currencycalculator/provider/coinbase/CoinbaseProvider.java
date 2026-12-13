package io.github.vestingdart.currencycalculator.provider.coinbase;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.AbstractHttpProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Live exchange rates of <a href="https://www.coinbase.com">Coinbase</a> for fiat currencies and
 * cryptocurrencies (public endpoint, no key needed). Quotes only - there is no history.
 *
 * <p>ONE request returns all rates, {@code https://api.coinbase.com/v2/exchange-rates?currency=USD}:
 * <pre>{"data":{"currency":"USD","rates":{"AED":"3.6725","EUR":"0.9271","BTC":"0.0000208421", ...}}}</pre>
 * The values are strings that mean "units of X per 1 USD", so the USD price of X is {@code 1 / value}.
 *
 * <p>Whether the precious metals (XAU, XAG, XPT, XPD) are part of the answer is not verified; if a
 * metal is missing it is simply skipped, and the next provider prices it.
 */
public final class CoinbaseProvider extends AbstractHttpProvider {

    public static final String ID = "coinbase";

    private static final String RATES_URL = "https://api.coinbase.com/v2/exchange-rates?currency=USD";

    public CoinbaseProvider(HttpFetcher http, Clock clock) {
        super(http, new RateLimiter(1, 2), clock);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Coinbase";
    }

    @Override
    public String website() {
        return "https://www.coinbase.com";
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        if (assets.stream().noneMatch(asset -> asset.hasSource(ID))) {
            return Map.of(); // nothing to ask for
        }
        JsonNode data = getJson(RATES_URL).path("data");
        Optional<String> base = Json.text(data, "currency");
        if (base.isPresent() && !base.get().equalsIgnoreCase(Asset.USD)) {
            throw new ProviderException(ID, "Expected rates for 1 USD but got rates for " + base.get());
        }
        JsonNode rates = data.path("rates");
        if (!rates.isObject()) {
            throw new ProviderException(ID, "Response has no 'data.rates' object");
        }

        // The answer has no timestamp: the rates are live, so "now" is the best we know.
        Instant now = clock.instant();
        Map<String, ProviderQuote> quotes = new HashMap<>();
        for (Asset asset : assets) {
            Optional<String> symbol = asset.sourceSymbol(ID);
            if (symbol.isEmpty()) {
                continue;
            }
            // Json.number() also reads numeric strings such as "0.9271".
            Optional<Double> perUsd = Json.number(rates, symbol.get()).filter(v -> v > 0);
            if (perUsd.isEmpty()) {
                continue; // not listed (e.g. a metal) - the next provider may know it
            }
            quotes.put(asset.code(), new ProviderQuote(
                    asset.code(),
                    1.0 / perUsd.get(),
                    null, // Coinbase reports no previous close
                    Asset.USD,
                    now,
                    ID,
                    Freshness.LIVE));
        }
        return quotes;
    }
}
