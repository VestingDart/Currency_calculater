package io.github.vestingdart.currencycalculator.provider.yahoo;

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
import io.github.vestingdart.currencycalculator.provider.RateLimitedException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.net.URI;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Prices from <a href="https://finance.yahoo.com">Yahoo Finance</a>: currencies, futures (metals,
 * energy, agriculture), stock indices and crypto. It covers nearly the whole asset catalog, is
 * (near) real-time for currencies and crypto and has long histories, so it is the main source.
 *
 * <p>Uses the chart endpoint of Yahoo's unofficial web API - not documented by Yahoo, but used by
 * many libraries such as {@code yahoo-finance2}. It needs no API key and no cookie, only a
 * browser-like {@code User-Agent}, which the {@code JdkHttpFetcher} already sends. One request per
 * symbol (the symbol is URL-encoded: {@code GC=F} becomes {@code GC%3DF}):
 * <pre>{@code GET https://query2.finance.yahoo.com/v8/finance/chart/GC%3DF?range=1d&interval=15m&includePrePost=false&lang=en-US}</pre>
 * Response (shortened):
 * <pre>{"chart":{"result":[{
 *   "meta":{"currency":"USD","symbol":"GC=F","instrumentType":"FUTURE","regularMarketTime":1797026399,
 *           "regularMarketPrice":3742.5,"previousClose":3730.8,"chartPreviousClose":3730.8, ...},
 *   "timestamp":[1797021000,1797021900,1797022800, ...],
 *   "indicators":{"quote":[{"close":[3738.2,3739.6,null, ...],"open":[...],"high":[...], ...}]}}],
 *  "error":null}}</pre>
 * An unknown symbol is answered with HTTP 404 and
 * {@code {"chart":{"result":null,"error":{"code":"Not Found","description":"No data found, ..."}}}}.
 *
 * <p>Two conversions may be needed before Yahoo's prices fit our model (see {@code PriceConversion}):
 * <ul>
 *   <li><b>Sub-units:</b> grain, coffee and sugar futures are quoted in US cents (currency
 *       {@code "USX"}), London shares in pence ({@code "GBp"}). Those prices are divided by 100.</li>
 *   <li><b>Pairs quoted per dollar:</b> {@code USDJPY=X} means "158.2 yen per US dollar", but we
 *       need the price of one yen in US dollars - so the price is inverted (1 / 158.2). Pairs such
 *       as {@code EURUSD=X} already mean "US dollars per euro" and are used as they are.</li>
 * </ul>
 *
 * <p>Yahoo quickly answers HTTP 429 "Too Many Requests" if it is called too often. The base class
 * then pauses all requests for a while, and {@link #fetchQuotes} stops at the first 429.
 */
public final class YahooFinanceProvider extends AbstractHttpProvider {

    public static final String ID = "yahoo";

    private static final String PRIMARY_HOST = "query2.finance.yahoo.com";
    private static final String FALLBACK_HOST = "query1.finance.yahoo.com";
    private static final String CHART_URL =
            "https://%s/v8/finance/chart/%s?range=%s&interval=%s&includePrePost=false&lang=en-US";

    /** Quotes use today's chart: its meta data has the price, its 15-minute bars feed the sparkline. */
    private static final ChartParams QUOTE_CHART = new ChartParams("1d", "15m");

    public YahooFinanceProvider(HttpFetcher http, Clock clock) {
        super(http, new RateLimiter(2, 4), clock);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Yahoo Finance";
    }

    @Override
    public String website() {
        return "https://finance.yahoo.com";
    }

    /** Yahoo has a price history for every symbol it can quote, for all ranges. */
    @Override
    public boolean supportsHistory(Asset asset, HistoryRange range) {
        return asset.hasSource(ID);
    }

    /**
     * Fetches one chart per asset. An asset that fails (e.g. an unknown symbol) is skipped. After
     * an HTTP 429 no further requests are sent and the quotes fetched so far are returned.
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
                // Yahoo wants us to slow down: every further request would fail as well (and make
                // the pause longer). Keep what we have - or report the rate limit if we have nothing.
                if (quotes.isEmpty()) {
                    throw e;
                }
                break;
            } catch (ProviderException e) {
                // Only this asset failed - the next provider in the chain may know it. If nothing
                // works at all, a fault of Yahoo itself is the more important one to report.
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

    @Override
    public PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException {
        String symbol = asset.sourceSymbol(ID)
                .orElseThrow(() -> ProviderException.noData(ID, "No Yahoo symbol for " + asset.code()));
        JsonNode chart = fetchChart(symbol, ChartParams.forHistory(range));
        PriceConversion conversion = PriceConversion.of(asset, symbol, chart.path("meta"));
        List<PricePoint> points = closePoints(chart, conversion);
        if (range == HistoryRange.D1) {
            points = lastDay(points);
        } else if (!range.intraday()) {
            points = tradingDays(points, exchangeZone(chart.path("meta")));
        }
        if (points.isEmpty()) {
            throw ProviderException.noData(ID, "No price history for " + symbol + " (" + range.label() + ")");
        }
        return new PriceSeries(asset.code(), conversion.currency(), points, ID, range.intraday());
    }

    /** One quote: price, previous close and time come from the chart's meta data, the sparkline from its bars. */
    private ProviderQuote fetchQuote(Asset asset, String symbol) throws ProviderException {
        JsonNode chart = fetchChart(symbol, QUOTE_CHART);
        JsonNode meta = chart.path("meta");
        PriceConversion conversion = PriceConversion.of(asset, symbol, meta);

        double price = positive(meta, "regularMarketPrice")
                .map(conversion::apply)
                .filter(Double::isFinite)
                .orElseThrow(() -> ProviderException.noData(ID, "No current price for " + symbol));
        Double previousClose = previousClose(meta).map(conversion::apply).orElse(null);
        Instant time = Json.integer(meta, "regularMarketTime")
                .filter(seconds -> seconds > 0)
                .map(Instant::ofEpochSecond)
                .orElseGet(clock::instant);

        return new ProviderQuote(asset.code(), price, previousClose, conversion.currency(), time, ID,
                freshness(meta), closePoints(chart, conversion));
    }

    /**
     * Fetches the chart of one symbol and returns {@code chart.result[0]}.
     *
     * <p>Asks query2 first. If query2 itself seems to be broken (see {@link #isHostProblem}), the
     * same request is sent to query1 - but never after a 429, because more requests would only
     * make the pause that Yahoo asked for longer.
     */
    private JsonNode fetchChart(String symbol, ChartParams params) throws ProviderException {
        JsonNode response;
        try {
            response = getJson(chartUri(PRIMARY_HOST, symbol, params), Map.of());
        } catch (ProviderException primaryFailure) {
            if (!isHostProblem(primaryFailure)) {
                throw primaryFailure;
            }
            try {
                response = getJson(chartUri(FALLBACK_HOST, symbol, params), Map.of());
            } catch (ProviderException fallbackFailure) {
                fallbackFailure.addSuppressed(primaryFailure);
                throw fallbackFailure;
            }
        }
        return chartResult(response, symbol);
    }

    private static URI chartUri(String host, String symbol, ChartParams params) {
        // encode() makes the symbol safe for the URL: "^GDAXI" -> "%5EGDAXI", "GC=F" -> "GC%3DF"
        return URI.create(CHART_URL.formatted(host, encode(symbol), params.range(), params.interval()));
    }

    /**
     * {@code true} if a failure is the host's fault rather than the symbol's: no usable answer at
     * all (status 0: network error, time-out, or a body that is not JSON) or a server error (5xx).
     * A client error such as 404 "unknown symbol" would be the same on the other host.
     */
    private static boolean isHostProblem(ProviderException failure) {
        if (failure instanceof RateLimitedException || failure.getCause() instanceof InterruptedException) {
            return false; // never send more requests after a 429, nor when the application shuts down
        }
        int status = failure.httpStatus();
        return status == 0 || status >= 500;
    }

    /** Returns {@code chart.result[0]}, or throws with Yahoo's own error message. */
    private static JsonNode chartResult(JsonNode response, String symbol) throws ProviderException {
        JsonNode chart = response.path("chart");
        JsonNode result = chart.path("result").path(0);
        if (result.isObject()) {
            return result;
        }
        JsonNode error = chart.path("error");
        Optional<String> reason = Json.text(error, "description").or(() -> Json.text(error, "code"));
        if (reason.isPresent()) {
            // Yahoo works, it just has nothing for this symbol (e.g. "symbol may be delisted").
            throw ProviderException.noData(ID, "No data for " + symbol + ": " + reason.get());
        }
        // Neither a chart nor an error: an answer we cannot read - a fault of Yahoo, not of the symbol.
        throw new ProviderException(ID, "No data for " + symbol + ": the response contains no chart");
    }

    /**
     * The previous session's close, in Yahoo's units (not yet converted). {@code previousClose} is
     * missing in some responses; {@code chartPreviousClose} - the close before the chart's first
     * bar - means the same for a one-day chart. As a last resort it is calculated from the change
     * in percent.
     */
    private static Optional<Double> previousClose(JsonNode meta) {
        Optional<Double> reported = positive(meta, "previousClose")
                .or(() -> positive(meta, "chartPreviousClose"));
        if (reported.isPresent()) {
            return reported;
        }
        // price = previous * (1 + percent / 100), so previous = price / (1 + percent / 100)
        Optional<Double> price = positive(meta, "regularMarketPrice");
        Optional<Double> changePercent = Json.number(meta, "regularMarketChangePercent");
        if (price.isEmpty() || changePercent.isEmpty() || changePercent.get() <= -100) {
            return Optional.empty();
        }
        return Optional.of(price.get() / (1 + changePercent.get() / 100));
    }

    /** Currencies and crypto are (nearly) real-time on Yahoo; exchange data (futures, indices, shares) is delayed. */
    private static Freshness freshness(JsonNode meta) {
        String instrumentType = Json.text(meta, "instrumentType").orElse("").toUpperCase(Locale.ROOT);
        return switch (instrumentType) {
            case "CURRENCY", "CRYPTOCURRENCY" -> Freshness.LIVE;
            default -> Freshness.DELAYED;
        };
    }

    /**
     * The closing prices of the chart's bars, i.e. {@code timestamp[i]} (epoch seconds) paired with
     * {@code indicators.quote[0].close[i]}, converted like the price. Yahoo sends {@code null} for
     * bars without trades; those are skipped. Without bars (no {@code timestamp}) the list is empty.
     */
    private static List<PricePoint> closePoints(JsonNode chart, PriceConversion conversion) {
        JsonNode timestamps = chart.path("timestamp");
        JsonNode closes = chart.path("indicators").path("quote").path(0).path("close");
        int count = Math.min(timestamps.size(), closes.size());
        List<PricePoint> points = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Optional<Double> seconds = Json.number(timestamps.get(i));
            Optional<Double> value = Json.number(closes.get(i))
                    .filter(close -> close > 0)
                    .map(conversion::apply)
                    .filter(Double::isFinite);
            if (seconds.isPresent() && value.isPresent()) {
                points.add(new PricePoint(seconds.get().longValue() * 1000, value.get()));
            }
        }
        return points;
    }

    /** A numeric field, if it is present and greater than zero. */
    private static Optional<Double> positive(JsonNode node, String field) {
        return Json.number(node, field).filter(value -> value > 0);
    }

    // ---------------------------------------------------------------------------------------------
    // Small helper types
    // ---------------------------------------------------------------------------------------------

    /**
     * The 24 hours up to the newest bar. The 1-day chart asks Yahoo for 5 days and keeps the last
     * day: Yahoo's own "1d" range is empty on weekends and before a market opens, and the chart
     * should then show the last trading session rather than nothing.
     */
    static List<PricePoint> lastDay(List<PricePoint> points) {
        if (points.isEmpty()) {
            return points;
        }
        long from = points.getLast().time() - Duration.ofDays(1).toMillis();
        return points.stream().filter(point -> point.time() >= from).toList();
    }

    /**
     * Daily, weekly and monthly bars start at midnight (or the opening) in the exchange's time
     * zone - for a currency pair traded in London that is 23:00 UTC of the previous day in summer,
     * for the Nikkei 15:00 UTC. Charts line daily series up by UTC day, so each bar is moved to
     * midnight UTC of its trading day, the date in the exchange's time zone. If two bars fall on
     * one day (Yahoo sometimes sends the running day twice), the later one wins.
     */
    static List<PricePoint> tradingDays(List<PricePoint> points, ZoneId exchangeZone) {
        List<PricePoint> days = new ArrayList<>(points.size());
        for (PricePoint point : points) {
            LocalDate day = Instant.ofEpochMilli(point.time()).atZone(exchangeZone).toLocalDate();
            PricePoint moved = new PricePoint(day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), point.value());
            long previous = days.isEmpty() ? Long.MIN_VALUE : days.getLast().time();
            if (moved.time() == previous) {
                days.set(days.size() - 1, moved);
            } else if (moved.time() > previous) {
                days.add(moved);
            }
        }
        return days;
    }

    /** The exchange's time zone from the chart's {@code meta}; UTC if Yahoo does not tell. */
    static ZoneId exchangeZone(JsonNode meta) {
        Optional<String> name = Json.text(meta, "exchangeTimezoneName");
        if (name.isPresent()) {
            try {
                return ZoneId.of(name.get());
            } catch (DateTimeException e) {
                // unknown name - fall back to the current offset
            }
        }
        return Json.integer(meta, "gmtoffset")
                .filter(seconds -> Math.abs(seconds) <= 18 * 3600)
                .<ZoneId>map(seconds -> ZoneOffset.ofTotalSeconds(seconds.intValue()))
                .orElse(ZoneOffset.UTC);
    }

    /** The {@code range} and {@code interval} parameters of a chart request. */
    private record ChartParams(String range, String interval) {

        /** Bar sizes that give a detailed but not too heavy chart for each range of the dashboard. */
        static ChartParams forHistory(HistoryRange range) {
            return switch (range) {
                case D1 -> new ChartParams("5d", "5m"); // trimmed to the last day, see lastDay()
                case W1 -> new ChartParams("5d", "30m");
                case M1 -> new ChartParams("1mo", "60m");
                case M3 -> new ChartParams("3mo", "1d");
                case Y1 -> new ChartParams("1y", "1d");
                case Y5 -> new ChartParams("5y", "1wk");
                case MAX -> new ChartParams("max", "1mo");
            };
        }
    }

    /**
     * A currency as Yahoo reports it, with sub-units resolved.
     *
     * @param currency ISO 4217 code of the main unit, e.g. {@code "USD"}
     * @param divisor  100 if Yahoo reports prices in a sub-unit (cents, pence, agorot), otherwise 1
     */
    private record CurrencyScale(String currency, double divisor) {

        static CurrencyScale of(String yahooCurrency) {
            // Careful: "GBp" (pence) and "GBP" (pounds) only differ in upper / lower case!
            return switch (yahooCurrency) {
                case "USX", "USc" -> new CurrencyScale("USD", 100); // US cents: grain, coffee, sugar futures
                case "GBp", "GBX" -> new CurrencyScale("GBP", 100); // British pence: London Stock Exchange
                case "ZAc", "ZAC" -> new CurrencyScale("ZAR", 100); // South African cents: Johannesburg
                case "ILA" -> new CurrencyScale("ILS", 100);        // Israeli agorot: Tel Aviv
                default -> new CurrencyScale(yahooCurrency.toUpperCase(Locale.ROOT), 1);
            };
        }
    }

    /**
     * Turns a price as Yahoo reports it into the price we report: first the sub-unit is resolved
     * (532.25 US cents = 5.3225 USD), then a pair quoted per US dollar is inverted
     * (158.2 yen per dollar = 1 / 158.2 = 0.00632 dollars per yen).
     *
     * @param currency currency of the converted prices
     * @param divisor  see {@link CurrencyScale#divisor()}
     * @param invert   {@code true} to report {@code 1 / price}
     */
    private record PriceConversion(String currency, double divisor, boolean invert) {

        static PriceConversion of(Asset asset, String symbol, JsonNode meta) {
            CurrencyScale scale = CurrencyScale.of(Json.text(meta, "currency").orElse(Asset.USD));
            if (isQuotedPerUsDollar(asset, symbol)) {
                return new PriceConversion(Asset.USD, scale.divisor(), true);
            }
            return new PriceConversion(scale.currency(), scale.divisor(), false);
        }

        /**
         * {@code true} for FX symbols that mean "units of the asset per US dollar": {@code USDJPY=X}
         * and its short form {@code JPY=X} for the yen. {@code EURUSD=X} is not one of them.
         */
        static boolean isQuotedPerUsDollar(Asset asset, String symbol) {
            return symbol.equalsIgnoreCase("USD" + asset.code() + "=X")
                    || symbol.equalsIgnoreCase(asset.code() + "=X");
        }

        double apply(double yahooPrice) {
            double price = yahooPrice / divisor;
            return invert ? 1.0 / price : price;
        }
    }
}
