package io.github.vestingdart.currencycalculator;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.cli.CommandLine.UsageException;
import io.github.vestingdart.currencycalculator.config.AppConfig;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which data sources the configuration starts. Nothing is fetched, so the tests stay offline. */
class MarketSetupTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final AppConfig DEFAULTS = AppConfig.defaults();

    private final List<MarketDataService> markets = new ArrayList<>();

    @AfterEach
    void closeMarkets() {
        markets.forEach(MarketDataService::close);
    }

    private MarketDataService create(AppConfig config) throws UsageException {
        MarketDataService market = MarketSetup.create(config, CATALOG, MutableClock.atNoon());
        markets.add(market);
        return market;
    }

    private static List<String> providerIds(MarketDataService market) {
        return market.providers().stream().map(MarketDataProvider::id).toList();
    }

    @Test
    void listsTheLiveDataSourcesBestFirst() {
        assertThat(MarketSetup.liveProviderIds())
                .containsExactly("yahoo", "frankfurter", "goldapi", "coingecko", "coinbase", "currencyapi");
    }

    @Test
    void theDemoUsesOnlySimulatedPricesAndRefreshesQuickly() throws UsageException {
        MarketDataService market = create(DEFAULTS.withDemo(true));

        assertThat(providerIds(market)).containsExactly("demo");
        RefreshSettings refresh = market.settings();
        assertThat(refresh.hotInterval()).isEqualTo(Duration.ofSeconds(5));
        assertThat(refresh.coldInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(refresh.maxPerRound()).isEqualTo(100);
    }

    @Test
    void theDemoFollowsAChosenRefreshInterval() throws UsageException {
        MarketDataService market = create(DEFAULTS.withDemo(true).withHotRefresh(Duration.ofSeconds(2)));

        assertThat(market.settings().hotInterval()).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void liveModeUsesEveryDataSourceThatIsNotDisabled() throws UsageException {
        assertThat(providerIds(create(DEFAULTS)))
                .containsExactly("yahoo", "frankfurter", "goldapi", "coingecko", "coinbase", "currencyapi");
        assertThat(providerIds(create(DEFAULTS.withDisabledProviders(List.of("yahoo", "coinbase")))))
                .containsExactly("frankfurter", "goldapi", "coingecko", "currencyapi");
    }

    @Test
    void liveModeRefreshesAsConfigured() throws UsageException {
        assertThat(create(DEFAULTS).settings().hotInterval()).isEqualTo(Duration.ofSeconds(20));

        RefreshSettings slow = create(DEFAULTS.withHotRefresh(Duration.ofMinutes(10))).settings();
        assertThat(slow.hotInterval()).isEqualTo(Duration.ofMinutes(10));
        assertThat(slow.coldInterval()).isEqualTo(Duration.ofMinutes(10)); // never more often than the hot ones
    }

    @Test
    void refusesUnknownOrAllDisabledDataSources() {
        assertThatThrownBy(() -> create(DEFAULTS.withDisabledProviders(List.of("yahoo", "nope"))))
                .isInstanceOf(UsageException.class)
                .hasMessage("Unknown data source 'nope' in --disable. Known sources: "
                        + "yahoo, frankfurter, goldapi, coingecko, coinbase, currencyapi.");
        assertThatThrownBy(() -> create(DEFAULTS.withDemo(true).withDisabledProviders(List.of("nope"))))
                .as("a typo is reported in demo mode, too")
                .isInstanceOf(UsageException.class)
                .hasMessageStartingWith("Unknown data source 'nope' in --disable.");
        assertThatThrownBy(() -> create(DEFAULTS.withDisabledProviders(MarketSetup.liveProviderIds())))
                .isInstanceOf(UsageException.class)
                .hasMessage("All data sources are disabled. Remove some --disable options or use --demo.");
    }
}
