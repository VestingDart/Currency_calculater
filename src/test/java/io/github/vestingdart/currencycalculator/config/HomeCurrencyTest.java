package io.github.vestingdart.currencycalculator.config;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class HomeCurrencyTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    @ParameterizedTest
    @CsvSource({
            "de-DE, EUR",
            "de-CH, CHF",
            "fr-CH, CHF",
            "en-US, USD",
            "en-GB, GBP",
            "ja-JP, JPY",
            "de-AT, EUR"})
    void isTheCurrencyOfTheRegion(String languageTag, String currency) {
        assertThat(HomeCurrency.detect(CATALOG, Locale.forLanguageTag(languageTag)).code()).isEqualTo(currency);
    }

    @ParameterizedTest
    @CsvSource({
            "''",      // Locale.ROOT: no region at all
            "de",      // a language without a region
            "en-001",  // "the world" - a region without a currency
            "fr-CI"})  // the West African CFA franc is not in the catalog
    void fallsBackToTheEuro(String languageTag) {
        assertThat(HomeCurrency.detect(CATALOG, Locale.forLanguageTag(languageTag)).code())
                .isEqualTo(HomeCurrency.FALLBACK)
                .isEqualTo("EUR");
    }

    @Test
    void usesTheFormatLocaleOfThisComputer() {
        Locale before = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("de-CH"));

            assertThat(HomeCurrency.detect(CATALOG).code()).isEqualTo("CHF");
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, before);
        }
    }
}
