package io.github.vestingdart.currencycalculator.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.market.ProviderChains;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static io.github.vestingdart.currencycalculator.server.TestServer.CATALOG;
import static io.github.vestingdart.currencycalculator.server.TestServer.NOON;
import static io.github.vestingdart.currencycalculator.server.TestServer.element;
import static io.github.vestingdart.currencycalculator.server.TestServer.fieldNames;
import static io.github.vestingdart.currencycalculator.server.TestServer.header;
import static io.github.vestingdart.currencycalculator.server.TestServer.json;
import static io.github.vestingdart.currencycalculator.server.TestServer.strings;
import static io.github.vestingdart.currencycalculator.server.TestServer.texts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.withinPercentage;

/**
 * The JSON API of {@code docs/API.md}, called over real HTTP on 127.0.0.1. The prices come from the
 * {@link DemoProvider}, whose clock stands still at Saturday 2026-12-12 12:00 UTC - so every
 * expected value can be worked out with {@link DemoProvider#price}.
 */
class ApiHandlerTest {

    /** The previous close of the demo prices: the start of the UTC day. */
    private static final Instant DAY_START = Instant.parse("2026-12-12T00:00:00Z");

    private TestServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = TestServer.start();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    /** The simulated price of one unit of an asset in USD, now. */
    private double usd(String code) {
        return usd(code, NOON);
    }

    private double usd(String code, Instant time) {
        return server.demo.price(CATALOG.require(code), time);
    }

    // ---------------------------------------------------------------- /api/meta

    @Test
    void metaDescribesTheAppAndItsAssets() {
        HttpResponse<String> response = server.get("/api/meta");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(header(response, "Content-Type")).isEqualTo("application/json; charset=utf-8");
        assertThat(header(response, "Cache-Control")).isEqualTo("no-store");
        JsonNode meta = json(response);
        assertThat(fieldNames(meta)).containsExactly("app", "categories", "assets", "providers", "massUnits", "defaults");
        assertThat(meta.path("app").path("name").asText()).isEqualTo("Currency Calculator");
        assertThat(meta.path("app").path("version").asText()).isEqualTo("test");
        assertThat(meta.path("app").path("mode").asText()).isEqualTo("demo");
        assertThat(texts(meta.path("categories"), "id"))
                .containsExactly("FIAT", "METAL", "ENERGY", "AGRICULTURE", "INDEX", "CRYPTO");
        assertThat(element(meta.path("categories"), "id", "FIAT").path("label").asText()).isEqualTo("Currencies");

        JsonNode assets = meta.path("assets");
        assertThat(texts(assets, "code")).isEqualTo(CATALOG.all().stream().map(Asset::code).toList());
        JsonNode euro = element(assets, "code", "EUR");
        assertThat(fieldNames(euro)).containsExactly("code", "name", "names", "category", "unit", "gramsPerUnit",
                "symbol", "icon", "aliases", "priceCurrency", "sources");
        assertThat(euro.path("name").asText()).isEqualTo("Euro");
        assertThat(euro.path("category").asText()).isEqualTo("FIAT");
        assertThat(euro.path("unit").isNull()).isTrue();
        assertThat(euro.path("gramsPerUnit").isNull()).isTrue();
        assertThat(euro.path("symbol").asText()).isEqualTo("€");
        assertThat(euro.path("icon").asText()).isEqualTo("flag:eu");
        assertThat(strings(euro.path("aliases"))).containsExactly("EURO");
        assertThat(euro.path("priceCurrency").asText()).isEqualTo("USD");
        assertThat(strings(euro.path("sources"))).containsExactly("demo"); // the only source in demo mode

        JsonNode gold = element(assets, "code", "XAU");
        assertThat(gold.path("unit").asText()).isEqualTo("troy oz");
        assertThat(gold.path("gramsPerUnit").asDouble()).isEqualTo(31.1034768);
        assertThat(gold.path("names").path("de").asText()).isEqualTo("Gold");
        // stock indices are quoted in the exchange's currency
        assertThat(element(assets, "code", "DAX").path("priceCurrency").asText()).isEqualTo("EUR");
        assertThat(element(assets, "code", "N225").path("priceCurrency").asText()).isEqualTo("JPY");
        assertThat(element(assets, "code", "SPX").path("priceCurrency").asText()).isEqualTo("USD");

        JsonNode demo = meta.path("providers").get(0);
        assertThat(meta.path("providers").size()).isEqualTo(1);
        assertThat(demo.path("id").asText()).isEqualTo("demo");
        assertThat(demo.path("name").asText()).isEqualTo("Demo data (simulated)");
        assertThat(demo.path("website").asText()).startsWith("https://");

        assertThat(texts(meta.path("massUnits"), "id")).containsExactly("oz", "g", "kg", "lb", "t");
        JsonNode ounce = element(meta.path("massUnits"), "id", "oz");
        assertThat(ounce.path("label").asText()).isEqualTo("troy oz");
        assertThat(ounce.path("grams").asDouble()).isEqualTo(31.1034768);
    }

