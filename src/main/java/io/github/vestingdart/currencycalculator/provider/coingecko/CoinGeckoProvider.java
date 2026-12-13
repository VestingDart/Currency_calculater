package io.github.vestingdart.currencycalculator.provider.coingecko;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.AbstractHttpProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Cryptocurrency prices from the <a href="https://www.coingecko.com">CoinGecko</a> API.
 *
 * <p>It works without an account, but the keyless public API allows only about 5 calls per minute
 * per IP address - shared with every other program behind the same IP. A free "demo" API key raises
 * that limit; it is sent in the {@code x-cg-demo-api-key} header to the same base URL.
 *
 * <p>All quotes come from ONE batch request,
 * {@code /simple/price?ids=bitcoin,ethereum&vs_currencies=usd&include_24hr_change=true&include_last_updated_at=true}:
 * <pre>{"bitcoin":{"usd":47980.12,"usd_24h_change":-1.234,"last_updated_at":1797076740},"ethereum":{...}}</pre>
 * Every field may be missing. Crypto trades around the clock, so there is no "previous close"; the
 * price of 24 hours ago, derived from the 24h change, takes its place.
 *
 * <p>The history comes from {@code /coins/{id}/market_chart?vs_currency=usd&days=N}:
 * <pre>{"prices":[[1797075300000,48105.33],[1797075600000,48062.71]],"market_caps":[...],"total_volumes":[...]}</pre>
 * The timestamps are epoch milliseconds. CoinGecko chooses the granularity itself (according to its
 * docs: 5-minute points for 1 day, hourly points up to 90 days, daily points beyond).
 */
public final class CoinGeckoProvider extends AbstractHttpProvider {

    public static final String ID = "coingecko";

    private static final String BASE_URL = "https://api.coingecko.com/api/v3";
    private static final String DEMO_KEY_HEADER = "x-cg-demo-api-key";

    /** Extra request headers: the demo API key, or nothing for keyless access. */
    private final Map<String, String> headers;

    /**
     * Creates the provider; it uses the demo API key if one is given, otherwise the keyless public API.
     *
     * @param demoApiKey optional free "demo" API key; {@code null} or blank for keyless access
     */
    public CoinGeckoProvider(HttpFetcher http, Clock clock, String demoApiKey) {
        super(http, rateLimiterFor(demoApiKey), clock);
        this.headers = isBlank(demoApiKey) ? Map.of() : Map.of(DEMO_KEY_HEADER, demoApiKey.trim());
    }

    /**
     * Keyless: about 5 calls per minute, so one call every 12 s (burst 2).
     * Demo key: 30 calls per minute, so one call every 2 s (burst 3).
     */
    private static RateLimiter rateLimiterFor(String demoApiKey) {
        return isBlank(demoApiKey) ? new RateLimiter(5.0 / 60.0, 2) : new RateLimiter(0.5, 3);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "CoinGecko";
    }

    @Override
    public String website() {
        return "https://www.coingecko.com";
    }

    @Override
    public boolean supportsHistory(Asset asset, HistoryRange range) {
        // The free plans only serve the last 365 days; asking for more wastes one of ~5 calls a minute.
        return asset.hasSource(ID) && range != HistoryRange.Y5 && range != HistoryRange.MAX;
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        List<String> ids = assets.stream()
                .map(asset -> asset.sourceSymbol(ID))
                .flatMap(Optional::stream)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of(); // nothing to ask - do not waste one of the few calls per minute
        }
        String url = BASE_URL + "/simple/price?ids=" + joinEncoded(ids)
                + "&vs_currencies=usd&include_24hr_change=true&include_last_updated_at=true";
        JsonNode root = getJson(URI.create(url), headers);
        if (!root.isObject()) {
            throw new ProviderException(ID, "Unexpected /simple/price response: expected a JSON object");
        }

        Map<String, ProviderQuote> quotes = new HashMap<>();
        for (Asset asset : assets) {
            Optional<String> id = asset.sourceSymbol(ID);
            if (id.isEmpty()) {
                continue;
            }
            JsonNode coin = root.path(id.get()); // a "missing node" if CoinGecko does not know the id
            Optional<Double> usd = Json.number(coin, "usd").filter(v -> v > 0);
            if (usd.isEmpty()) {
                continue; // unknown id or no USD price - the next provider may have it
            }
            quotes.put(asset.code(), new ProviderQuote(
                    asset.code(),
                    usd.get(),
                    priceOneDayAgo(usd.get(), coin).orElse(null),
                    Asset.USD,
                    lastUpdated(coin),
                    ID,
                    Freshness.LIVE));
        }
        return quotes;
    }

    @Override
    public PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException {
        String id = asset.sourceSymbol(ID)
                .orElseThrow(() -> ProviderException.noData(ID, "No CoinGecko id for " + asset.code()));
        // Keyless (and demo) access may refuse more than 365 days with HTTP 401 or 400. The base class
        // turns that into a ProviderException, and the service then asks the next provider.
        String url = BASE_URL + "/coins/" + encode(id) + "/market_chart?vs_currency=usd&days=" + days(range);
        JsonNode prices = getJson(URI.create(url), headers).path("prices");
        if (!prices.isArray()) {
            throw new ProviderException(ID, "market_chart response has no 'prices' array");
        }

        List<PricePoint> points = new ArrayList<>();
        for (JsonNode pair : prices) {
            // Every entry is a pair [epoch milliseconds, price in USD].
            Optional<Double> time = Json.number(pair.get(0));
            Optional<Double> price = Json.number(pair.get(1)).filter(v -> v > 0);
            if (time.isPresent() && price.isPresent()) {
                points.add(new PricePoint(time.get().longValue(), price.get()));
            }
        }
        if (points.isEmpty()) {
            throw ProviderException.noData(ID, "Empty price history for " + id);
        }
        return new PriceSeries(asset.code(), Asset.USD, points, ID, range.intraday());
    }

    /** The {@code days} parameter of {@code market_chart} for each chart range. */
    private static String days(HistoryRange range) {
        return switch (range) {
            case D1 -> "1";
            case W1 -> "7";
            case M1 -> "30";
            case M3 -> "90";
            case Y1 -> "365";
            case Y5 -> "1825";
            case MAX -> "max";
        };
    }

    /**
     * CoinGecko reports the change of the last 24 hours in percent: {@code now = before * (1 + change / 100)}.
     * Solved for the price 24 hours ago: {@code before = now / (1 + change / 100)}.
     */
    private static Optional<Double> priceOneDayAgo(double usd, JsonNode coin) {
        return Json.number(coin, "usd_24h_change")
                .map(change -> 1 + change / 100)
                .filter(factor -> factor > 0) // a change of -100 % would mean the coin was free yesterday
                .map(factor -> usd / factor);
    }

    /** {@code last_updated_at} is a UNIX timestamp in seconds; if it is missing we use "now". */
    private Instant lastUpdated(JsonNode coin) {
        return Json.integer(coin, "last_updated_at")
                .filter(seconds -> seconds > 0)
                .map(Instant::ofEpochSecond)
                .orElse(clock.instant());
    }

    /** Joins ids with commas for a query parameter, e.g. {@code bitcoin,ethereum}. */
    private static String joinEncoded(List<String> ids) {
        return ids.stream().map(AbstractHttpProvider::encode).collect(Collectors.joining(","));
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
