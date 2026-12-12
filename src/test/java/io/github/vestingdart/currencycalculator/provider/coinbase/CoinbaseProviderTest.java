package io.github.vestingdart.currencycalculator.provider.coinbase;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Uses a hand-built fixture in the documented Coinbase format (see {@code fixtures/coinbase/README.md}). */
class CoinbaseProviderTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final String RATES = Fixtures.read("coinbase/exchange-rates-usd.json");

    private final MutableClock clock = MutableClock.atNoon();

    private List<Asset> assets(String... codes) {
        return Arrays.stream(codes).map(CATALOG::require).toList();
    }

    @Test
    void convertsUnitsPerDollarStringsIntoDollarPrices() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("api.coinbase.com/v2/exchange-rates", RATES);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "JPY", "BTC", "ETH", "XAU"));

        assertThat(quotes).containsOnlyKeys("EUR", "JPY", "BTC", "ETH", "XAU");
        ProviderQuote eur = quotes.get("EUR");
        assertThat(eur.price()).isCloseTo(1 / 0.9271, within(1e-12)); // "0.9271" EUR per USD ≈ 1.0786 USD per EUR
        assertThat(eur.previousClose()).isNull();                      // Coinbase has no previous close
        assertThat(eur.currency()).isEqualTo("USD");
        assertThat(eur.freshness()).isEqualTo(Freshness.LIVE);
        assertThat(eur.time()).isEqualTo(clock.instant());             // the answer has no timestamp
        assertThat(eur.source()).isEqualTo(CoinbaseProvider.ID);
        assertThat(quotes.get("JPY").price()).isCloseTo(1 / 161.31, within(1e-12));
        assertThat(quotes.get("BTC").price()).isCloseTo(1 / 0.0000208421, within(1e-6)); // ≈ 47,980 USD
        assertThat(quotes.get("ETH").price()).isCloseTo(1 / 0.00067985, within(1e-9));
        assertThat(quotes.get("XAU").price()).isCloseTo(1 / 0.000268, within(1e-9));     // ≈ 3,731 USD per troy oz

        // ONE request for everything.
        assertThat(http.requests()).hasSize(1);
        assertThat(http.requests().getFirst().toString())
                .isEqualTo("https://api.coinbase.com/v2/exchange-rates?currency=USD");
    }

    @Test
    void skipsMetalsThatCoinbaseDoesNotList() throws ProviderException {
        // The fixture lists gold and silver, but not platinum and palladium.
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", RATES);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("XAU", "XAG", "XPT", "XPD"));

        assertThat(quotes).containsOnlyKeys("XAU", "XAG");
    }

    @Test
    void skipsAssetsWithoutACoinbaseSymbol() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", RATES);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        // Brent and the DAX have no "coinbase" symbol.
        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("BRENT", "DAX", "EUR"));

        assertThat(quotes).containsOnlyKeys("EUR");
        assertThat(provider.supportsQuotes(CATALOG.require("BRENT"))).isFalse();
        assertThat(provider.supportsHistory(CATALOG.require("BTC"), HistoryRange.M1)).isFalse(); // quotes only
    }

    @Test
    void makesNoRequestWhenNoAssetHasACoinbaseSymbol() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher();
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        assertThat(provider.fetchQuotes(assets("BRENT", "DAX"))).isEmpty();
        assertThat(http.requests()).isEmpty();
    }

    @Test
    void ignoresValuesThatAreNotPositiveNumbers() throws ProviderException {
        String json = """
                {"data": {"currency": "USD", "rates": {"EUR": "0.9271", "GBP": "n/a", "JPY": "0", "CHF": null}}}
                """;
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", json);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        Map<String, ProviderQuote> quotes = provider.fetchQuotes(assets("EUR", "GBP", "JPY", "CHF"));

        assertThat(quotes).containsOnlyKeys("EUR");
    }

    @Test
    void rejectsRatesForAnotherBaseCurrency() {
        String euroBased = """
                {"data": {"currency": "EUR", "rates": {"USD": "1.0786", "GBP": "0.8345"}}}
                """;
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", euroBased);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("GBP")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("[coinbase]")
                .hasMessageContaining("rates for EUR");
    }

    @Test
    void rejectsInvalidJson() {
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", "<html><body>Service unavailable</body></html>");
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("Invalid JSON");
    }

    @Test
    void rejectsAnAnswerWithoutRates() {
        String error = """
                {"errors": [{"id": "invalid_request", "message": "Invalid currency"}]}
                """;
        FakeHttpFetcher http = new FakeHttpFetcher().on("exchange-rates", error);
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR")))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("data.rates");
    }

    @Test
    void reportsHttpErrors() {
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("exchange-rates", 503, "Service Unavailable");
        CoinbaseProvider provider = new CoinbaseProvider(http, clock);

        assertThatThrownBy(() -> provider.fetchQuotes(assets("EUR")))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.httpStatus()).isEqualTo(503))
                .hasMessageContaining("HTTP 503");
    }
}