    @Test
    void metaDefaultsFollowTheHomeCurrency() throws IOException {
        JsonNode defaults = json(server.get("/api/meta")).path("defaults");
        assertThat(fieldNames(defaults)).containsExactly("base", "quote", "home", "range", "watchlist");
        assertThat(defaults.path("base").asText()).isEqualTo("XAU");
        assertThat(defaults.path("quote").asText()).isEqualTo("EUR");
        assertThat(defaults.path("home").asText()).isEqualTo("EUR");
        assertThat(defaults.path("range").asText()).isEqualTo("1M");
        assertThat(strings(defaults.path("watchlist")))
                .containsExactly("EUR/USD", "XAU/EUR", "BTC/EUR", "XAG/EUR", "BRENT/USD", "USD/JPY");

        try (TestServer swiss = TestServer.start(ProviderChains.only(DemoProvider.ID), "CHF")) {
            JsonNode swissDefaults = json(swiss.get("/api/meta")).path("defaults");
            assertThat(swissDefaults.path("quote").asText()).isEqualTo("CHF");
            assertThat(swissDefaults.path("home").asText()).isEqualTo("CHF");
            assertThat(strings(swissDefaults.path("watchlist")))
                    .containsExactly("USD/CHF", "XAU/CHF", "BTC/CHF", "XAG/CHF", "BRENT/USD", "USD/JPY");
        }
    }

    @Test
    void metaDefaultsNeverPairAnAssetWithItself() throws IOException {
        // "--in" only takes currencies now, but the defaults must not break if gold is the home asset
        try (TestServer goldHome = TestServer.start(ProviderChains.only(DemoProvider.ID), "XAU")) {
            JsonNode defaults = json(goldHome.get("/api/meta")).path("defaults");

            assertThat(defaults.path("base").asText()).isEqualTo("XAU");
            assertThat(defaults.path("quote").asText()).isEqualTo("USD");
            assertThat(strings(defaults.path("watchlist"))).isNotEmpty().allSatisfy(pair -> {
                String[] codes = pair.split("/");
                assertThat(codes[0]).as(pair).isNotEqualTo(codes[1]);
            });
            // and the default chart can be drawn
            String chart = "/api/history?base=" + defaults.path("base").asText()
                    + "&quote=" + defaults.path("quote").asText() + "&range=" + defaults.path("range").asText();
            assertThat(goldHome.get(chart).statusCode()).isEqualTo(200);
        }
    }

    // ---------------------------------------------------------------- /api/quotes

