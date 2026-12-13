package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fallback chains and the refresh settings - the configuration of the MarketDataService. */
class ProviderChainsTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    @Test
    void everyAssetOfTheCatalogHasAProviderInItsDefaultChains() {
        ProviderChains chains = ProviderChains.defaults();

        for (Asset asset : CATALOG.all()) {
            if (asset.isUsd()) {
                continue;
            }
            assertThat(chains.quoteChain(asset)).as("price sources of %s", asset.code()).anyMatch(asset::hasSource);
            assertThat(chains.historyChain(asset)).as("history sources of %s", asset.code()).anyMatch(asset::hasSource);
        }
    }

    @Test
    void disabledProvidersDisappearFromEveryChain() {
        ProviderChains chains = ProviderChains.defaults().without(List.of("yahoo", "coinbase"));

        assertThat(chains.quoteChain(CATALOG.require("EUR"))).containsExactly("frankfurter", "currencyapi");
        assertThat(chains.historyChain(CATALOG.require("EUR"))).containsExactly("frankfurter");
        assertThat(chains.quoteChain(CATALOG.require("DAX"))).isEmpty();
    }

    @Test
    void onlyUsesOneProviderForEverything() {
        ProviderChains demo = ProviderChains.only("demo");

        for (Asset asset : CATALOG.all()) {
            assertThat(demo.quoteChain(asset)).containsExactly("demo");
            assertThat(demo.historyChain(asset)).containsExactly("demo");
        }
    }

    @Test
    void aCategoryWithoutAChainHasNoProviders() {
        ProviderChains chains = new ProviderChains(Map.of(AssetCategory.FIAT, List.of("a")), Map.of());

        assertThat(chains.quoteChain(CATALOG.require("EUR"))).containsExactly("a");
        assertThat(chains.quoteChain(CATALOG.require("XAU"))).isEmpty();
        assertThat(chains.historyChain(CATALOG.require("EUR"))).isEmpty();
    }

    @Test
    void refreshIntervalsMustBePositiveAndTheColdOneAtLeastAsLongAsTheHotOne() {
        Duration second = Duration.ofSeconds(1);
        Duration minute = Duration.ofMinutes(1);

        assertThatThrownBy(() -> new RefreshSettings(Duration.ZERO, minute, second, 1, minute, minute, minute))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RefreshSettings(minute, second, second, 1, minute, minute, minute))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RefreshSettings(second, minute, second, 0, minute, minute, minute))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLongerHotIntervalStretchesTheColdIntervalIfNeeded() {
        RefreshSettings defaults = RefreshSettings.defaults(); // hot every 20 s, cold every 5 minutes

        assertThat(defaults.withHotInterval(Duration.ofSeconds(5)).coldInterval()).isEqualTo(Duration.ofMinutes(5));

        RefreshSettings slow = defaults.withHotInterval(Duration.ofMinutes(10));
        assertThat(slow.hotInterval()).isEqualTo(Duration.ofMinutes(10));
        assertThat(slow.coldInterval()).isEqualTo(Duration.ofMinutes(10));
        assertThat(slow.maxPerRound()).isEqualTo(defaults.maxPerRound());
        assertThat(slow.staleAfter()).isEqualTo(defaults.staleAfter());
    }
}
