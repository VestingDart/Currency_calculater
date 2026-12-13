package io.github.vestingdart.currencycalculator.provider.yahoo;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.provider.RateLimitedException;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import io.github.vestingdart.currencycalculator.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

/**
 * Uses hand-built chart responses in Yahoo's documented format - not recorded data, see
 * {@code src/test/resources/fixtures/yahoo/README.md}.
 */
class YahooFinanceProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    // Answers to quote requests (range=1d, interval=15m)
    private static final String GOLD = Fixtures.read("yahoo/chart-gc-f-1d-15m.json");
    private static final String EUR_USD = Fixtures.read("yahoo/chart-eurusd-1d-15m.json");
    private static final String USD_JPY = Fixtures.read("yahoo/chart-usdjpy-1d-15m.json");
    private static final String WHEAT = Fixtures.read("yahoo/chart-zw-f-1d-15m.json");
    private static final String DAX = Fixtures.read("yahoo/chart-gdaxi-1d-15m.json");
    private static final String BITCOIN = Fixtures.read("yahoo/chart-btc-usd-1d-15m.json");
    private static final String STOXX_WITHOUT_BARS = Fixtures.read("yahoo/chart-stoxx50e-1d-no-bars.json");
    private static final String NOT_FOUND = Fixtures.read("yahoo/chart-not-found.json");
    // Answers to history requests
    private static final String GOLD_ONE_MONTH = Fixtures.read("yahoo/chart-gc-f-1mo-60m.json");
    private static final String GOLD_ONE_YEAR = Fixtures.read("yahoo/chart-gc-f-1y-1d.json");
    private static final String USD_JPY_THREE_MONTHS = Fixtures.read("yahoo/chart-usdjpy-3mo-1d.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return Arrays.stream(codes).map(CATALOG::require).toList();
    }

    /** URL part that matches the chart request of one (already URL-encoded) symbol on both hosts. */
    private static String chartOf(String encodedSymbol) {
        return "/v8/finance/chart/" + encodedSymbol + "?";
    }

    private static long millis(String isoTime) {
        return Instant.parse(isoTime).toEpochMilli();
    }

    /** Returns a copy of a chart response whose {@code meta} object was changed by {@code change}. */
    private static String editMeta(String chartJson, Consumer<ObjectNode> change) throws JsonProcessingException {
        JsonNode root = Json.parse(chartJson);
        change.accept((ObjectNode) root.path("chart").path("result").path(0).path("meta"));
        return Json.write(root);
    }

    // ---------------------------------------------------------------------------------------------
    // Quotes
    // ---------------------------------------------------------------------------------------------

    @Test
    void quotesGoldFuturesAsDelayedPriceWithPreviousCloseAndSparkline() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), GOLD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote gold = provider.fetchQuotes(assets("XAU")).get("XAU");

        assertThat(gold.price()).isEqualTo(3742.5);
        assertThat(gold.previousClose()).isEqualTo(3730.8);
        assertThat(gold.currency()).isEqualTo("USD");
        assertThat(gold.freshness()).isEqualTo(Freshness.DELAYED); // exchange data comes with a delay
        assertThat(gold.time()).isEqualTo(Instant.parse("2026-12-11T21:59:59Z"));
        assertThat(gold.source()).isEqualTo(YahooFinanceProvider.ID);
        // Six bars, two of them without trades (null) - only the four real closes are used.
        assertThat(gold.intraday()).containsExactly(
                new PricePoint(millis("2026-12-11T20:30:00Z"), 3738.2),
                new PricePoint(millis("2026-12-11T20:45:00Z"), 3739.6),
                new PricePoint(millis("2026-12-11T21:15:00Z"), 3741.0),
                new PricePoint(millis("2026-12-11T21:30:00Z"), 3742.5));
        assertThat(http.requests()).singleElement().hasToString("https://query2.finance.yahoo.com"
                + "/v8/finance/chart/GC%3DF?range=1d&interval=15m&includePrePost=false&lang=en-US");
    }

    @Test
    void usesDollarsPerEuroPairAsItIs() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("EURUSD%3DX"), EUR_USD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote eur = provider.fetchQuotes(assets("EUR")).get("EUR");

        assertThat(eur.price()).isEqualTo(1.0786);
        assertThat(eur.previousClose()).isEqualTo(1.0802);
        assertThat(eur.currency()).isEqualTo("USD");
        assertThat(eur.freshness()).isEqualTo(Freshness.LIVE); // currencies are (nearly) real-time
        assertThat(eur.intraday()).extracting(PricePoint::value).containsExactly(1.0791, 1.0789, 1.0788, 1.0786);
    }

    @Test
    void invertsPairsThatAreQuotedPerDollar() throws ProviderException {
        // USDJPY=X means "158.2 yen per dollar" (currency JPY) - we need the dollar price of one yen.
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("USDJPY%3DX"), USD_JPY);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote yen = provider.fetchQuotes(assets("JPY")).get("JPY");

        assertThat(yen.price()).isCloseTo(1 / 158.2, within(1e-12)); // ≈ 0.00632 USD
        assertThat(yen.previousClose()).isCloseTo(1 / 157.9, within(1e-12));
        assertThat(yen.currency()).isEqualTo("USD");
        assertThat(yen.freshness()).isEqualTo(Freshness.LIVE);
        assertThat(yen.intraday()).extracting(PricePoint::value).containsExactly(1 / 158.05, 1 / 158.12, 1 / 158.2);
    }

    @Test
    void alsoInvertsTheShortFormOfPairsQuotedPerDollar() throws ProviderException {
        // "JPY=X" is Yahoo's short form of "USDJPY=X".
        Asset yen = new Asset("JPY", "Japanese Yen", null, AssetCategory.FIAT, null, null, null, null, null,
                Map.of(YahooFinanceProvider.ID, "JPY=X"));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("JPY%3DX"), USD_JPY);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote quote = provider.fetchQuotes(List.of(yen)).get("JPY");

        assertThat(quote.price()).isCloseTo(1 / 158.2, within(1e-12));
        assertThat(quote.currency()).isEqualTo("USD");
    }

    @Test
    void convertsUsCentsIntoDollars() throws ProviderException {
        // Grain futures are quoted in US cents per bushel (currency "USX"): 532.25 cents = 5.3225 USD.
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("ZW%3DF"), WHEAT);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote wheat = provider.fetchQuotes(assets("WHEAT")).get("WHEAT");

        assertThat(wheat.price()).isCloseTo(5.3225, within(1e-12));
        assertThat(wheat.previousClose()).isCloseTo(5.285, within(1e-12));
        assertThat(wheat.currency()).isEqualTo("USD");
        assertThat(wheat.freshness()).isEqualTo(Freshness.DELAYED);
        assertThat(wheat.intraday()).extracting(PricePoint::value)
                .containsExactly(530.75 / 100, 531.5 / 100, 532.0 / 100, 532.25 / 100);
    }

    @ParameterizedTest(name = "\"{0}\" -> {2}, divided by {1}")
    @CsvSource({
            "USX, 100, USD",
            "USc, 100, USD",
            "GBp, 100, GBP",
            "GBX, 100, GBP",
            "ZAc, 100, ZAR",
            "ZAC, 100, ZAR",
            "ILA, 100, ILS",
            "GBP,   1, GBP", // pounds, not pence - only upper / lower case differs from "GBp"
            "EUR,   1, EUR"
    })
    void resolvesSubUnitCurrencies(String yahooCurrency, double divisor, String expectedCurrency) throws Exception {
        // Only the currency matters here, so the gold chart is simply given another currency.
        String chart = editMeta(GOLD, meta -> meta.put("currency", yahooCurrency));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote quote = provider.fetchQuotes(assets("XAU")).get("XAU");

        assertThat(quote.currency()).isEqualTo(expectedCurrency);
        assertThat(quote.price()).isEqualTo(3742.5 / divisor);
        assertThat(quote.previousClose()).isEqualTo(3730.8 / divisor);
        assertThat(quote.intraday().getLast().value()).isEqualTo(3742.5 / divisor);
    }

    @Test
    void keepsTheCurrencyOfAnIndexAndEncodesTheSymbolInTheUrl() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("%5EGDAXI"), DAX);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote dax = provider.fetchQuotes(assets("DAX")).get("DAX");

        assertThat(dax.price()).isEqualTo(24502.87);
        assertThat(dax.previousClose()).isEqualTo(24391.54);
        assertThat(dax.currency()).isEqualTo("EUR"); // the service converts it into US dollars
        assertThat(dax.freshness()).isEqualTo(Freshness.DELAYED);
        assertThat(http.requests()).singleElement().hasToString("https://query2.finance.yahoo.com"
                + "/v8/finance/chart/%5EGDAXI?range=1d&interval=15m&includePrePost=false&lang=en-US");
    }

    @Test
    void fallsBackToChartPreviousCloseWhenPreviousCloseIsMissing() throws Exception {
        String chart = editMeta(GOLD, meta -> meta.remove("previousClose"));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote gold = provider.fetchQuotes(assets("XAU")).get("XAU");

        assertThat(gold.previousClose()).isEqualTo(3730.8); // chartPreviousClose
    }

    @Test
    void derivesPreviousCloseFromChangePercentAsLastResort() throws Exception {
        String chart = editMeta(BITCOIN, meta -> meta.remove(List.of("previousClose", "chartPreviousClose")));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("BTC-USD"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote bitcoin = provider.fetchQuotes(assets("BTC")).get("BTC");

        // 47980.25 / (1 + 4.20386 / 100) - the same as the previousClose that was removed above
        assertThat(bitcoin.previousClose()).isCloseTo(46044.6, within(0.01));
        assertThat(bitcoin.price()).isEqualTo(47980.25);
        assertThat(bitcoin.freshness()).isEqualTo(Freshness.LIVE); // crypto trades around the clock
        assertThat(bitcoin.time()).isEqualTo(Instant.parse("2026-12-12T11:58:00Z"));
    }

    @Test
    void hasNoPreviousCloseWhenYahooGivesNoHintAtAll() throws Exception {
        String chart = editMeta(BITCOIN, meta -> meta.remove(
                List.of("previousClose", "chartPreviousClose", "regularMarketChangePercent")));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("BTC-USD"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote bitcoin = provider.fetchQuotes(assets("BTC")).get("BTC");

        assertThat(bitcoin.previousClose()).isNull();
        assertThat(bitcoin.price()).isEqualTo(47980.25);
    }

    @Test
    void usesTheClockWhenTheMarketTimeIsMissing() throws Exception {
        String chart = editMeta(GOLD, meta -> meta.remove("regularMarketTime"));
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote gold = provider.fetchQuotes(assets("XAU")).get("XAU");

        assertThat(gold.time()).isEqualTo(clock.instant());
    }

    @Test
    void quoteWorksWithoutIntradayBars() throws ProviderException {
        // E.g. a market that has not traded yet today: meta data, but no "timestamp" and no closes.
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("%5ESTOXX50E"), STOXX_WITHOUT_BARS);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        ProviderQuote stoxx = provider.fetchQuotes(assets("SX5E")).get("SX5E");

        assertThat(stoxx.price()).isEqualTo(5712.4);
        assertThat(stoxx.currency()).isEqualTo("EUR");
        assertThat(stoxx.intraday()).isEmpty();
    }

    @Test
    void skipsChartWithoutCurrentPrice() throws Exception {
        String goldWithoutPrice = editMeta(GOLD, meta -> meta.remove("regularMarketPrice"));
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(chartOf("GC%3DF"), goldWithoutPrice)
                .on(chartOf("EURUSD%3DX"), EUR_USD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XAU", "EUR"));

        assertThat(quotes).containsOnlyKeys("EUR");
    }

    @Test
    void ignoresAssetsWithoutYahooSymbol() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("EURUSD%3DX"), EUR_USD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        // USD has no Yahoo symbol - it is the currency all prices are converted into.
        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("USD", "EUR"));

        assertThat(quotes).containsOnlyKeys("EUR");
        assertThat(http.requests()).hasSize(1);
    }

    @Test
    void skipsUnknownSymbolButKeepsTheOtherQuotes() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(chartOf("EURUSD%3DX"), EUR_USD)
                .onStatus(chartOf("GC%3DF"), 404, NOT_FOUND)
                .on(chartOf("%5EGDAXI"), DAX);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "XAU", "DAX"));

        assertThat(quotes).containsOnlyKeys("EUR", "DAX");
        assertThat(http.count("query1")).isZero(); // the other host would not know the symbol either
    }

    @Test
    void reportsYahooErrorMessageEvenWithHttp200() {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), NOT_FOUND);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("GC=F")
                .hasMessageContaining("No data found, symbol may be delisted");
    }

    @Test
    void failsWhenNotASingleQuoteCouldBeFetched() {
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("finance.yahoo.com", 404, NOT_FOUND);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU", "EUR")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("yahoo")
                .hasMessageContaining("HTTP 404");
    }

    @Test
    void stopsAtTheFirstTooManyRequestsAndKeepsWhatItHas() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(chartOf("EURUSD%3DX"), EUR_USD)
                .onStatus(chartOf("GC%3DF"), 429, "Too Many Requests")
                .on(chartOf("%5EGDAXI"), DAX);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "XAU", "DAX"));

        assertThat(quotes).containsOnlyKeys("EUR");
        assertThat(http.count("GDAXI")).isZero(); // not asked any more after the 429
        assertThat(http.count("query1")).isZero(); // and no second host is tried either
        assertThat(provider.cooldownUntil()).isPresent();

        // While cooling down, the provider fails at once - without sending a request.
        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR", "DAX")))
                .isInstanceOf(RateLimitedException.class);
        assertThat(http.requests()).hasSize(2);
    }

    // ---------------------------------------------------------------------------------------------
    // Whose fault is it? Only a fault of Yahoo itself may pause it for all assets.
    // ---------------------------------------------------------------------------------------------

    @Test
    void anUnknownSymbolIsNoFaultOfYahoo() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus(chartOf("GC%3DF"), 404, NOT_FOUND)
                .on(chartOf("EURUSD%3DX"), NOT_FOUND); // the same error, but with HTTP 200
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        for (String code : List.of("XAU", "EUR")) {
            assertThatThrownBy(() -> provider.fetchQuotes(assets(code)))
                    .as(code)
                    .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse());
            assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require(code), HistoryRange.M1))
                    .as(code)
                    .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse());
        }
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("USD"), HistoryRange.M1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No Yahoo symbol for USD");
    }

    @Test
    void aChartWithoutPriceOrBarsIsNoFaultOfYahoo() throws Exception {
        String goldWithoutPrice = editMeta(GOLD, meta -> meta.remove("regularMarketPrice"));
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(chartOf("GC%3DF"), goldWithoutPrice)
                .on(chartOf("%5ESTOXX50E"), STOXX_WITHOUT_BARS);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No current price for GC=F");
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("SX5E"), HistoryRange.M1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No price history for ^STOXX50E");
    }

    @Test
    void anAnswerWithNeitherChartNorErrorIsAFaultOfYahoo() {
        // Maybe Yahoo changed its format - then every symbol fails like this, and Yahoo must be paused.
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), "{\"finance\": {\"result\": null}}");
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isTrue())
                .hasMessageContaining("the response contains no chart");
    }

    @Test
    void reportsAFaultOfYahooRatherThanAnUnknownSymbolWhenNothingWorks() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus(chartOf("GC%3DF"), 404, NOT_FOUND)
                .onNetworkError(chartOf("EURUSD%3DX"));
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        // The unknown symbol fails first, but the network error is what the service must hear about.
        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU", "EUR")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isTrue())
                .hasMessageContaining("Network error");
    }

    // ---------------------------------------------------------------------------------------------
    // Fallback from query2 to query1
    // ---------------------------------------------------------------------------------------------

    @Test
    void asksQuery1WhenQuery2HasANetworkError() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onNetworkError("query2.finance.yahoo.com")
                .on("query1.finance.yahoo.com" + chartOf("GC%3DF"), GOLD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XAU"));

        assertThat(quotes.get("XAU").price()).isEqualTo(3742.5);
        assertThat(http.requests()).extracting(URI::getHost)
                .containsExactly("query2.finance.yahoo.com", "query1.finance.yahoo.com");
    }

    @ParameterizedTest(name = "HTTP {0}")
    @ValueSource(ints = {500, 502, 503})
    void asksQuery1WhenQuery2HasAServerError(int status) throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("query2.finance.yahoo.com", status, "Server error")
                .on("query1.finance.yahoo.com", GOLD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThat(provider.fetchQuotes(assets("XAU"))).containsOnlyKeys("XAU");
        assertThat(http.count("query1")).isEqualTo(1);
    }

    @Test
    void asksQuery1WhenQuery2SendsNoJson() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("query2.finance.yahoo.com", "<html><body>Will be right back...</body></html>")
                .on("query1.finance.yahoo.com", GOLD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThat(provider.fetchQuotes(assets("XAU"))).containsOnlyKeys("XAU");
    }

    @ParameterizedTest(name = "HTTP {0}")
    @ValueSource(ints = {400, 404, 429})
    void doesNotAskQuery1AfterAClientErrorOrTooManyRequests(int status) {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("query2.finance.yahoo.com", status, "Client error")
                .on("query1.finance.yahoo.com", GOLD);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU"))).isInstanceOf(ProviderException.class);
        assertThat(http.count("query1")).isZero();
    }

    @Test
    void failsWhenBothHostsAreUnreachable() {
        FakeHttpFetcher http = new FakeHttpFetcher().onNetworkError("finance.yahoo.com");
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        Throwable failure = catchThrowable(() -> provider.fetchQuotes(assets("XAU")));

        assertThat(failure)
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("query1.finance.yahoo.com");
        assertThat(failure.getSuppressed()).hasSize(1); // the failure of query2 is kept, too
        assertThat(http.requests()).hasSize(2);
    }

    // ---------------------------------------------------------------------------------------------
    // History
    // ---------------------------------------------------------------------------------------------

    @Test
    void fetchesOneMonthOfHourlyBars() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), GOLD_ONE_MONTH);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("XAU"), HistoryRange.M1);

        assertThat(http.requests()).singleElement().asString().contains("range=1mo&interval=60m&");
        assertThat(series.asset()).isEqualTo("XAU");
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.source()).isEqualTo(YahooFinanceProvider.ID);
        assertThat(series.intraday()).isTrue();
        assertThat(series.points()).containsExactly(
                new PricePoint(millis("2026-12-11T16:00:00Z"), 3728.4),
                new PricePoint(millis("2026-12-11T17:00:00Z"), 3733.9),
                // 18:00 has no close (null) and is skipped
                new PricePoint(millis("2026-12-11T19:00:00Z"), 3736.2),
                new PricePoint(millis("2026-12-11T20:00:00Z"), 3739.8),
                new PricePoint(millis("2026-12-11T21:00:00Z"), 3742.5));
    }

    @Test
    void fetchesOneYearOfDailyBars() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), GOLD_ONE_YEAR);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("XAU"), HistoryRange.Y1);

        assertThat(http.requests()).singleElement().asString().contains("range=1y&interval=1d&");
        assertThat(series.intraday()).isFalse();
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.points()).extracting(PricePoint::value)
                .containsExactly(3705.4, 3712.9, 3698.6, 3721.3, 3730.8, 3742.5);
        // Yahoo dates the bars 00:00 New York time (05:00 UTC); they move to midnight UTC of that day
        assertThat(series.points().getFirst().time()).isEqualTo(millis("2026-12-04T00:00:00Z"));
        assertThat(series.points().getLast().time()).isEqualTo(millis("2026-12-11T00:00:00Z"));
    }

    @Test
    void datesDailyBarsByTheirTradingDayInTheExchangesTimeZone() {
        // 00:00 in London in summer is 23:00 UTC of the day before
        List<PricePoint> london = List.of(
                new PricePoint(millis("2026-06-18T23:00:00Z"), 1.07),
                new PricePoint(millis("2026-06-19T23:00:00Z"), 1.08));
        assertThat(YahooFinanceProvider.tradingDays(london, ZoneId.of("Europe/London"))).containsExactly(
                new PricePoint(millis("2026-06-19T00:00:00Z"), 1.07),
                new PricePoint(millis("2026-06-20T00:00:00Z"), 1.08));

        // 00:00 in Tokyo is 15:00 UTC of the day before
        List<PricePoint> tokyo = List.of(new PricePoint(millis("2026-06-18T15:00:00Z"), 38_500));
        assertThat(YahooFinanceProvider.tradingDays(tokyo, ZoneId.of("Asia/Tokyo")))
                .containsExactly(new PricePoint(millis("2026-06-19T00:00:00Z"), 38_500));

        // a bar dated at the opening (09:30 in New York) keeps its day as well
        List<PricePoint> newYork = List.of(new PricePoint(millis("2026-06-19T13:30:00Z"), 5_400));
        assertThat(YahooFinanceProvider.tradingDays(newYork, ZoneId.of("America/New_York")))
                .containsExactly(new PricePoint(millis("2026-06-19T00:00:00Z"), 5_400));
    }

    @Test
    void keepsTheLaterBarWhenTwoFallOnTheSameDay() {
        // Yahoo sometimes sends the running day twice: at its start and at the last trade
        List<PricePoint> bars = List.of(
                new PricePoint(millis("2026-12-10T05:00:00Z"), 3730.8),
                new PricePoint(millis("2026-12-11T05:00:00Z"), 3740.0),
                new PricePoint(millis("2026-12-11T19:12:00Z"), 3742.5));
        assertThat(YahooFinanceProvider.tradingDays(bars, ZoneId.of("America/New_York"))).containsExactly(
                new PricePoint(millis("2026-12-10T00:00:00Z"), 3730.8),
                new PricePoint(millis("2026-12-11T00:00:00Z"), 3742.5));
    }

    @Test
    void readsTheExchangesTimeZoneFromTheMetaData() throws JsonProcessingException {
        assertThat(YahooFinanceProvider.exchangeZone(Json.parse("""
                {"exchangeTimezoneName":"Asia/Tokyo","gmtoffset":32400}"""))).isEqualTo(ZoneId.of("Asia/Tokyo"));
        assertThat(YahooFinanceProvider.exchangeZone(Json.parse("""
                {"exchangeTimezoneName":"Nowhere/Land","gmtoffset":3600}"""))).isEqualTo(ZoneOffset.ofHours(1));
        assertThat(YahooFinanceProvider.exchangeZone(Json.parse("{}"))).isEqualTo(ZoneOffset.UTC);
    }

    @Test
    void invertsTheHistoryOfPairsQuotedPerDollar() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("USDJPY%3DX"), USD_JPY_THREE_MONTHS);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("JPY"), HistoryRange.M3);

        assertThat(http.requests()).singleElement().asString().contains("range=3mo&interval=1d&");
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.intraday()).isFalse();
        assertThat(series.points()).extracting(PricePoint::value)
                .containsExactly(1 / 156.84, 1 / 157.1, 1 / 157.45, 1 / 157.62, 1 / 157.9, 1 / 158.2);
    }

    @Test
    void oneDayChartShowsTheLastTradingDayEvenOnAWeekend() throws ProviderException {
        // Saturday noon: the newest bar is Friday 21:00 UTC; Yahoo's 5-day answer has 3 days of bars.
        long friday21 = Instant.parse("2026-12-11T21:00:00Z").getEpochSecond();
        StringBuilder timestamps = new StringBuilder();
        StringBuilder closes = new StringBuilder();
        for (int hour = 71; hour >= 0; hour--) {
            timestamps.append(timestamps.isEmpty() ? "" : ",").append(friday21 - hour * 3600L);
            closes.append(closes.isEmpty() ? "" : ",").append(1.07 + hour / 10_000.0);
        }
        String chart = """
                {"chart":{"result":[{"meta":{"currency":"USD","symbol":"EURUSD=X","instrumentType":"CURRENCY",
                "regularMarketPrice":1.07,"regularMarketTime":%d,"chartPreviousClose":1.0771},
                "timestamp":[%s],"indicators":{"quote":[{"close":[%s]}]}}],"error":null}}
                """.formatted(friday21, timestamps, closes);
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("EURUSD%3DX"), chart);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.D1);

        assertThat(series.points()).hasSize(25); // Thursday 21:00 .. Friday 21:00, both included
        assertThat(series.points().getFirst().time()).isEqualTo((friday21 - 24 * 3600L) * 1000);
        assertThat(series.points().getLast().time()).isEqualTo(friday21 * 1000);
        assertThat(series.intraday()).isTrue();
    }

    @Test
    void failsForHistoryWithoutBars() {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("%5ESTOXX50E"), STOXX_WITHOUT_BARS);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("SX5E"), HistoryRange.D1))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("No price history for ^STOXX50E");
    }

    @ParameterizedTest(name = "{0} -> range={1}, interval={2}")
    @CsvSource({
            "D1,  5d,  5m",
            "W1,  5d,  30m",
            "M1,  1mo, 60m",
            "M3,  3mo, 1d",
            "Y1,  1y,  1d",
            "Y5,  5y,  1wk",
            "MAX, max, 1mo"
    })
    void requestsSuitableBarsForEveryRange(HistoryRange range, String yahooRange, String interval)
            throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on(chartOf("GC%3DF"), GOLD_ONE_YEAR);
        YahooFinanceProvider provider = new YahooFinanceProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("XAU"), range);

        assertThat(http.requests()).singleElement().asString()
                .contains("range=" + yahooRange + "&interval=" + interval + "&");
        assertThat(series.intraday()).isEqualTo(range.intraday());
    }

    @Test
    void supportsHistoryForEveryAssetWithAYahooSymbol() {
        YahooFinanceProvider provider = new YahooFinanceProvider(new FakeHttpFetcher(), clock);

        assertThat(provider.supportsHistory(CATALOG.require("XAU"), HistoryRange.MAX)).isTrue();
        assertThat(provider.supportsHistory(CATALOG.require("BTC"), HistoryRange.D1)).isTrue();
        assertThat(provider.supportsHistory(CATALOG.require("USD"), HistoryRange.D1)).isFalse();
    }
}
