package io.github.vestingdart.currencycalculator.provider.goldapi;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.provider.RateLimitedException;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Uses hand-built responses in the expected (unverified) format - not recorded data, see
 * {@code src/test/resources/fixtures/goldapi/README.md}.
 */
class GoldApiProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    private static final String GOLD = Fixtures.read("goldapi/price-xau.json");
    private static final String SILVER_PRICE_AS_TEXT = Fixtures.read("goldapi/price-xag-string.json");
    private static final String PLATINUM_WITHOUT_TIME = Fixtures.read("goldapi/price-xpt-no-updated-at.json");
    private static final String PALLADIUM_WITHOUT_PRICE = Fixtures.read("goldapi/price-xpd-no-price.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return Arrays.stream(codes).map(CATALOG::require).toList();
    }

    @Test
    void readsTheSpotPrice() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/price/XAU", GOLD);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        ProviderQuote gold = provider.fetchQuotes(assets("XAU")).get("XAU");

        assertThat(gold.price()).isEqualTo(3741.85);
        assertThat(gold.previousClose()).isNull(); // the API has no previous close
        assertThat(gold.currency()).isEqualTo("USD");
        assertThat(gold.time()).isEqualTo(Instant.parse("2026-12-12T11:59:41Z"));
        assertThat(gold.freshness()).isEqualTo(Freshness.LIVE);
        assertThat(gold.source()).isEqualTo(GoldApiProvider.ID);
        assertThat(gold.intraday()).isEmpty();
        assertThat(http.requests()).singleElement().hasToString("https://api.gold-api.com/price/XAU");
    }

    @Test
    void acceptsThePriceAsNumericText() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/price/XAG", SILVER_PRICE_AS_TEXT);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        ProviderQuote silver = provider.fetchQuotes(assets("XAG")).get("XAG");

        assertThat(silver.price()).isCloseTo(43.7461, within(1e-12));
        assertThat(silver.time()).isEqualTo(Instant.parse("2026-12-12T11:59:38Z"));
    }

    @Test
    void usesTheClockWhenUpdatedAtIsMissing() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/price/XPT", PLATINUM_WITHOUT_TIME);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        ProviderQuote platinum = provider.fetchQuotes(assets("XPT")).get("XPT");

        assertThat(platinum.price()).isEqualTo(1312.5);
        assertThat(platinum.time()).isEqualTo(clock.instant());
    }

    @Test
    void skipsAMetalWithoutPrice() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/price/XPD", PALLADIUM_WITHOUT_PRICE)
                .on("/price/XAU", GOLD);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XPD", "XAU"));

        assertThat(quotes).containsOnlyKeys("XAU");
    }

    @Test
    void skipsAnAnswerAboutAnotherMetal() throws ProviderException {
        // Copper (symbol "HG") is asked for, but the answer is about gold.
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/price/HG", GOLD)
                .on("/price/XAU", GOLD);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XCU", "XAU"));

        assertThat(quotes).containsOnlyKeys("XAU");
    }

    @Test
    void failsWhenNotASingleQuoteCouldBeFetched() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/price/XAU", 503, "Service Unavailable")
                .onNetworkError("/price/XAG");
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XAU", "XAG")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("goldapi")
                .hasMessageContaining("HTTP 503"); // the first failure is reported
    }

    @Test
    void aMetalWithoutPriceIsNoFaultOfTheApi() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/price/XPD", PALLADIUM_WITHOUT_PRICE)
                .onStatus("/price/XPT", 404, "{\"error\": \"Symbol not found\"}");
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XPD", "XPT")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isFalse())
                .hasMessageContaining("No price for XPD");
    }

    @Test
    void reportsAFaultOfTheApiRatherThanAMissingPriceWhenNothingWorks() {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/price/XPD", PALLADIUM_WITHOUT_PRICE)
                .onStatus("/price/XAU", 503, "Service Unavailable");
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("XPD", "XAU")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.isProviderFault()).isTrue())
                .hasMessageContaining("HTTP 503");
    }

    @Test
    void stopsAtTheFirstTooManyRequestsAndKeepsWhatItHas() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/price/XAU", GOLD)
                .onStatus("/price/XAG", 429, "Too Many Requests")
                .on("/price/XPT", PLATINUM_WITHOUT_TIME);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XAU", "XAG", "XPT"));

        assertThat(quotes).containsOnlyKeys("XAU");
        assertThat(http.count("/price/XPT")).isZero(); // not asked any more after the 429
        assertThat(provider.cooldownUntil()).isPresent();

        // While cooling down, the provider fails at once - without sending a request.
        assertThatThrownBy(() -> provider.fetchQuotes(assets("XPT")))
                .isInstanceOf(RateLimitedException.class);
        assertThat(http.requests()).hasSize(2);
    }

    @Test
    void offersQuotesForMetalsOnly() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("/price/XAU", GOLD);
        GoldApiProvider provider = new GoldApiProvider(http, clock);

        // Brent has no "goldapi" symbol in the catalog, so it is not requested at all.
        assertThat(provider.supportsQuotes(CATALOG.require("BRENT"))).isFalse();
        assertThat(provider.fetchQuotes(assets("BRENT", "XAU"))).containsOnlyKeys("XAU");
        assertThat(http.requests()).hasSize(1);
        // The API has no history.
        assertThat(provider.supportsHistory(CATALOG.require("XAU"), HistoryRange.D1)).isFalse();
    }
}
