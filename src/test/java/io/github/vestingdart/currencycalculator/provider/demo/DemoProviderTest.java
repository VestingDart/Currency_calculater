package io.github.vestingdart.currencycalculator.provider.demo;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import io.github.vestingdart.currencycalculator.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.withinPercentage;

/**
 * The simulated prices of the {@code --demo} mode. They are a pure function of time, so a test can
 * compute them for any moment; at 2026-12-12 00:00 UTC they equal the anchors in demo-prices.json.
 */
class DemoProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final Instant ANCHOR = Instant.parse("2026-12-12T00:00:00Z");
    private static final Instant NOON = Instant.parse("2026-12-12T12:00:00Z");

    private final MutableClock clock = new MutableClock(NOON);
    private final DemoProvider demo = new DemoProvider(clock);

    private static Asset asset(String code) {
        return CATALOG.require(code);
    }

    /** The anchors of {@code catalog/demo-prices.json}: US dollars per unit at {@link #ANCHOR}. */
    private static Map<String, Double> anchors() throws IOException {
        try (InputStream in = DemoProviderTest.class.getResourceAsStream("/catalog/demo-prices.json")) {
            assertThat(in).isNotNull();
            JsonNode usd = Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).path("usd");
            Map<String, Double> anchors = new TreeMap<>();
            usd.properties().forEach(entry -> anchors.put(entry.getKey(), entry.getValue().asDouble()));
            return anchors;
        }
    }

    // ---------------------------------------------------------------- prices

    @Test
    void everyPriceEqualsItsAnchorAtTheAnchorTime() throws IOException {
        Map<String, Double> anchors = anchors();

        assertThat(anchors).hasSize(CATALOG.size() - 1); // every asset except the dollar itself
        anchors.forEach((code, usd) ->
                assertThat(demo.price(asset(code), ANCHOR)).as(code).isCloseTo(usd, withinPercentage(1e-9)));
    }

    @Test
    void anAssetWithoutAnAnchorStartsAt100() {
        DemoProvider withoutAnchors = new DemoProvider(clock, Map.of());

        assertThat(withoutAnchors.price(asset("XAU"), ANCHOR)).isCloseTo(100.0, within(1e-9));
    }

    @Test
    void pricesMoveButStayPlausible() {
        double atAnchor = demo.price(asset("XAU"), ANCHOR);
        double twelveHoursLater = demo.price(asset("XAU"), NOON);

        assertThat(twelveHoursLater).isNotEqualTo(atAnchor).isCloseTo(atAnchor, withinPercentage(10));
    }

    @Test
    void theSameMomentAlwaysGivesTheSamePrices() {
        DemoProvider another = new DemoProvider(new MutableClock(NOON));

        for (String code : List.of("EUR", "XAU", "BTC", "DAX", "BRENT")) {
            assertThat(another.price(asset(code), NOON)).as(code).isEqualTo(demo.price(asset(code), NOON));
        }
        assertThat(another.fetchQuotes(List.of(asset("XAU")))).isEqualTo(demo.fetchQuotes(List.of(asset("XAU"))));
        assertThat(another.fetchHistory(asset("BTC"), HistoryRange.M1))
                .isEqualTo(demo.fetchHistory(asset("BTC"), HistoryRange.M1));
    }

    @Test
    void peggedCurrenciesMoveLessThanBitcoin() {
        clock.set(ANCHOR);

        assertThat(yearlyRange("HKD")).isLessThan(yearlyRange("EUR")).isLessThan(yearlyRange("BTC"));
    }

    /** Highest divided by lowest price of the last year. */
    private double yearlyRange(String code) {
        List<PricePoint> points = demo.fetchHistory(asset(code), HistoryRange.Y1).points();
        double max = points.stream().mapToDouble(PricePoint::value).max().orElseThrow();
        double min = points.stream().mapToDouble(PricePoint::value).min().orElseThrow();
        return max / min;
    }

    // ---------------------------------------------------------------- quotes

    @Test
    void quotesAreSimulatedDollarPricesWithA24HourSparkline() {
        ProviderQuote gold = demo.fetchQuotes(List.of(asset("XAU"))).get("XAU");

        assertThat(gold.asset()).isEqualTo("XAU");
        assertThat(gold.price()).isEqualTo(demo.price(asset("XAU"), NOON));
        assertThat(gold.currency()).isEqualTo("USD");
        assertThat(gold.time()).isEqualTo(NOON);
        assertThat(gold.source()).isEqualTo(DemoProvider.ID).isEqualTo("demo");
        assertThat(gold.freshness()).isEqualTo(Freshness.SIMULATED);
        // the last 24 hours in steps of 15 minutes, ending with the current price
        assertThat(gold.intraday()).hasSize(96);
        assertThat(gold.intraday().getFirst().time())
                .isEqualTo(NOON.minus(Duration.ofHours(23).plusMinutes(45)).toEpochMilli());
        assertThat(gold.intraday().getLast()).isEqualTo(new PricePoint(NOON.toEpochMilli(), gold.price()));
    }

    @Test
    void thePreviousCloseIsThePriceAtMidnightUtc() {
        clock.set(Instant.parse("2026-12-13T05:00:00Z"));

        ProviderQuote gold = demo.fetchQuotes(List.of(asset("XAU"))).get("XAU");

        assertThat(gold.previousClose()).isEqualTo(demo.price(asset("XAU"), Instant.parse("2026-12-13T00:00:00Z")));
        assertThat(gold.price()).isEqualTo(demo.price(asset("XAU"), clock.instant()));
    }

    @Test
    void atTheAnchorTimeTheDailyChangeIsZero() {
        clock.set(ANCHOR);

        ProviderQuote euro = demo.fetchQuotes(List.of(asset("EUR"))).get("EUR");

        assertThat(euro.price()).isEqualTo(euro.previousClose()).isCloseTo(1.078643, within(1e-9));
    }

    @Test
    void indicesAreQuotedInTheirOwnCurrency() {
        clock.set(ANCHOR);

        Map<String, ProviderQuote> quotes = demo.fetchQuotes(List.of(asset("DAX"), asset("N225"), asset("SPX")));

        // like on real exchanges: the DAX in euros, the Nikkei in yen, the S&P 500 in dollars
        assertThat(quotes.get("DAX").currency()).isEqualTo("EUR");
        assertThat(quotes.get("DAX").price()).isCloseTo(24_480.00, within(0.01));
        assertThat(quotes.get("N225").currency()).isEqualTo("JPY");
        assertThat(quotes.get("N225").price()).isCloseTo(50_120.00, within(0.01));
        assertThat(quotes.get("SPX").currency()).isEqualTo("USD");
        assertThat(quotes.get("SPX").price()).isCloseTo(6_890.00, within(0.01));

        PriceSeries dax = demo.fetchHistory(asset("DAX"), HistoryRange.D1);
        assertThat(dax.currency()).isEqualTo("EUR");
        assertThat(dax.points().getLast().value()).isEqualTo(quotes.get("DAX").price());
    }

    @Test
    void anIndexIsInDollarsIfItsCurrencyHasNoPrice() {
        clock.set(ANCHOR);
        DemoProvider withoutEuro = new DemoProvider(clock, Map.of("DAX", 26_405.18));

        ProviderQuote dax = withoutEuro.fetchQuotes(List.of(asset("DAX"))).get("DAX");

        assertThat(dax.currency()).isEqualTo("USD");
        assertThat(dax.price()).isCloseTo(26_405.18, within(1e-6));
    }

    @Test
    void theDollarIsTheBaseOfAllPricesNotAnAsset() {
        Asset usd = asset("USD");

        assertThat(demo.supportsQuotes(usd)).isFalse();
        assertThat(demo.supportsHistory(usd, HistoryRange.D1)).isFalse();
        assertThat(demo.fetchQuotes(List.of(usd, asset("EUR")))).containsOnlyKeys("EUR");
        assertThat(CATALOG.all()).filteredOn(asset -> !asset.isUsd()).allMatch(demo::supportsQuotes);
    }

    @Test
    void namesItselfAsDemoData() {
        assertThat(demo.id()).isEqualTo("demo");
        assertThat(demo.displayName()).isEqualTo("Demo data (simulated)");
    }

    // ---------------------------------------------------------------- history

    @ParameterizedTest
    @CsvSource({
            // range, step between points, time span, number of points at noon
            "D1,  PT5M,  P1D,    288",
            "W1,  PT30M, P7D,    336",
            "M1,  PT1H,  P31D,   744",
            "M3,  P1D,   P92D,   93",
            "Y1,  P1D,   P366D,  367",
            "Y5,  P7D,   P1830D, 263",
            "MAX, P30D,  P7300D, 245"}) // MAX: 20 years, not the 60 years of HistoryRange.MAX
    void historyHasOnePointPerStepAndEndsNow(HistoryRange range, Duration step, Duration span, int count) {
        PriceSeries series = demo.fetchHistory(asset("XAU"), range);
        List<PricePoint> points = series.points();
        long now = NOON.toEpochMilli();

        assertThat(series.asset()).isEqualTo("XAU");
        assertThat(series.currency()).isEqualTo("USD");
        assertThat(series.source()).isEqualTo("demo");
        assertThat(series.intraday()).isEqualTo(range.intraday());
        assertThat(points).hasSize(count);
        assertThat(points.getFirst().time())
                .isGreaterThan(now - span.toMillis())
                .isLessThanOrEqualTo(now - span.toMillis() + step.toMillis());
        for (int i = 1; i < points.size() - 1; i++) {
            assertThat(points.get(i).time() - points.get(i - 1).time()).isEqualTo(step.toMillis());
        }
        assertThat(points.getLast()).isEqualTo(new PricePoint(now, demo.price(asset("XAU"), NOON)));
    }
}
