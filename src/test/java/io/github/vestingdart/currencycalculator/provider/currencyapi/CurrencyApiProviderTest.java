package io.github.vestingdart.currencycalculator.provider.currencyapi;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Uses real snapshots of 2026-12-11 and 2026-12-12 recorded from the npm package of the API. */
class CurrencyApiProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final String TODAY = Fixtures.read("currencyapi/usd-2026-12-12.min.json");
    private static final String YESTERDAY = Fixtures.read("currencyapi/usd-2026-12-11.min.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return java.util.Arrays.stream(codes).map(CATALOG::require).toList();
    }

    @Test
    void convertsUnitsPerDollarIntoDollarPrices() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("currency-api@latest", TODAY)
                .on("currency-api@2026-12-11", YESTERDAY);
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "XAU", "BTC", "JPY"));

        assertThat(quotes).containsOnlyKeys("EUR", "XAU", "BTC", "JPY");
        ProviderQuote eur = quotes.get("EUR");
        assertThat(eur.price()).isCloseTo(1 / 0.92709095, within(1e-9));      // ≈ 1.0786 USD per EUR
        assertThat(eur.previousClose()).isCloseTo(1 / 0.92570158, within(1e-9));
        assertThat(eur.currency()).isEqualTo("USD");
        assertThat(eur.freshness()).isEqualTo(Freshness.DAILY);
        assertThat(eur.time()).isEqualTo(Instant.parse("2026-12-12T00:00:00Z"));
        assertThat(eur.source()).isEqualTo(CurrencyApiProvider.ID);

        assertThat(quotes.get("XAU").price()).isCloseTo(1 / 0.0002681383, within(1e-6)); // ≈ 3729 USD/oz
        assertThat(quotes.get("BTC").price()).isCloseTo(1 / 2.0842174e-05, within(1e-4));
        assertThat(quotes.get("JPY").price()).isCloseTo(1 / 161.35398355, within(1e-12));
    }

    @Test
    void skipsAssetsWithoutSymbolOrMissingFromTheFile() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("currency-api@latest", TODAY)
                .on("currency-api@2026-12-11", YESTERDAY);
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        // Brent has no currencyapi symbol at all.
        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("BRENT", "EUR"));

        assertThat(quotes).containsOnlyKeys("EUR");
    }

    @Test
    void fallsBackToCloudflareWhenJsDelivrFails() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("cdn.jsdelivr.net", 503, "unavailable")
                .on("latest.currency-api.pages.dev", TODAY)
                .on("2026-12-11.currency-api.pages.dev", YESTERDAY);
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR"));

        assertThat(quotes.get("EUR").previousClose()).isNotNull();
        assertThat(http.count("pages.dev")).isEqualTo(2);
    }

    @Test
    void worksWithoutPreviousDay() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("currency-api@latest", TODAY);
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        ProviderQuote eur = provider.fetchQuotes(assets("EUR")).get("EUR");

        assertThat(eur.previousClose()).isNull();
    }

    @Test
    void cachesThePreviousDayBecauseItNeverChanges() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("currency-api@latest", TODAY)
                .on("currency-api@2026-12-11", YESTERDAY);
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        provider.fetchQuotes(assets("EUR"));
        provider.fetchQuotes(assets("EUR"));

        assertThat(http.count("currency-api@latest")).isEqualTo(2);
        assertThat(http.count("currency-api@2026-12-11")).isEqualTo(1);
    }

    @Test
    void failsWhenBothMirrorsFail() {
        FakeHttpFetcher http = new FakeHttpFetcher().onNetworkError("currency-api");
        CurrencyApiProvider provider = new CurrencyApiProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("currencyapi");
    }
}
