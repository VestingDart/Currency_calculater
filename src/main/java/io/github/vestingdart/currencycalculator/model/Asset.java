package io.github.vestingdart.currencycalculator.model;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Something that has a price: a currency (EUR), a metal (gold), a commodity (Brent oil),
 * a stock index (DAX) or a cryptocurrency (Bitcoin).
 *
 * <p>All assets are defined in {@code src/main/resources/catalog/assets.json}. Every asset can be
 * converted into every other asset, because internally all prices are expressed in US dollars:
 * {@code 1 XAU in EUR = usdPrice(XAU) / usdPrice(EUR)}.
 *
 * @param code         unique upper-case code, e.g. {@code "EUR"}, {@code "XAU"}, {@code "BTC"}
 * @param name         English display name, e.g. {@code "Gold"}
 * @param names        optional translated names keyed by language, e.g. {@code {"de": "Silber"}}
 * @param category     the group the asset belongs to
 * @param unit         unit that one "piece" of the asset refers to, e.g. {@code "troy oz"} or
 *                     {@code "bbl"}; {@code null} for currencies and crypto
 * @param gramsPerUnit mass of one unit in grams, e.g. 31.1034768 for a troy ounce. If set, amounts of
 *                     this asset can also be entered in g, kg, oz, lb or t. {@code null} otherwise.
 * @param symbol       short display symbol such as "€" or "₿"; may be {@code null}
 * @param icon         icon key for the dashboard, e.g. {@code "flag:eu"} or {@code "crypto:btc"}
 * @param aliases      additional names that are accepted as input, e.g. {@code ["GOLD"]}
 * @param sources      provider id → provider specific symbol, e.g. {@code {"yahoo": "GC=F"}}
 * @param priceCurrency currency the asset is normally quoted in, if that is not obvious - e.g.
 *                     {@code "JPY"} for the Nikkei 225, whose points are yen; {@code null} otherwise
 */
public record Asset(
        String code,
        String name,
        Map<String, String> names,
        AssetCategory category,
        String unit,
        Double gramsPerUnit,
        String symbol,
        String icon,
        List<String> aliases,
        Map<String, String> sources,
        String priceCurrency) {

    /** Code of the US dollar - the common currency that all prices are normalised to. */
    public static final String USD = "USD";

    /** An asset without a special price currency. */
    public Asset(String code, String name, Map<String, String> names, AssetCategory category, String unit,
                 Double gramsPerUnit, String symbol, String icon, List<String> aliases, Map<String, String> sources) {
        this(code, name, names, category, unit, gramsPerUnit, symbol, icon, aliases, sources, null);
    }

    public Asset {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(category, "category");
        if (!code.equals(code.toUpperCase(Locale.ROOT)) || code.isBlank()) {
            throw new IllegalArgumentException("Asset code must be upper-case and not blank: '" + code + "'");
        }
        if (gramsPerUnit != null && !(gramsPerUnit > 0)) {
            throw new IllegalArgumentException("gramsPerUnit must be positive for " + code);
        }
        names = names == null ? Map.of() : Map.copyOf(names);
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        sources = sources == null ? Map.of() : Map.copyOf(sources);
        if (priceCurrency != null && (priceCurrency.isBlank() || priceCurrency.equals(code))) {
            priceCurrency = null;
        }
    }

    /** The currency to show this asset's price in by default: its {@link #priceCurrency()} or USD. */
    public String defaultQuoteCurrency() {
        return priceCurrency != null ? priceCurrency : USD;
    }

    /** The provider-specific symbol for this asset, if the provider supports it. */
    public Optional<String> sourceSymbol(String providerId) {
        return Optional.ofNullable(sources.get(providerId));
    }

    /** {@code true} if the given provider knows this asset. */
    public boolean hasSource(String providerId) {
        return sources.containsKey(providerId);
    }

    /** {@code true} if amounts of this asset can be expressed as a mass (g, kg, oz, ...). */
    public boolean hasMass() {
        return gramsPerUnit != null;
    }

    /** {@code true} for the US dollar, whose USD price is always exactly 1. */
    public boolean isUsd() {
        return USD.equals(code);
    }

    /** Display name in the given language, falling back to the English name. */
    public String localizedName(Locale locale) {
        if (locale != null) {
            String translated = names.get(locale.getLanguage());
            if (translated != null && !translated.isBlank()) {
                return translated;
            }
        }
        return name;
    }

    @Override
    public String toString() {
        return code + " (" + name + ")";
    }
}
