package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;

import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which providers are asked for which kind of asset, in which order ("fallback chain").
 *
 * <p>Example for currencies: first Yahoo Finance (live market price), if that fails Coinbase
 * (live, but without previous close), then the ECB reference rates (daily) and finally the free
 * currency API (daily). The first provider that delivers wins.
 */
public final class ProviderChains {

    private final Map<AssetCategory, List<String>> quoteChains;
    private final Map<AssetCategory, List<String>> historyChains;

    public ProviderChains(Map<AssetCategory, List<String>> quoteChains, Map<AssetCategory, List<String>> historyChains) {
        this.quoteChains = copy(quoteChains);
        this.historyChains = copy(historyChains);
    }

    /** The default chains of the application. */
    public static ProviderChains defaults() {
        Map<AssetCategory, List<String>> quotes = new EnumMap<>(AssetCategory.class);
        quotes.put(AssetCategory.FIAT, List.of("yahoo", "coinbase", "frankfurter", "currencyapi"));
        quotes.put(AssetCategory.METAL, List.of("yahoo", "goldapi", "coinbase", "currencyapi"));
        quotes.put(AssetCategory.ENERGY, List.of("yahoo"));
        quotes.put(AssetCategory.AGRICULTURE, List.of("yahoo"));
        quotes.put(AssetCategory.INDEX, List.of("yahoo"));
        quotes.put(AssetCategory.CRYPTO, List.of("yahoo", "coingecko", "coinbase", "currencyapi"));

        Map<AssetCategory, List<String>> history = new EnumMap<>(AssetCategory.class);
        history.put(AssetCategory.FIAT, List.of("yahoo", "frankfurter"));
        history.put(AssetCategory.METAL, List.of("yahoo"));
        history.put(AssetCategory.ENERGY, List.of("yahoo"));
        history.put(AssetCategory.AGRICULTURE, List.of("yahoo"));
        history.put(AssetCategory.INDEX, List.of("yahoo"));
        history.put(AssetCategory.CRYPTO, List.of("yahoo", "coingecko"));
        return new ProviderChains(quotes, history);
    }

    /** Every category uses just this one provider (used for the demo mode). */
    public static ProviderChains only(String providerId) {
        Map<AssetCategory, List<String>> chains = new EnumMap<>(AssetCategory.class);
        for (AssetCategory category : AssetCategory.values()) {
            chains.put(category, List.of(providerId));
        }
        return new ProviderChains(chains, chains);
    }

    /** The same chains without the given providers (e.g. {@code --disable yahoo}). */
    public ProviderChains without(Collection<String> disabledProviderIds) {
        Set<String> disabled = Set.copyOf(disabledProviderIds);
        Map<AssetCategory, List<String>> quotes = new EnumMap<>(AssetCategory.class);
        Map<AssetCategory, List<String>> history = new EnumMap<>(AssetCategory.class);
        quoteChains.forEach((category, chain) ->
                quotes.put(category, chain.stream().filter(id -> !disabled.contains(id)).toList()));
        historyChains.forEach((category, chain) ->
                history.put(category, chain.stream().filter(id -> !disabled.contains(id)).toList()));
        return new ProviderChains(quotes, history);
    }

    /** Provider ids to ask for the current price of {@code asset}, best first. */
    public List<String> quoteChain(Asset asset) {
        return quoteChains.getOrDefault(asset.category(), List.of());
    }

    /** Provider ids to ask for the price history of {@code asset}, best first. */
    public List<String> historyChain(Asset asset) {
        return historyChains.getOrDefault(asset.category(), List.of());
    }

    private static Map<AssetCategory, List<String>> copy(Map<AssetCategory, List<String>> source) {
        Map<AssetCategory, List<String>> copy = new EnumMap<>(AssetCategory.class);
        source.forEach((category, chain) -> copy.put(category, List.copyOf(chain)));
        return copy;
    }
}
