package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.util.Amounts;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Checks every data source with a few real requests and prints what works. Useful because free
 * market data APIs change, rate-limit or are blocked by some networks.
 */
public final class Doctor {

    /** Assets used as samples, in this order; each provider is tested with the ones it supports. */
    static final List<String> SAMPLES = List.of("EUR", "XAU", "BTC", "BRENT", "SPX");
    private static final int MAX_SAMPLES = 3;
    private static final long TIMEOUT_SECONDS = 45;

    private final AssetCatalog catalog;
    private final Terminal term;

    public Doctor(AssetCatalog catalog, Terminal term) {
        this.catalog = catalog;
        this.term = term;
    }

    /** Result of checking one provider. */
    record Check(MarketDataProvider provider, boolean ok, long millis, String details) {
    }

    /** Tests all providers in parallel and prints the results in a fixed order. */
    public int run(Collection<MarketDataProvider> providers) {
        term.println();
        term.println(term.bold("Checking the data sources") + term.dim("  (a few requests to each, this may take a moment)"));
        term.println();
        List<Check> checks = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Check>> futures = new ArrayList<>();
            for (MarketDataProvider provider : providers) {
                futures.add(executor.submit(() -> check(provider)));
            }
            int nameWidth = providers.stream().mapToInt(p -> p.displayName().length()).max().orElse(20) + 2;
            int i = 0;
            for (MarketDataProvider provider : providers) {
                Check check = await(futures.get(i++), provider);
                checks.add(check);
                print(check, nameWidth);
            }
            executor.shutdownNow();
        }
        long working = checks.stream().filter(Check::ok).count();
        term.println();
        if (working == checks.size()) {
            term.println(term.green("All " + working + " data sources work."));
            return Cli.OK;
        }
        if (working == 0) {
            term.println(term.red("No data source could be reached.") + " Check your internet connection, firewall or proxy.");
            term.println(term.dim("You can still try the dashboard with simulated prices: --demo"));
            return Cli.FAILED;
        }
        term.println(term.yellow(working + " of " + checks.size() + " data sources work.")
                + " The others are skipped automatically; prices then come from the next source in line.");
        return Cli.OK;
    }

    private Check await(Future<Check> future, MarketDataProvider provider) {
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new Check(provider, false, TIMEOUT_SECONDS * 1000, "no answer within " + TIMEOUT_SECONDS + " s");
        } catch (ExecutionException e) {
            return new Check(provider, false, 0, String.valueOf(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Check(provider, false, 0, "interrupted");
        }
    }

    Check check(MarketDataProvider provider) {
        List<Asset> samples = SAMPLES.stream()
                .map(catalog::find)
                .flatMap(java.util.Optional::stream)
                .filter(provider::supportsQuotes)
                .limit(MAX_SAMPLES)
                .toList();
        if (samples.isEmpty()) {
            samples = catalog.all().stream().filter(provider::supportsQuotes).limit(1).toList();
        }
        if (samples.isEmpty()) {
            return new Check(provider, false, 0, "supports none of the catalog's assets");
        }
        long start = System.nanoTime();
        try {
            Map<String, ProviderQuote> quotes = provider.fetchQuotes(samples);
            long millis = (System.nanoTime() - start) / 1_000_000;
            List<String> parts = new ArrayList<>();
            for (Asset asset : samples) {
                ProviderQuote quote = quotes.get(asset.code());
                parts.add(quote == null
                        ? asset.code() + " missing"
                        : asset.code() + " " + Amounts.format(quote.price()) + " " + quote.currency());
            }
            if (quotes.isEmpty()) {
                return new Check(provider, false, millis, "answered, but without prices");
            }
            history(provider, samples).ifPresent(parts::add);
            return new Check(provider, true, millis, String.join(", ", parts));
        } catch (ProviderException e) {
            long millis = (System.nanoTime() - start) / 1_000_000;
            return new Check(provider, false, millis, e.getMessage());
        } catch (RuntimeException e) {
            long millis = (System.nanoTime() - start) / 1_000_000;
            return new Check(provider, false, millis, "unexpected error: " + e);
        }
    }

    private java.util.Optional<String> history(MarketDataProvider provider, List<Asset> samples) {
        for (Asset asset : samples) {
            if (provider.supportsHistory(asset, HistoryRange.M1)) {
                try {
                    PriceSeries series = provider.fetchHistory(asset, HistoryRange.M1);
                    return java.util.Optional.of("1M chart: " + series.points().size() + " points");
                } catch (ProviderException | RuntimeException e) {
                    return java.util.Optional.of("1M chart failed: " + e.getMessage());
                }
            }
        }
        return java.util.Optional.empty();
    }

    private void print(Check check, int nameWidth) {
        String status = check.ok() ? term.green("OK  ") : term.red("FAIL");
        String time = Terminal.padLeft(String.format(java.util.Locale.US, "%,d ms", check.millis()), 9);
        term.println("  " + Terminal.padRight(check.provider().displayName(), nameWidth) + status + " " + term.dim(time)
                + "  " + (check.ok() ? check.details() : term.yellow(check.details())));
    }
}
