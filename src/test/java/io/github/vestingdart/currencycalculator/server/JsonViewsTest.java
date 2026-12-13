package io.github.vestingdart.currencycalculator.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class JsonViewsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "EUR | EUR/USD, XAU/EUR, BTC/EUR, XAG/EUR, BRENT/USD, USD/JPY",
            "USD | EUR/USD, XAU/USD, BTC/USD, XAG/USD, BRENT/USD, USD/JPY",
            "CHF | USD/CHF, XAU/CHF, BTC/CHF, XAG/CHF, BRENT/USD, USD/JPY",
            "JPY | USD/JPY, XAU/JPY, BTC/JPY, XAG/JPY, BRENT/USD, EUR/JPY"})
    void theWatchlistShowsPricesInTheHomeCurrency(String home, String pairs) {
        assertThat(JsonViews.defaultWatchlist(home)).containsExactly(pairs.split(", "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EUR", "USD", "JPY", "XAU", "XAG", "BTC"})
    void theDefaultsNeverPairAnAssetWithItself(String home) {
        assertThat(JsonViews.defaultWatchlist(home)).isNotEmpty().allSatisfy(pair -> {
            String[] codes = pair.split("/");
            assertThat(codes[0]).as(pair).isNotEqualTo(codes[1]);
        });
        assertThat(JsonViews.defaultQuote(home)).isNotEqualTo(JsonViews.DEFAULT_BASE);
    }

    @Test
    void theDefaultQuoteIsTheHomeCurrency() {
        assertThat(JsonViews.defaultQuote("CHF")).isEqualTo("CHF");
        assertThat(JsonViews.defaultQuote("XAU")).isEqualTo("USD"); // not gold in gold
    }

    @Test
    void sparklineValuesKeepSixSignificantDigits() {
        assertThat(JsonViews.significant(1.0786431234, 6)).isEqualTo(1.07864);
        assertThat(JsonViews.significant(3457.509794, 6)).isEqualTo(3457.51);
        assertThat(JsonViews.significant(47979.639744, 6)).isEqualTo(47979.6);
        assertThat(JsonViews.significant(0.0000543364123, 6)).isEqualTo(0.0000543364);
        assertThat(JsonViews.significant(0, 6)).isZero();
        assertThat(JsonViews.significant(Double.NaN, 6)).isNaN();
    }
}