    @Test
    void quotesListTheLoadedPricesAndWhatIsStillMissing() {
        JsonNode before = json(server.get("/api/quotes"));
        assertThat(fieldNames(before)).containsExactly("time", "quotes", "missing");
        assertThat(before.path("time").asLong()).isEqualTo(NOON.toEpochMilli());
        // nothing was loaded yet - only the US dollar, which is always 1
        assertThat(fieldNames(before.path("quotes"))).containsExactly("USD");
        assertThat(before.path("quotes").path("USD").path("usd").asDouble()).isEqualTo(1.0);
        assertThat(before.path("quotes").path("USD").path("source").asText()).isEqualTo("fixed");
        assertThat(strings(before.path("missing"))).hasSize(CATALOG.size() - 1)
                .contains("EUR", "XAU", "BTC").doesNotContain("USD");

        server.get("/api/rate?base=XAU&quote=EUR"); // loads both prices

        JsonNode after = json(server.get("/api/quotes"));
        assertThat(fieldNames(after.path("quotes"))).containsExactly("USD", "EUR", "XAU"); // catalog order
        assertThat(strings(after.path("missing"))).hasSize(CATALOG.size() - 3).doesNotContain("EUR", "XAU");

        JsonNode gold = after.path("quotes").path("XAU");
        assertThat(fieldNames(gold))
                .containsExactly("usd", "prev", "changePct", "time", "source", "freshness", "updated", "spark");
        assertThat(gold.path("usd").asDouble()).isEqualTo(usd("XAU"));
        assertThat(gold.path("prev").asDouble()).isEqualTo(usd("XAU", DAY_START));
        assertThat(gold.path("changePct").asDouble())
                .isCloseTo((usd("XAU") / usd("XAU", DAY_START) - 1) * 100, within(1e-9));
        assertThat(gold.path("time").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(gold.path("updated").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(gold.path("source").asText()).isEqualTo("demo");
        assertThat(gold.path("freshness").asText()).isEqualTo("SIMULATED");

        JsonNode spark = gold.path("spark");
        assertThat(spark.size()).isEqualTo(24 * 4); // every 15 minutes of the last day
        spark.forEach(value -> assertThat(new BigDecimal(value.asText()).precision())
                .as("significant digits of %s", value).isLessThanOrEqualTo(6));
        assertThat(spark.get(spark.size() - 1).asDouble()).isCloseTo(usd("XAU"), withinPercentage(0.001));
    }

    // ---------------------------------------------------------------- /api/rate

    @Test
    void rateIsThePriceOfTheBaseInTheQuoteCurrency() {
        HttpResponse<String> response = server.get("/api/rate?base=XAU&quote=EUR");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode rate = json(response);
        assertThat(fieldNames(rate))
                .containsExactly("base", "quote", "rate", "previous", "changePct", "time", "freshness", "sources");
        assertThat(rate.path("base").asText()).isEqualTo("XAU");
        assertThat(rate.path("quote").asText()).isEqualTo("EUR");
        // Every price is a USD price: gold in euros = usd(XAU) / usd(EUR), about 3,457 EUR per ounce.
        assertThat(rate.path("rate").asDouble())
                .isCloseTo(usd("XAU") / usd("EUR"), withinPercentage(1e-9))
                .isBetween(3_000.0, 4_000.0);
        assertThat(rate.path("previous").asDouble())
                .isCloseTo(usd("XAU", DAY_START) / usd("EUR", DAY_START), withinPercentage(1e-9));
        assertThat(rate.path("changePct").asDouble()).isCloseTo(
                (rate.path("rate").asDouble() / rate.path("previous").asDouble() - 1) * 100, within(1e-9));
        assertThat(rate.path("time").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(rate.path("freshness").asText()).isEqualTo("SIMULATED");
        assertThat(strings(rate.path("sources"))).containsExactly("demo", "demo");
    }

    @Test
    void rateAcceptsAliasesSymbolsAndAnyCase() {
        JsonNode goldInEuro = json(server.get("/api/rate?base=gold&quote=%E2%82%AC")); // €
        assertThat(goldInEuro.path("base").asText()).isEqualTo("XAU");
        assertThat(goldInEuro.path("quote").asText()).isEqualTo("EUR");

        JsonNode bitcoin = json(server.get("/api/rate?base=btc&quote=usd"));
        assertThat(bitcoin.path("base").asText()).isEqualTo("BTC");
        assertThat(bitcoin.path("rate").asDouble()).isEqualTo(usd("BTC"));
        assertThat(strings(bitcoin.path("sources"))).containsExactly("demo", "fixed");
    }

    @Test
    void stockIndicesArePricedInTheirOwnCurrency() {
        // The demo quotes the DAX in euros, like the exchange does: its USD price divided by the
        // fixed euro rate of the anchor day.
        double euroAtAnchor = usd("EUR", DAY_START);

        JsonNode dax = json(server.get("/api/rate?base=DAX&quote=EUR"));

        assertThat(dax.path("rate").asDouble()).isCloseTo(usd("DAX") / euroAtAnchor, withinPercentage(1e-9));
        assertThat(dax.path("previous").asDouble())
                .isCloseTo(usd("DAX", DAY_START) / euroAtAnchor, withinPercentage(1e-9));
    }

    // ---------------------------------------------------------------- /api/convert

    @Test
    void convertMultipliesTheAmountWithTheRate() {
        HttpResponse<String> response = server.get("/api/convert?amount=100&from=EUR&to=USD");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode conversion = json(response);
        assertThat(fieldNames(conversion)).containsExactly("amount", "from", "fromUnit", "to", "toUnit", "result",
                "rate", "time", "freshness", "sources");
        assertThat(conversion.path("amount").asDouble()).isEqualTo(100.0);
        assertThat(conversion.path("from").asText()).isEqualTo("EUR");
        assertThat(conversion.path("fromUnit").isNull()).isTrue();
        assertThat(conversion.path("to").asText()).isEqualTo("USD");
        assertThat(conversion.path("toUnit").isNull()).isTrue();
        assertThat(conversion.path("rate").asDouble()).isCloseTo(usd("EUR"), withinPercentage(1e-9));
        assertThat(conversion.path("result").asDouble()).isCloseTo(100 * usd("EUR"), withinPercentage(1e-9));
        assertThat(conversion.path("time").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(conversion.path("freshness").asText()).isEqualTo("SIMULATED");
    }

    @Test
    void convertWithoutAnAmountConvertsOneUnit() {
        JsonNode conversion = json(server.get("/api/convert?from=XAU&to=USD"));

        assertThat(conversion.path("amount").asDouble()).isEqualTo(1.0);
        assertThat(conversion.path("result").asDouble()).isCloseTo(usd("XAU"), withinPercentage(1e-9));
    }

    @ParameterizedTest
    @CsvSource({
            "'1,5',        1.5",
            "1.5,          1.5",
            "'2,500',      2500",
            "'1.234,56',   1234.56",
            "'1,234.56',   1234.56",
            "1.000.000,    1000000",
            "1+000,        1000",
            "0,            0"})
    void convertReadsAmountsTheWayPeopleTypeThem(String typed, double expected) {
        JsonNode conversion = json(server.get("/api/convert?amount=" + typed + "&from=EUR&to=USD"));

        assertThat(conversion.path("amount").asDouble()).isEqualTo(expected);
        assertThat(conversion.path("result").asDouble()).isCloseTo(expected * usd("EUR"), within(1e-6));
    }

    @Test
    void convertWeighsMetalsInAnyMassUnit() {
        JsonNode silver = json(server.get("/api/convert?amount=250&from=XAG&fromUnit=g&to=CHF"));

        assertThat(silver.path("fromUnit").asText()).isEqualTo("g");
        double perGram = usd("XAG") / usd("CHF") / 31.1034768; // the price is per troy ounce
        assertThat(silver.path("rate").asDouble()).isCloseTo(perGram, withinPercentage(1e-9));
        assertThat(silver.path("result").asDouble()).isCloseTo(250 * perGram, withinPercentage(1e-9));

        JsonNode goldInSilver = json(server.get("/api/convert?amount=1&from=XAU&fromUnit=kg&to=XAG&toUnit=oz"));
        assertThat(goldInSilver.path("toUnit").asText()).isEqualTo("oz");
        double ouncesPerKilo = 1000 / 31.1034768;
        assertThat(goldInSilver.path("result").asDouble())
                .isCloseTo(ouncesPerKilo * usd("XAU") / usd("XAG"), withinPercentage(1e-9));
    }

    @Test
    void convertRejectsInvalidInput() {
        assertError(server.get("/api/convert?amount=abc&from=EUR&to=USD"), 400,
                "'abc' is not a valid amount (a number between 0 and 1e15)");
        assertError(server.get("/api/convert?amount=-5&from=EUR&to=USD"), 400,
                "'-5' is not a valid amount (a number between 0 and 1e15)");
        assertError(server.get("/api/convert?amount=2000000000000000&from=EUR&to=USD"), 400,
                "'2000000000000000' is not a valid amount (a number between 0 and 1e15)");
        assertError(server.get("/api/convert?amount=1&from=XAU&fromUnit=stone&to=EUR"), 400,
                "Unknown unit 'stone' - use oz, g, kg, lb or t");
        assertError(server.get("/api/convert?amount=1&to=USD"), 400, "Missing query parameter 'from'");
        assertError(server.get("/api/convert?amount=1&from=FOO&to=USD"), 404,
                "Unknown asset 'FOO'. Use the 'list' command to see all supported codes.");

        HttpResponse<String> euroInGrams = server.get("/api/convert?amount=1&from=EUR&fromUnit=g&to=USD");
        assertThat(euroInGrams.statusCode()).isEqualTo(400);
        assertThat(json(euroInGrams).path("error").asText()).contains("EUR", "'g'");
    }

    // ---------------------------------------------------------------- /api/history

    @Test
    void historyIsTheRatioOfBothUsdSeries() {
        HttpResponse<String> response = server.get("/api/history?base=XAU&quote=EUR&range=1W");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode history = json(response);
        assertThat(fieldNames(history)).containsExactly("base", "quote", "range", "intraday", "points", "sources",
                "first", "last", "high", "low", "changePct");
        assertThat(history.path("base").asText()).isEqualTo("XAU");
        assertThat(history.path("quote").asText()).isEqualTo("EUR");
        assertThat(history.path("range").asText()).isEqualTo("1W");
        assertThat(history.path("intraday").asBoolean()).isTrue();
        assertThat(strings(history.path("sources"))).containsExactly("demo", "demo");

        JsonNode points = history.path("points");
        assertThat(points.size()).isEqualTo(7 * 48); // one point every 30 minutes
        JsonNode firstPoint = points.get(0);
        JsonNode lastPoint = points.get(points.size() - 1);
        assertThat(lastPoint.get(0).isIntegralNumber()).as("time in epoch milliseconds").isTrue();
        assertThat(lastPoint.get(0).asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(lastPoint.get(1).asDouble()).isCloseTo(usd("XAU") / usd("EUR"), withinPercentage(1e-9));
        Instant firstTime = Instant.ofEpochMilli(firstPoint.get(0).asLong());
        assertThat(firstTime).isEqualTo(NOON.minus(Duration.ofDays(7)).plus(Duration.ofMinutes(30)));
        assertThat(firstPoint.get(1).asDouble())
                .isCloseTo(usd("XAU", firstTime) / usd("EUR", firstTime), withinPercentage(1e-9));

        List<Long> times = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        points.forEach(point -> {
            times.add(point.get(0).asLong());
            values.add(point.get(1).asDouble());
        });
        assertThat(times).isSorted().doesNotHaveDuplicates();
        assertThat(history.path("first").asDouble()).isEqualTo(values.getFirst());
        assertThat(history.path("last").asDouble()).isEqualTo(values.getLast());
        assertThat(history.path("high").asDouble()).isEqualTo(Collections.max(values));
        assertThat(history.path("low").asDouble()).isEqualTo(Collections.min(values));
        assertThat(history.path("changePct").asDouble())
                .isCloseTo((values.getLast() / values.getFirst() - 1) * 100, within(1e-9));
    }

    @ParameterizedTest
    @CsvSource({
            "1D,  1D,  true",
            "1w,  1W,  true",
            "1M,  1M,  true",
            "3M,  3M,  false",
            "1y,  1Y,  false",
            "5Y,  5Y,  false",
            "max, MAX, false"})
    void historyOffersEveryRange(String requested, String label, boolean intraday) {
        HttpResponse<String> response = server.get("/api/history?base=BTC&quote=USD&range=" + requested);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode history = json(response);
        assertThat(history.path("range").asText()).isEqualTo(label);
        assertThat(history.path("intraday").asBoolean()).isEqualTo(intraday);
        assertThat(history.path("points").size()).isBetween(2, 1500);
        JsonNode last = history.path("points").get(history.path("points").size() - 1);
        assertThat(last.get(0).asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(last.get(1).asDouble()).isCloseTo(usd("BTC"), withinPercentage(1e-9));
    }

    @Test
    void historyShowsOneMonthByDefault() {
        assertThat(json(server.get("/api/history?base=XAU&quote=USD")).path("range").asText()).isEqualTo("1M");
    }

    @Test
    void historyOfAStockIndexIsInItsOwnCurrency() {
        JsonNode dax = json(server.get("/api/history?base=DAX&quote=EUR&range=1M"));

        assertThat(dax.path("last").asDouble()).isCloseTo(usd("DAX") / usd("EUR", DAY_START), withinPercentage(1e-6));
    }

    @Test
    void historyRejectsInvalidInput() {
        assertError(server.get("/api/history?base=XAU&quote=EUR&range=2Y"), 400,
                "Unknown range '2Y' - use 1D, 1W, 1M, 3M, 1Y, 5Y or MAX");
        assertError(server.get("/api/history?base=XAU&quote=gold"), 400, "Base and quote are the same asset: XAU");
        assertError(server.get("/api/history?base=XAU"), 400, "Missing query parameter 'quote'");
        assertError(server.get("/api/history?base=NOPE&quote=EUR"), 404,
                "Unknown asset 'NOPE'. Use the 'list' command to see all supported codes.");
    }

    // ---------------------------------------------------------------- /api/status

    @Test
    void statusDescribesTheProvidersAndHowManyAssetsHavePrices() {
        JsonNode before = json(server.get("/api/status"));

        assertThat(fieldNames(before))
                .containsExactly("mode", "version", "started", "now", "refresh", "providers", "assets");
        assertThat(before.path("mode").asText()).isEqualTo("demo");
        assertThat(before.path("version").asText()).isEqualTo("test");
        assertThat(before.path("started").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(before.path("now").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(before.path("refresh").path("hotSeconds").asLong()).isEqualTo(20);
        assertThat(before.path("refresh").path("coldSeconds").asLong()).isEqualTo(300);
        JsonNode demo = before.path("providers").get(0);
        assertThat(fieldNames(demo)).containsExactly("id", "name", "website", "state", "lastSuccess", "lastError",
                "lastErrorAt", "successCount", "errorCount", "cooldownUntil");
        assertThat(demo.path("id").asText()).isEqualTo("demo");
        assertThat(demo.path("state").asText()).isEqualTo("idle"); // not used yet
        assertThat(demo.path("lastSuccess").isNull()).isTrue();
        assertThat(demo.path("successCount").asLong()).isZero();
        assertThat(before.path("assets").path("total").asInt()).isEqualTo(CATALOG.size());
        assertThat(before.path("assets").path("priced").asInt()).isEqualTo(1); // the US dollar
        assertThat(strings(before.path("assets").path("missing"))).hasSize(CATALOG.size() - 1);

        server.get("/api/rate?base=XAU&quote=EUR");

        JsonNode after = json(server.get("/api/status"));
        JsonNode used = after.path("providers").get(0);
        assertThat(used.path("state").asText()).isEqualTo("ok");
        assertThat(used.path("lastSuccess").asLong()).isEqualTo(NOON.toEpochMilli());
        assertThat(used.path("successCount").asLong()).isPositive();
        assertThat(used.path("errorCount").asLong()).isZero();
        assertThat(used.path("lastError").isNull()).isTrue();
        assertThat(used.path("cooldownUntil").isNull()).isTrue();
        assertThat(after.path("assets").path("priced").asInt()).isEqualTo(3);
    }

    // ---------------------------------------------------------------- POST /api/hot

    @Test
    void hotMarksTheAssetsOnScreen() {
        HttpResponse<String> response = server.send("POST", "/api/hot", "{\"assets\": [\"XAU\", \"eur\", \"nonsense\"]}");

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertThat(header(response, "X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(server.market.isHot("XAU")).isTrue();
        assertThat(server.market.isHot("EUR")).isTrue(); // codes are case-insensitive, unknown ones are ignored
        assertThat(server.market.isHot("BTC")).isFalse();
    }

    @Test
    void hotLooksAtTheFirst40AssetsOnly() {
        String forty = String.join(", ", Collections.nCopies(40, "\"EUR\""));

        server.send("POST", "/api/hot", "{\"assets\": [" + forty + ", \"XAU\"]}");

        assertThat(server.market.isHot("EUR")).isTrue();
        assertThat(server.market.isHot("XAU")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "{\"assets\": \"XAU\"}", "[\"XAU\"]", "{}"})
    void hotNeedsAJsonObjectWithAList(String body) {
        assertError(server.send("POST", "/api/hot", body), 400,
                "Body must be JSON like {\"assets\": [\"XAU\", \"EUR\"]}");
    }

    @Test
    void hotRefusesHugeBodies() {
        String huge = "{\"assets\": [\"" + "X".repeat(70_000) + "\"]}";

        assertError(server.send("POST", "/api/hot", huge), 400, "Request body too large");
    }

    // ---------------------------------------------------------------- errors, methods, headers

    @Test
    void unknownEndpointsAre404() {
        assertError(server.get("/api/nope"), 404, "Unknown API endpoint /api/nope");
        assertError(server.get("/api/"), 404, "Unknown API endpoint /api/");
    }

    @Test
    void wrongMethodsAre405AndSayWhatIsAllowed() {
        HttpResponse<String> post = server.send("POST", "/api/meta", "{}");
        assertError(post, 405, "Method POST is not allowed here");
        assertThat(header(post, "Allow")).isEqualTo("GET, HEAD");

        HttpResponse<String> delete = server.send("DELETE", "/api/rate?base=XAU&quote=EUR", null);
        assertError(delete, 405, "Method DELETE is not allowed here");
        assertThat(header(delete, "Allow")).isEqualTo("GET, HEAD");

        HttpResponse<String> get = server.get("/api/hot");
        assertError(get, 405, "Method GET is not allowed here");
        assertThat(header(get, "Allow")).isEqualTo("POST");
    }

    @Test
    void answers503WhenNoSourceHasThePrice() throws IOException {
        // the demo provider is registered, but no chain uses it
        try (TestServer empty = TestServer.start(new ProviderChains(Map.of(), Map.of()), "EUR")) {
            HttpResponse<String> rate = empty.get("/api/rate?base=XAU&quote=EUR");
            assertThat(rate.statusCode()).isEqualTo(503);
            assertThat(json(rate).path("error").asText()).startsWith("No price available for XAU");

            assertThat(empty.get("/api/convert?amount=1&from=XAU&to=EUR").statusCode()).isEqualTo(503);

            HttpResponse<String> history = empty.get("/api/history?base=XAU&quote=EUR");
            assertThat(history.statusCode()).isEqualTo(503);
            assertThat(json(history).path("error").asText()).startsWith("No price history available for XAU");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/meta", "/api/quotes", "/api/status", "/api/rate?base=XAU&quote=EUR",
            "/api/convert?amount=2&from=XAU&to=EUR", "/api/history?base=XAU&quote=EUR"})
    void headRequestsGetTheHeadersOnly(String path) {
        HttpResponse<String> head = server.send("HEAD", path, null);

        assertThat(head.statusCode()).isEqualTo(200);
        assertThat(head.body()).isEmpty();
        assertThat(header(head, "Content-Type")).isEqualTo("application/json; charset=utf-8");
    }

    @Test
    void everyAnswerCarriesTheSecurityHeaders() {
        List<HttpResponse<String>> responses = List.of(
                server.get("/api/meta"),
                server.get("/api/nope"),
                server.get("/api/rate?base=NOPE&quote=EUR"),
                server.send("POST", "/api/status", "{}"),
                server.send("POST", "/api/hot", "{\"assets\": []}"),
                server.get("/test-only/sample.txt"),
                server.get("/no-such-file.js"));

        assertThat(responses).allSatisfy(response -> {
            assertThat(header(response, "X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(header(response, "Referrer-Policy")).isEqualTo("no-referrer");
            assertThat(header(response, "X-Frame-Options")).isEqualTo("SAMEORIGIN");
        });
    }

    /** Checks the status code and the JSON error message. */
    private static void assertError(HttpResponse<String> response, int status, String message) {
        assertThat(response.statusCode()).as(response.uri() + " " + response.body()).isEqualTo(status);
        assertThat(header(response, "Content-Type")).isEqualTo("application/json; charset=utf-8");
        assertThat(json(response).path("error").asText()).isEqualTo(message);
    }
}
