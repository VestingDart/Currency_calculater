package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** A tiny asset catalog and provider chains for the market tests - small enough to reason about. */
final class TestMarket {

    /** The start time of {@code MutableClock.atNoon()}. */
    static final Instant NOON = Instant.parse("2026-12-12T12:00:00Z");

    static final Asset USD = currency("USD", "US Dollar");
    static final Asset EUR = currency("EUR", "Euro");
    static final Asset GBP = currency("GBP", "British Pound");
    static final Asset XAU = new Asset("XAU", "Gold", Map.of(), AssetCategory.METAL, "troy oz", 31.1034768,
            null, null, List.of(), Map.of());
    /** Quoted in euros, like the real DAX. */
    static final Asset DAX = new Asset("DAX", "DAX 40", Map.of(), AssetCategory.INDEX, "pt", null,
            null, null, List.of(), Map.of(), "EUR");
    static final Asset BTC = new Asset("BTC", "Bitcoin", Map.of(), AssetCategory.CRYPTO, null, null,
            null, null, List.of(), Map.of());

    private TestMarket() {
    }

    /** USD, EUR, GBP, XAU, DAX and BTC - in this order. */
    static AssetCatalog catalog() {
        return new AssetCatalog(List.of(USD, EUR, GBP, XAU, DAX, BTC));
    }

    /** The same provider chain, for quotes and for history, for every asset category. */
    static ProviderChains chains(String... providerIds) {
        Map<AssetCategory, List<String>> chain = new EnumMap<>(AssetCategory.class);
        for (AssetCategory category : AssetCategory.values()) {
            chain.put(category, List.of(providerIds));
        }
        return new ProviderChains(chain, chain);
    }

    private static Asset currency(String code, String name) {
        return new Asset(code, name, Map.of(), AssetCategory.FIAT, null, null, null, null, List.of(), Map.of());
    }
}
