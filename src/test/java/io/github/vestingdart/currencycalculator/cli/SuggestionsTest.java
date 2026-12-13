package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class SuggestionsTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    @ParameterizedTest
    @CsvSource({
            "silberr, XAG",   // a letter too many - in the German name
            "EURR,    EUR",
            "gld,     XAU",   // a letter missing - in the alias GOLD
            "bitcon,  BTC",
            "Frank,   CHF"})  // part of "Swiss Franc"
    void suggestsTheClosestAssetFirst(String typed, String code) {
        assertThat(Suggestions.similar(CATALOG, typed, 3)).first().extracting(Asset::code).isEqualTo(code);
    }

    @Test
    void findsAssetsWhoseNameContainsTheInput() {
        assertThat(Suggestions.similar(CATALOG, "doll", 3)).extracting(Asset::code)
                .containsExactly("USD", "CAD", "AUD"); // all "... Dollar", in catalog order
    }

    @Test
    void aSingleLetterOrSomethingFarAwaySuggestsNothing() {
        assertThat(Suggestions.similar(CATALOG, "X", 3)).isEmpty();
        assertThat(Suggestions.similar(CATALOG, "qqqq", 3)).isEmpty();
        assertThat(Suggestions.similar(CATALOG, "convert", 3)).isEmpty();
    }

    @Test
    void theMessageNamesTheSuggestions() {
        assertThat(Suggestions.unknownAsset(CATALOG, "silberr"))
                .isEqualTo("Unknown asset 'silberr'. Did you mean XAG (Silver)?");
        assertThat(Suggestions.unknownAsset(CATALOG, "pund"))
                .isEqualTo("Unknown asset 'pund'. Did you mean GBP (British Pound), USD (US Dollar), AUD (Australian Dollar)?");
        assertThat(Suggestions.unknownAsset(CATALOG, "qqqq"))
                .isEqualTo("Unknown asset 'qqqq'. Run 'list' to see all supported codes.");
    }

    @Test
    void distanceCountsSingleLetterEdits() {
        assertThat(Suggestions.distance("GOLD", "GOLD")).isZero();
        assertThat(Suggestions.distance("GLD", "GOLD")).isEqualTo(1);
        assertThat(Suggestions.distance("KITTEN", "SITTING")).isEqualTo(3);
        assertThat(Suggestions.distance("", "EUR")).isEqualTo(3);
    }
}
