package io.github.vestingdart.currencycalculator;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.cli.CommandLine.UsageException;
import io.github.vestingdart.currencycalculator.config.AppConfig;
import io.github.vestingdart.currencycalculator.config.AppInfo;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.JdkHttpFetcher;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.ProviderChains;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.provider.coinbase.CoinbaseProvider;
import io.github.vestingdart.currencycalculator.provider.coingecko.CoinGeckoProvider;
import io.github.vestingdart.currencycalculator.provider.currencyapi.CurrencyApiProvider;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import io.github.vestingdart.currencycalculator.provider.frankfurter.FrankfurterProvider;
import io.github.vestingdart.currencycalculator.provider.goldapi.GoldApiProvider;
import io.github.vestingdart.currencycalculator.provider.yahoo.YahooFinanceProvider;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Builds the market data service with the providers the configuration asks for. */
final class MarketSetup {

    private MarketSetup() {
    }

    /** Ids of all live data providers, best first. */
    static List<String> liveProviderIds() {
        HttpFetcher unused = (uri, headers) -> {
            throw new UnsupportedOperationException("only used to list the ids");
        };
        return List.copyOf(liveProviders(null, unused, Clock.systemUTC()).keySet());
    }

    static MarketDataService create(AppConfig config, AssetCatalog catalog, Clock clock) throws UsageException {
        // Checked in demo mode, too: a typo should not wait to show up until the live run.
        List<String> known = liveProviderIds();
        for (String id : config.disabledProviders()) {
            if (!known.contains(id)) {
                throw new UsageException("Unknown data source '" + id + "' in --disable. Known sources: "
                        + String.join(", ", known) + ".");
            }
        }
        if (config.demo()) {
            RefreshSettings demoRefresh = new RefreshSettings(Duration.ofSeconds(5), Duration.ofMinutes(1),
                    Duration.ofSeconds(1), 100, Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(15));
            if (config.hotRefresh() != null && !config.hotRefresh().equals(AppConfig.defaults().hotRefresh())) {
                demoRefresh = demoRefresh.withHotInterval(config.hotRefresh());
            }
            return new MarketDataService(catalog, List.of(new DemoProvider(clock)),
                    ProviderChains.only(DemoProvider.ID), demoRefresh, clock);
        }

        HttpFetcher http = JdkHttpFetcher.withDefaults(AppInfo.version());
        Map<String, Supplier<MarketDataProvider>> available = liveProviders(config.coingeckoApiKey(), http, clock);
        List<MarketDataProvider> providers = new ArrayList<>();
        available.forEach((id, factory) -> {
            if (!config.disabledProviders().contains(id)) {
                providers.add(factory.get());
            }
        });
        if (providers.isEmpty()) {
            throw new UsageException("All data sources are disabled. Remove some --disable options or use --demo.");
        }
        RefreshSettings refresh = RefreshSettings.defaults().withHotInterval(config.hotRefresh());
        return new MarketDataService(catalog, providers, ProviderChains.defaults().without(config.disabledProviders()),
                refresh, clock);
    }

    /** Factories for every live provider, in the order they are shown in the status panel. */
    private static Map<String, Supplier<MarketDataProvider>> liveProviders(String coingeckoApiKey, HttpFetcher http,
                                                                           Clock clock) {
        Map<String, Supplier<MarketDataProvider>> factories = new LinkedHashMap<>();
        factories.put(YahooFinanceProvider.ID, () -> new YahooFinanceProvider(http, clock));
        factories.put(FrankfurterProvider.ID, () -> new FrankfurterProvider(http, clock));
        factories.put(GoldApiProvider.ID, () -> new GoldApiProvider(http, clock));
        factories.put(CoinGeckoProvider.ID, () -> new CoinGeckoProvider(http, clock, coingeckoApiKey));
        factories.put(CoinbaseProvider.ID, () -> new CoinbaseProvider(http, clock));
        factories.put(CurrencyApiProvider.ID, () -> new CurrencyApiProvider(http, clock));
        return factories;
    }
}
