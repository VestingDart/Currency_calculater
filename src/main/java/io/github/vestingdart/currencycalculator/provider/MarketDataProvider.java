package io.github.vestingdart.currencycalculator.provider;

import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A source of market data (Yahoo Finance, the ECB via Frankfurter, CoinGecko, ...).
 *
 * <p>Implementations translate between our model and one specific web API. They must be
 * thread-safe, never block for long (use timeouts) and must not do any caching themselves - the
 * {@code MarketDataService} caches and decides which provider to ask when.
 *
 * <p>Which provider supports which asset is configured in {@code catalog/assets.json}: every asset
 * lists its provider-specific symbols under {@code "sources"}, keyed by {@link #id()}.
 */
public interface MarketDataProvider {

    /** Stable id, also the key used in the {@code sources} map of the asset catalog, e.g. {@code "yahoo"}. */
    String id();

    /** Name shown in the dashboard, e.g. {@code "Yahoo Finance"}. */
    String displayName();

    /** Home page of the data source (shown as attribution in the dashboard). */
    String website();

    /** {@code true} if this provider can deliver a current price for the asset. */
    default boolean supportsQuotes(Asset asset) {
        return asset.hasSource(id());
    }

    /** {@code true} if this provider can deliver a price history for the asset and range. */
    default boolean supportsHistory(Asset asset, HistoryRange range) {
        return false;
    }

    /**
     * Fetches current prices.
     *
     * <p>Contract: return quotes for as many of the requested assets as possible, keyed by asset
     * code. Assets that could not be priced are simply missing from the result (the service then
     * asks the next provider). Throw only if nothing at all could be fetched.
     *
     * @param assets assets for which {@link #supportsQuotes(Asset)} returned {@code true}
     */
    Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException;

    /**
     * Fetches the price history of one asset.
     *
     * @throws ProviderException if the history is not available
     */
    default PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException {
        throw new ProviderException(id(), "Price history is not supported for " + asset.code());
    }

    /**
     * If the provider asked us to back off (HTTP 429), the time until which it should not be called.
     */
    default Optional<Instant> cooldownUntil() {
        return Optional.empty();
    }
}
