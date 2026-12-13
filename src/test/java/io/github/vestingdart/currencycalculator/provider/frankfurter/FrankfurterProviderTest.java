package io.github.vestingdart.currencycalculator.provider.frankfurter;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import io.github.vestingdart.currencycalculator.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Uses hand-built fixtures in the documented Frankfurter formats (see {@code fixtures/frankfurter/README.md}).
 * The clock stands at Saturday 2026-12-12 12:00 UTC, so the latest business day is Friday 2026-12-11.
 */
class FrankfurterProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final String V1_SERIES = Fixtures.read("frankfurter/v1-series-2026-12-02.json");
    private static final String V1_EUR_1M = Fixtures.read("frankfurter/v1-series-eur-1m.json");
    private static final String V2_RATES = Fixtures.read("frankfurter/v2-rates.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return Arrays.stream(codes).map(CATALOG::require).toList();
    }

    /** The URL of the n-th request (counting from 0) as text. */
    private static String url(FakeHttpFetcher http, int index) {
        return http.requests().get(index).toString();
    }

    /** Midnight UTC of a day in epoch milliseconds - the time of a daily price point. */
    private static long startOfDay(String date) {
        return LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    }

    // ---------------------------------------------------------------- quotes

    @Test
    void convertsTheLatestAndPreviousEcbRatesIntoDollarPrices() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v1/", V1_SERIES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "GBP", "JPY"));

        assertThat(quotes).containsOnlyKeys("EUR", "GBP", "JPY");
        ProviderQuote eur = quotes.get("EUR");
        assertThat(eur.price()).isCloseTo(1 / 0.9257, within(1e-12));          // Friday: ≈ 1.0803 USD per EUR
        assertThat(eur.previousClose()).isCloseTo(1 / 0.9268, within(1e-12));  // Thursday, the business day before
        assertThat(eur.currency()).isEqualTo("USD");
        assertThat(eur.freshness()).isEqualTo(Freshness.DAILY);
        assertThat(eur.time()).isEqualTo(Instant.parse("2026-12-11T00:00:00Z"));
        assertThat(eur.source()).isEqualTo(FrankfurterProvider.ID);
        assertThat(quotes.get("JPY").price()).isCloseTo(1 / 161.19, within(1e-12));

        // ONE v1 request for the last ten days; the open end ("..") means "until the latest day".
        assertThat(http.requests()).hasSize(1);
        assertThat(url(http, 0))
                .startsWith("https://api.frankfurter.dev/v1/2026-12-02..?")
                .contains("base=USD", "symbols=EUR,GBP,JPY");
    }

    @Test
    void asksV2ForCurrenciesTheEcbDoesNotPublish() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/v1/", V1_SERIES)
                .on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "AED"));

        assertThat(quotes).containsOnlyKeys("EUR", "AED");
        ProviderQuote aed = quotes.get("AED");
        assertThat(aed.price()).isCloseTo(1 / 3.6725, within(1e-12)); // the dirham is pegged to the dollar
        assertThat(aed.previousClose()).isCloseTo(1 / 3.6725, within(1e-12));
        assertThat(aed.time()).isEqualTo(Instant.parse("2026-12-11T00:00:00Z"));
        assertThat(aed.freshness()).isEqualTo(Freshness.DAILY);

        // AED is never sent to v1, and EUR (already delivered by v1) is not asked again.
        assertThat(http.requests()).hasSize(2);
        assertThat(url(http, 0)).contains("/v1/", "symbols=EUR").doesNotContain("AED");
        assertThat(url(http, 1))
                .startsWith("https://api.frankfurter.dev/v2/rates?")
                .contains("base=USD", "quotes=AED", "from=2026-12-02", "to=2026-12-12")
                .doesNotContain("EUR");
    }

    @Test
    void asksV2ForAnEcbCurrencyThatV1DidNotDeliver() throws ProviderException {
        // ISK is an ECB currency, but the v1 fixture has no ISK rates.
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/v1/", V1_SERIES)
                .on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "ISK"));

        assertThat(quotes).containsOnlyKeys("EUR", "ISK");
        assertThat(quotes.get("ISK").price()).isCloseTo(1 / 126.45, within(1e-12));
        assertThat(quotes.get("ISK").previousClose()).isCloseTo(1 / 126.38, within(1e-12));
        assertThat(url(http, 0)).contains("symbols=EUR,ISK");
        assertThat(url(http, 1)).contains("quotes=ISK").doesNotContain("EUR");
    }

    @Test
    void asksV2ForEverythingWhenV1Fails() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/v1/", 500, "Internal Server Error")
                .on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "AED"));

        assertThat(quotes).containsOnlyKeys("EUR", "AED");
        assertThat(quotes.get("EUR").price()).isCloseTo(1 / 0.9257, within(1e-12));
        assertThat(url(http, 1)).contains("/v2/rates?", "quotes=EUR,AED");
    }

    @Test
    void returnsWhatItHasWhenV2Fails() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/v1/", V1_SERIES)
                .onStatus("/v2/rates", 503, "Service Unavailable");
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "AED"));

        assertThat(quotes).containsOnlyKeys("EUR"); // AED is simply missing - the next provider may know it
    }

    @Test
    void failsWhenNeitherVersionAnswers() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/v1/", 500, "Internal Server Error")
                .onNetworkError("/v2/");
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR", "AED")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("[frankfurter]")
                .hasMessageContaining("HTTP 500")
                .satisfies(e -> assertThat(e.getSuppressed()).hasSize(1)); // the v2 network error
    }

    @Test
    void skipsIncompleteV2Rows() throws ProviderException {
        // The only SAR row in v2-rates.json has no rate (and another row has no currency at all).
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("SAR", "AED"));

        assertThat(quotes).containsOnlyKeys("AED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rates", "data"})
    void alsoAcceptsV2RowsInsideAnObject(String field) throws ProviderException {
        String wrapped = """
                {"%s": [{"date": "2026-12-11", "base": "USD", "quote": "TWD", "rate": 33.08}]}
                """.formatted(field);
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v2/rates", wrapped);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        ProviderQuote twd = provider.fetchQuotes(assets("TWD")).get("TWD");

        assertThat(twd.price()).isCloseTo(1 / 33.08, within(1e-12));
        assertThat(twd.previousClose()).isNull(); // only one day in the answer
    }

    @Test
    void rejectsV1RatesForAnotherBaseCurrency() {
        String euroBased = """
                {"amount": 1.0, "base": "EUR", "start_date": "2026-12-02", "end_date": "2026-12-11",
                 "rates": {"2026-12-11": {"GBP": 0.8349}}}
                """;
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v1/", euroBased); // v2 answers 404
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("GBP")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("rates for EUR");
    }

    @Test
    void handlesOnlyCurrenciesWithAFrankfurterSymbol() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v1/", V1_SERIES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        assertThat(provider.supportsQuotes(CATALOG.require("EUR"))).isTrue();
        assertThat(provider.supportsQuotes(CATALOG.require("XAU"))).isFalse(); // no "frankfurter" symbol
        assertThat(provider.supportsQuotes(CATALOG.require("USD"))).isFalse(); // the base currency itself
        assertThat(provider.fetchQuotes(assets("XAU", "BTC"))).isEmpty();
        assertThat(http.requests()).isEmpty(); // nothing to ask, so no request

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XAU", "USD", "BTC", "EUR"));

        assertThat(quotes).containsOnlyKeys("EUR");
        assertThat(url(http, 0)).endsWith("symbols=EUR");
    }

    // ---------------------------------------------------------------- history

    @Test
    void loadsOneMonthOfDailyRatesFromV1() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v1/", V1_EUR_1M);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.M1);

        // 1M reaches 31 days back from today, 2026-12-12.
        assertThat(http.requests()).hasSize(1);
        assertThat(url(http, 0))
                .startsWith("https://api.frankfurter.dev/v1/2026-11-11..2026-12-12?")
                .contains("base=USD", "symbols=EUR");
        assertThat(series.asset()).isEqualTo("EUR");
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.source()).isEqualTo(FrankfurterProvider.ID);
        assertThat(series.intraday()).isFalse();
        assertThat(series.points())
                .hasSize(23) // business days only
                .isSortedAccordingTo(Comparator.comparingLong(PricePoint::time));
        PricePoint first = series.points().getFirst();
        assertThat(first.time()).isEqualTo(startOfDay("2026-11-11"));
        assertThat(first.value()).isCloseTo(1 / 0.9342, within(1e-12)); // USD per EUR, not EUR per USD
        PricePoint last = series.points().getLast();
        assertThat(last.time()).isEqualTo(startOfDay("2026-12-11"));
        assertThat(last.value()).isCloseTo(1 / 0.9257, within(1e-12));
    }

    @Test
    void loadsTheHistoryOfOtherCurrenciesFromV2() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("AED"), HistoryRange.M1);

        assertThat(http.requests()).hasSize(1); // AED is never sent to v1
        assertThat(url(http, 0))
                .startsWith("https://api.frankfurter.dev/v2/rates?")
                .contains("base=USD", "quotes=AED", "from=2026-11-11", "to=2026-12-12");
        assertThat(series.points())
                .hasSize(3) // the fixture is shortened to three business days
                .allSatisfy(point -> assertThat(point.value()).isCloseTo(1 / 3.6725, within(1e-12)));
        assertThat(series.points().getLast().time()).isEqualTo(startOfDay("2026-12-11"));
    }

    @Test
    void fallsBackToV2WhenTheV1HistoryFails() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/v1/", 500, "Internal Server Error")
                .on("/v2/rates", V2_RATES);
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.M1);

        assertThat(series.points()).hasSize(3);
        assertThat(series.points().getLast().value()).isCloseTo(1 / 0.9257, within(1e-12));
        assertThat(url(http, 1)).contains("/v2/rates?", "quotes=EUR", "from=2026-11-11", "to=2026-12-12");
    }

    @Test
    void historyFailsWhenNoVersionHasRates() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/v1/", 500, "Internal Server Error")
                .on("/v2/rates", "[]");
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.M1))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("No EUR rates")
                .satisfies(e -> assertThat(e.getSuppressed()[0]).hasMessageContaining("HTTP 500")); // the v1 error
    }

    @Test
    void aMissingHistoryIsNoFaultOfFrankfurter() {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v2/rates", "[]");
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        // There is no 1-day chart at all, and v2 has no dirham rates for the month.
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.D1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse());
        assertThatThrownBy(() -> provider.fetchHistory(CATALOG.require("AED"), HistoryRange.M1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No AED rates");

        // A broken API, on the other hand, is a fault of Frankfurter.
        FakeHttpFetcher broken = new FakeHttpFetcher().onStatus("/v2/rates", 502, "Bad Gateway");
        assertThatThrownBy(() -> new FrankfurterProvider(broken, clock).fetchHistory(CATALOG.require("AED"), HistoryRange.M1))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isTrue());
    }

    @Test
    void hasNoOneDayHistory() {
        FakeHttpFetcher http = new FakeHttpFetcher();
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);
        Asset eur = CATALOG.require("EUR");

        assertThat(provider.supportsHistory(eur, HistoryRange.D1)).isFalse(); // one rate per day: no 1-day chart
        for (HistoryRange range : EnumSet.range(HistoryRange.W1, HistoryRange.MAX)) {
            assertThat(provider.supportsHistory(eur, range)).as(range.label()).isTrue();
        }
        assertThat(provider.supportsHistory(CATALOG.require("BTC"), HistoryRange.M1)).isFalse();
        assertThatThrownBy(() -> provider.fetchHistory(eur, HistoryRange.D1))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("1D");
        assertThat(http.requests()).isEmpty();
    }

    @Test
    void thinsTheMaxHistoryToAtMost1500Points() throws ProviderException {
        // A v1 answer with every weekday since the euro started: 7,290 days.
        ObjectNode days = Json.MAPPER.createObjectNode();
        for (LocalDate day = LocalDate.of(1999, 1, 4); !day.isAfter(LocalDate.of(2026, 12, 11)); day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days.putObject(day.toString()).put("EUR", 0.9);
            }
        }
        ObjectNode answer = Json.MAPPER.createObjectNode().put("amount", 1.0).put("base", "USD");
        answer.set("rates", days);
        FakeHttpFetcher http = new FakeHttpFetcher().on("/v1/", Json.write(answer));
        FrankfurterProvider provider = new FrankfurterProvider(http, clock);

        PriceSeries series = provider.fetchHistory(CATALOG.require("EUR"), HistoryRange.MAX);

        assertThat(url(http, 0)).contains("/v1/1999-01-04..2026-12-12?"); // MAX starts with the euro
        assertThat(series.points()).hasSizeBetween(1000, 1500);
        assertThat(series.points().getFirst().time()).isEqualTo(startOfDay("1999-01-04"));
        assertThat(series.points().getLast().time()).isEqualTo(startOfDay("2026-12-11")); // the newest rate stays
    }
}
