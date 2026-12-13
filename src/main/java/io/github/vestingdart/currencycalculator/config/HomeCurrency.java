package io.github.vestingdart.currencycalculator.config;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;

import java.util.Currency;
import java.util.Locale;
import java.util.Optional;

/**
 * The user's own currency, used as the default "convert into" currency: the currency of the
 * computer's region (EUR in Germany, CHF in Switzerland, ...), or EUR if that is unknown.
 */
public final class HomeCurrency {

    /** Used when the region has no currency we know. */
    public static final String FALLBACK = "EUR";

    private HomeCurrency() {
    }

    /** Detects the home currency from the default locale. */
    public static Asset detect(AssetCatalog catalog) {
        return detect(catalog, Locale.getDefault(Locale.Category.FORMAT));
    }

    static Asset detect(AssetCatalog catalog, Locale locale) {
        return fromLocale(locale)
                .flatMap(catalog::find)
                .filter(asset -> asset.category() == AssetCategory.FIAT)
                .orElseGet(() -> catalog.require(FALLBACK));
    }

    private static Optional<String> fromLocale(Locale locale) {
        if (locale == null || locale.getCountry().isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(Currency.getInstance(locale)).map(Currency::getCurrencyCode);
        } catch (IllegalArgumentException e) {
            return Optional.empty(); // a region without an ISO currency
        }
    }
}
