package io.github.vestingdart.currencycalculator.provider.coingecko;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.http.HttpResponseData;
import io.github.vestingdart.currencycalculator.model.Asset;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Uses hand-built fixtures in the documented CoinGecko formats (see {@code fixtures/coingecko/README.md}).
 *
 * <p>Careful when adding tests: the keyless rate limiter allows a burst of only 2 requests and then
 * waits 12 s (in real time) for each further one. So every test uses a fresh provider and makes at
 * most 2 requests.
 */
class CoinGeckoProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final String SIMPLE_PRICE = Fixtures.read("coingecko/simple-price.json");
    private static final String MARKET_CHART = Fixtures.read("coingecko/market-chart-bitcoin-1d.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return Arrays.stream(codes).map(CATALOG::require).toList();
    }

    private CoinGeckoProvider keyless(FakeHttpFetcher http) {
        return new CoinGeckoProvider(http, clock, null);
    }

    /** The URL of the n-th request (counting from 0) as text. */
    private static String url(FakeHttpFetcher http, int index) {
        return http.requests().get(index).toString();
    }

    // ---------------------------------------------------------------- quotes

    @Test
    void readsAllPricesFromOneBatchRequest() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);

        Map<String, ProviderQuote> quotes = keyless(http).fetchQuotes(assets("BTC", "ETH", "SOL", "XRP"));

        assertThat(quotes).containsOnlyKeys("BTC", "ETH", "SOL", "XRP");
        ProviderQuote btc = quotes.get("BTC");
        assertThat(btc.price()).isEqualTo(47980.12);
        assertThat(btc.currency()).isEqualTo("USD");
        assertThat(btc.freshness()).isEqualTo(Freshness.LIVE);
        assertThat(btc.time()).isEqualTo(Instant.parse("2026-12-12T11:59:00Z")); // last_updated_at is in seconds
        assertThat(btc.source()).isEqualTo(CoinGeckoProvider.ID);

        assertThat(http.requests()).hasSize(1);
        assertThat(url(http, 0))
                .startsWith("https://api.coingecko.com/api/v3/simple/price?")
                .contains("ids=bitcoin,ethereum,solana,ripple", "vs_currencies=usd",
                        "include_24hr_change=true", "include_last_updated_at=true");
    }

    @Test
    void derivesThePriceOf24HoursAgoFromThe24hChange() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);

        Map<String, ProviderQuote> quotes = keyless(http).fetchQuotes(assets("BTC", "ETH"));

        // now = before * (1 + change / 100)   =>   before = now / (1 + change / 100)
        assertThat(quotes.get("BTC").previousClose()).isCloseTo(47980.12 / (1 - 0.01234), within(1e-6)); // -1.234 %
        assertThat(quotes.get("ETH").previousClose()).isCloseTo(1470.95 / (1 + 0.03456), within(1e-8));  // +3.456 %
    }

    @Test
    void leavesThePreviousCloseEmptyWithoutA24hChange() throws ProviderException {
        // "solana" has no usd_24h_change in the fixture.
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);

        ProviderQuote sol = keyless(http).fetchQuotes(assets("SOL")).get("SOL");

        assertThat(sol.price()).isEqualTo(58.21);
        assertThat(sol.previousClose()).isNull();
    }

    @Test
    void usesTheCurrentTimeWhenLastUpdatedIsMissing() throws ProviderException {
        // "ripple" has no last_updated_at in the fixture.
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);

        ProviderQuote xrp = keyless(http).fetchQuotes(assets("XRP")).get("XRP");

        assertThat(xrp.time()).isEqualTo(clock.instant());
    }

    @Test
    void skipsCoinsThatAreMissingFromTheAnswer() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);

        // Dogecoin is not in the answer, and the euro has no CoinGecko id at all.
        Map<String, ProviderQuote> quotes = keyless(http).fetchQuotes(assets("BTC", "DOGE", "EUR"));

        assertThat(quotes).containsOnlyKeys("BTC");
        assertThat(url(http, 0)).contains("ids=bitcoin,dogecoin&");
    }

    @Test
    void makesNoRequestWithoutCoins() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher();

        assertThat(keyless(http).fetchQuotes(assets("EUR", "XAU"))).isEmpty();
        assertThat(http.requests()).isEmpty();
    }

    @Test
    void sendsTheDemoKeyInAHeader() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);
        CoinGeckoProvider provider = new CoinGeckoProvider(http, clock, "CG-demo-key-123");

        provider.fetchQuotes(assets("BTC"));

        assertThat(http.requestHeaders().getFirst()).containsEntry("x-cg-demo-api-key", "CG-demo-key-123");
        assertThat(url(http, 0)).startsWith("https://api.coingecko.com/api/v3/"); // same base URL as keyless
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void sendsNoKeyHeaderWithoutAKey(String demoApiKey) throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price", SIMPLE_PRICE);
        CoinGeckoProvider provider = new CoinGeckoProvider(http, clock, demoApiKey);

        provider.fetchQuotes(assets("BTC"));

        assertThat(http.requestHeaders().getFirst()).doesNotContainKey("x-cg-demo-api-key");
    }

    @Test
    void pausesAfterTooManyRequests() {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/simple/price",
                new HttpResponseData(429, "{\"status\":{\"error_code\":429}}", Optional.of("60")));
        CoinGeckoProvider provider = keyless(http);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("BTC")))
                .isInstanceOf(RateLimitedException.class);
        assertThat(provider.cooldownUntil()).contains(clock.instant().plusSeconds(60)); // honours Retry-After

        // During the pause the provider does not even try: the few free calls are precious.
        assertThatThrownBy(() -> provider.fetchQuotes(assets("BTC")))
                .isInstanceOf(RateLimitedException.class);
        assertThat(http.requests()).hasSize(1);
    }

    // ---------------------------------------------------------------- history

    @Test
    void readsTheMarketChart() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/market_chart", MARKET_CHART);

        PriceSeries series = keyless(http).fetchHistory(CATALOG.require("BTC"), HistoryRange.D1);

        assertThat(url(http, 0))
                .isEqualTo("https://api.coingecko.com/api/v3/coins/bitcoin/market_chart?vs_currency=usd&days=1");
        assertThat(series.asset()).isEqualTo("BTC");
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.source()).isEqualTo(CoinGeckoProvider.ID);
        assertThat(series.intraday()).isTrue();
        assertThat(series.points()).hasSize(6);
        assertThat(series.points().getFirst()).isEqualTo(new PricePoint(1797075300000L, 48105.33)); // 11:35 UTC
        assertThat(series.points().getLast()).isEqualTo(new PricePoint(1797076740000L, 47980.12));  // 11:59 UTC
    }

    @ParameterizedTest
    @CsvSource({
            "D1,  1,    true",
            "W1,  7,    true",
            "M1,  30,   true",
            "M3,  90,   false",
            "Y1,  365,  false",
            "Y5,  1825, false",
            "MAX, max,  false"})
    void asksForTheRightNumberOfDays(HistoryRange range, String days, boolean intraday) throws ProviderException {
        // Only the URL and the intraday flag matter here, not the content of the answer.
        FakeHttpFetcher http = new FakeHttpFetcher().on("/market_chart", MARKET_CHART);

        PriceSeries series = keyless(http).fetchHistory(CATALOG.require("ETH"), range);

        assertThat(url(http, 0)).endsWith("/coins/ethereum/market_chart?vs_currency=usd&days=" + days);
        assertThat(series.intraday()).isEqualTo(intraday);
    }

    @Test
    void offersHistoryOnlyForRangesTheFreePlanServes() {
        CoinGeckoProvider provider = keyless(new FakeHttpFetcher());
        Asset bitcoin = CATALOG.require("BTC");

        assertThat(provider.supportsHistory(bitcoin, HistoryRange.Y1)).isTrue();
        assertThat(provider.supportsHistory(bitcoin, HistoryRange.Y5)).isFalse();
        assertThat(provider.supportsHistory(bitcoin, HistoryRange.MAX)).isFalse();
        assertThat(provider.supportsHistory(CATALOG.require("EUR"), HistoryRange.M1)).isFalse();
    }

    @Test
    void reportsARefusedLongHistoryAsProviderException() {
        // Without a paid plan CoinGecko may refuse more than 365 days (the body shape is approximate).
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("days=1825", 401,
                "{\"error\":{\"status\":{\"error_message\":\"Your request exceeds the allowed time range.\"}}}");

        assertThatThrownBy(() -> keyless(http).fetchHistory(CATALOG.require("BTC"), HistoryRange.Y5))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.httpStatus()).isEqualTo(401))
                .hasMessageContaining("HTTP 401");
    }

    @Test
    void rejectsAnEmptyHistory() {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/market_chart", "{\"prices\": []}");

        assertThatThrownBy(() -> keyless(http).fetchHistory(CATALOG.require("BTC"), HistoryRange.W1))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("Empty price history");
    }

    @Test
    void anUnknownCoinOrAnEmptyHistoryIsNoFaultOfCoinGecko() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/coins/bitcoin/", "{\"prices\": []}")
                .onStatus("/coins/ethereum/", 404, "{\"error\": \"coin not found\"}");
        CoinGeckoProvider provider = keyless(http);

        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("BTC"), HistoryRange.W1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("Empty price history");
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("ETH"), HistoryRange.W1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("HTTP 404");
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.W1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No CoinGecko id for EUR");
    }

    @Test
    void aMarketChartInAnotherFormatIsAFaultOfCoinGecko() {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/market_chart", "{\"status\": \"maintenance\"}");

        assertThatThrownBy(() -> keyless(http).fetchHistory(CATALOG.require("BTC"), HistoryRange.W1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isTrue())
                .hasMessageContaining("no 'prices' array");
    }
}
