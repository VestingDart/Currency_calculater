package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.model.Quote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.ERROR;
import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

/**
 * The heart of the application: knows the latest price of every asset and how to get new ones.
 *
 * <h2>How a price is fetched</h2>
 * <ol>
 *   <li>For every asset, {@link ProviderChains} lists the providers in order of preference.</li>
 *   <li>Assets are grouped by their preferred provider, so that batch APIs get one request for
 *       many assets. All provider batches run in parallel on virtual threads.</li>
 *   <li>Assets that a provider could not price move on to the next provider of their chain
 *       ("fallback"), until a price is found or the chain is exhausted. A provider that fails
 *       several times in a row is skipped for a while ({@link ProviderHealth}) - but only for
 *       faults of the provider itself, not because it does not know one symbol.</li>
 *   <li>Every price is converted into US dollars (e.g. the DAX is quoted in EUR → multiply by the
 *       EUR/USD price) and stored as a {@link Quote}.</li>
 *   <li>Listeners (the live stream of the dashboard) are told which prices changed.</li>
 * </ol>
 *
 * <h2>Background refresh</h2>
 * A scheduler checks every few seconds which prices are due ({@link RefreshSettings}): assets
 * shown on the dashboard ("hot") are refreshed often, all others rarely, and nothing is fetched
 * while nobody uses the application.
 */
public final class MarketDataService implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(MarketDataService.class.getName());

    /** Maximum number of points sent to the dashboard for one chart. */
    private static final int MAX_CHART_POINTS = 1500;
    /** Maximum number of points kept per quote for sparklines. */
    private static final int MAX_SPARK_POINTS = 120;
    /** Upper bound for one provider batch, so a hanging API cannot block a refresh round forever. */
    private static final Duration BATCH_TIMEOUT = Duration.ofSeconds(90);

    private final AssetCatalog catalog;
    private final Map<String, MarketDataProvider> providers = new LinkedHashMap<>();
    private final Map<String, ProviderHealth> health = new ConcurrentHashMap<>();
    private final ProviderChains chains;
    private final RefreshSettings settings;
    private final Clock clock;
    private final Instant started;

    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    /** Deciding whether a fresh quote may replace the stored one and storing it is one step. */
    private final Object publishLock = new Object();
    private final Map<String, Instant> lastAttempt = new ConcurrentHashMap<>();
    private final Map<String, Instant> hotUntil = new ConcurrentHashMap<>();
    private final List<MarketListener> listeners = new CopyOnWriteArrayList<>();
    private final ExpiringCache<String, PriceSeries> usdSeriesCache;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    private volatile Instant lastActivity;
    private ScheduledExecutorService scheduler;

    public MarketDataService(AssetCatalog catalog, List<? extends MarketDataProvider> providerList,
                             ProviderChains chains, RefreshSettings settings, Clock clock) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.chains = Objects.requireNonNull(chains, "chains");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
        for (MarketDataProvider provider : providerList) {
            providers.put(provider.id(), provider);
            health.put(provider.id(), new ProviderHealth());
        }
        this.started = clock.instant();
        this.usdSeriesCache = new ExpiringCache<>(clock);
    }

    // ------------------------------------------------------------------------------------------
    // Accessors
    // ------------------------------------------------------------------------------------------

    public AssetCatalog catalog() {
        return catalog;
    }

    /** All registered providers in registration order. */
    public Collection<MarketDataProvider> providers() {
        return providers.values();
    }

    /**
     * Ids of the providers that are asked for the price of {@code asset}, best first: its fallback
     * chain without the providers that do not know the asset.
     */
    public List<String> quoteSources(Asset asset) {
        return chains.quoteChain(asset).stream()
                .map(providers::get)
                .filter(provider -> provider != null && provider.supportsQuotes(asset))
                .map(MarketDataProvider::id)
                .toList();
    }

    public RefreshSettings settings() {
        return settings;
    }

    public Instant started() {
        return started;
    }

    public Clock clock() {
        return clock;
    }

    /** The latest known quote of an asset (the US dollar is always known). */
    public Optional<Quote> quote(String code) {
        if (Asset.USD.equals(code)) {
            return Optional.of(Quote.usd(clock.instant()));
        }
        return Optional.ofNullable(quotes.get(code));
    }

    /** All currently known quotes keyed by asset code, in catalog order (USD included). */
    public Map<String, Quote> snapshot() {
        Map<String, Quote> snapshot = new LinkedHashMap<>();
        for (Asset asset : catalog.all()) {
            quote(asset.code()).ifPresent(q -> snapshot.put(asset.code(), q));
        }
        return snapshot;
    }

    /** Codes of all assets that have no price yet. */
    public List<String> missing() {
        return catalog.all().stream()
                .filter(a -> !a.isUsd() && !quotes.containsKey(a.code()))
                .map(Asset::code)
                .toList();
    }

    // ------------------------------------------------------------------------------------------
    // On-demand prices (command line, REST API)
    // ------------------------------------------------------------------------------------------

    /**
     * Returns a quote that is at most {@code maxAge} old, fetching it right now if necessary.
     * If fetching fails but an older quote exists, the older quote is returned.
     *
     * @throws DataUnavailableException if no price is known at all
     */
    public Quote freshQuote(Asset asset, Duration maxAge) {
        touch();
        if (asset.isUsd()) {
            return Quote.usd(clock.instant());
        }
        if (!isFresh(quotes.get(asset.code()), maxAge)) {
            refresh(List.of(asset));
        }
        return requireQuote(asset);
    }

    /** The price of {@code base} in {@code quote}, using quotes at most {@code maxAge} old. */
    public PairQuote pair(Asset base, Asset quote, Duration maxAge) {
        List<Asset> stale = new ArrayList<>();
        for (Asset asset : List.of(base, quote)) {
            if (!asset.isUsd() && !isFresh(quotes.get(asset.code()), maxAge)) {
                stale.add(asset);
            }
        }
        touch();
        if (!stale.isEmpty()) {
            refresh(stale);
        }
        return CrossRates.pair(requireQuote(base), requireQuote(quote));
    }

    private Quote requireQuote(Asset asset) {
        return quote(asset.code()).orElseThrow(() -> new DataUnavailableException("No price available for "
                + asset.code() + " right now - all data sources failed. Run the 'doctor' command or try again later."));
    }

    private boolean isFresh(Quote quote, Duration maxAge) {
        return quote != null && !quote.updatedAt().plus(maxAge).isBefore(clock.instant());
    }

    // ------------------------------------------------------------------------------------------
    // Fetching
    // ------------------------------------------------------------------------------------------

    /**
     * Fetches the given assets now (blocking) through their fallback chains and stores the results.
     *
     * @return the quotes that were stored by this call, keyed by asset code
     */
    public Map<String, Quote> refresh(Collection<Asset> requested) {
        Instant now = clock.instant();
        List<Asset> assets = requested.stream().filter(a -> !a.isUsd()).distinct().toList();
        if (assets.isEmpty()) {
            return Map.of();
        }
        assets.forEach(a -> lastAttempt.put(a.code(), now));

        Map<String, ProviderQuote> fetched = fetchWithFallback(assets);
        return publish(normalizeToUsd(fetched, true));
    }

    /** Walks the fallback chains, see the class comment. */
    private Map<String, ProviderQuote> fetchWithFallback(List<Asset> assets) {
        Map<String, ProviderQuote> results = new ConcurrentHashMap<>();
        Map<String, Integer> chainPosition = new HashMap<>();
        List<Asset> pending = new ArrayList<>(assets);

        while (!pending.isEmpty()) {
            Map<MarketDataProvider, List<Asset>> batches = new LinkedHashMap<>();
            for (Asset asset : pending) {
                MarketDataProvider next = nextQuoteProvider(asset, chainPosition);
                if (next != null) {
                    batches.computeIfAbsent(next, p -> new ArrayList<>()).add(asset);
                }
            }
            if (batches.isEmpty()) {
                break;
            }

            List<Future<?>> running = new ArrayList<>();
            batches.forEach((provider, batch) -> running.add(workers.submit(() -> runQuoteBatch(provider, batch, results))));
            for (Future<?> future : running) {
                awaitQuietly(future);
            }

            pending = batches.values().stream()
                    .flatMap(List::stream)
                    .filter(asset -> !results.containsKey(asset.code()))
                    .toList();
        }
        return results;
    }

    /**
     * The next provider of the asset's chain that supports it and is currently usable, or
     * {@code null} if the chain is exhausted. A lower-ranked provider is not used while we still
     * hold a recent quote from a better one - a 1-minute-old live price beats a daily fallback.
     */
    private MarketDataProvider nextQuoteProvider(Asset asset, Map<String, Integer> chainPosition) {
        List<String> chain = chains.quoteChain(asset);
        int position = chainPosition.getOrDefault(asset.code(), 0);
        Instant now = clock.instant();
        Quote existing = quotes.get(asset.code());
        int existingRank = existing == null ? Integer.MAX_VALUE : chain.indexOf(existing.source());
        boolean existingIsRecent = existing != null
                && existing.updatedAt().plus(settings.staleAfter()).isAfter(now);

        while (position < chain.size()) {
            int rank = position;
            MarketDataProvider provider = providers.get(chain.get(position));
            position++;
            if (provider == null || !provider.supportsQuotes(asset) || !isUsable(provider, now)) {
                continue;
            }
            if (existingIsRecent && existingRank >= 0 && existingRank < rank) {
                break; // keep the better quote we already have
            }
            chainPosition.put(asset.code(), position);
            return provider;
        }
        chainPosition.put(asset.code(), chain.size());
        return null;
    }

    private boolean isUsable(MarketDataProvider provider, Instant now) {
        return provider.cooldownUntil().isEmpty() && health.get(provider.id()).isAvailable(now);
    }

    private void runQuoteBatch(MarketDataProvider provider, List<Asset> batch, Map<String, ProviderQuote> results) {
        ProviderHealth providerHealth = health.get(provider.id());
        try {
            Map<String, ProviderQuote> got = provider.fetchQuotes(batch);
            boolean wasFailing = providerHealth.snapshot().consecutiveFailures() > 0;
            providerHealth.recordSuccess(clock.instant());
            if (wasFailing) {
                LOG.log(INFO, "{0} is working again", provider.displayName());
            }
            for (Asset asset : batch) {
                ProviderQuote quote = got.get(asset.code());
                if (quote != null) {
                    results.put(asset.code(), quote);
                }
            }
            LOG.log(DEBUG, "{0}: {1}/{2} prices", provider.id(), got.size(), batch.size());
        } catch (ProviderException e) {
            if (e.isProviderFault()) {
                recordFailure(provider, e.getMessage(), null);
            } else {
                // e.g. an unknown symbol: the assets simply move on to the next provider
                LOG.log(DEBUG, "{0} has no data for {1}: {2}", provider.id(), batch, e.getMessage());
            }
        } catch (RuntimeException e) {
            recordFailure(provider, "Unexpected error: " + e, e);
        }
    }

    private void recordFailure(MarketDataProvider provider, String message, Throwable error) {
        ProviderHealth providerHealth = health.get(provider.id());
        boolean firstFailure = providerHealth.snapshot().consecutiveFailures() == 0;
        providerHealth.recordFailure(clock.instant(), message);
        if (error != null) {
            LOG.log(WARNING, provider.displayName() + " failed unexpectedly", error);
        } else if (firstFailure) {
            LOG.log(WARNING, "{0} failed, using fallback sources: {1}", provider.displayName(), message);
        } else {
            LOG.log(DEBUG, "{0} failed again: {1}", provider.displayName(), message);
        }
    }

    private static void awaitQuietly(Future<?> future) {
        try {
            future.get(BATCH_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | java.util.concurrent.TimeoutException e) {
            LOG.log(WARNING, "A provider batch did not finish: {0}", e.toString());
            future.cancel(true);
        }
    }

    /**
     * Converts provider quotes into USD quotes. Prices in other currencies are multiplied with
     * the USD price of that currency (fetched on the fly if we do not know it yet).
     */
    private Map<String, Quote> normalizeToUsd(Map<String, ProviderQuote> fetched, boolean mayFetchCurrencies) {
        Instant now = clock.instant();
        Map<String, Quote> result = new LinkedHashMap<>();

        // Pass 1: prices that already are in USD.
        fetched.forEach((code, pq) -> {
            if (Asset.USD.equals(pq.currency())) {
                result.put(code, toUsdQuote(pq, 1.0, 1.0, now));
            }
        });

        // Pass 2: everything quoted in another currency (DAX in EUR, FTSE in GBP, ...).
        Map<String, Quote> fetchedNow = new HashMap<>(); // currencies fetched on the fly (null: failed)
        for (ProviderQuote pq : fetched.values()) {
            if (Asset.USD.equals(pq.currency())) {
                continue;
            }
            Quote fx = result.get(pq.currency());
            if (fx == null) {
                fx = quotes.get(pq.currency());
            }
            if (fx == null && mayFetchCurrencies) {
                // once per currency: the DAX and the Euro Stoxx 50 need the same euro
                if (!fetchedNow.containsKey(pq.currency())) {
                    fetchedNow.put(pq.currency(), fetchCurrency(pq.currency()));
                }
                fx = fetchedNow.get(pq.currency());
            }
            if (fx == null) {
                LOG.log(DEBUG, "Dropping {0}: no USD price for its currency {1}", pq.asset(), pq.currency());
                continue;
            }
            double previousFx = fx.previousUsd() != null ? fx.previousUsd() : fx.usd();
            result.put(pq.asset(), toUsdQuote(pq, fx.usd(), previousFx, now));
        }
        return result;
    }

    private Quote fetchCurrency(String currencyCode) {
        Optional<Asset> currency = catalog.find(currencyCode).filter(a -> a.category() == AssetCategory.FIAT);
        if (currency.isEmpty()) {
            return null;
        }
        lastAttempt.put(currency.get().code(), clock.instant()); // the scheduler need not fetch it again right away
        Map<String, Quote> fx = normalizeToUsd(fetchWithFallback(List.of(currency.get())), false);
        publish(fx);
        return fx.get(currency.get().code());
    }

    private static Quote toUsdQuote(ProviderQuote pq, double fxNow, double fxPrevious, Instant now) {
        Double previous = pq.previousClose() == null ? null : pq.previousClose() * fxPrevious;
        List<PricePoint> intraday = SeriesMath.downsample(SeriesMath.scale(pq.intraday(), fxNow), MAX_SPARK_POINTS);
        return new Quote(pq.asset(), pq.price() * fxNow, previous, pq.time(), pq.source(), pq.freshness(), now, intraday);
    }

    /**
     * Stores fresh quotes and tells the listeners which prices changed.
     *
     * @return the quotes that were stored - a quote that loses against the stored one (see
     *         {@link #mayReplace}) is not
     */
    private Map<String, Quote> publish(Map<String, Quote> fresh) {
        Map<String, Quote> stored = new LinkedHashMap<>();
        Map<String, Quote> changed = new LinkedHashMap<>();
        synchronized (publishLock) {
            Instant now = clock.instant();
            for (Quote quote : fresh.values()) {
                Quote old = quotes.get(quote.asset());
                if (old != null && !mayReplace(old, quote, now)) {
                    continue;
                }
                quotes.put(quote.asset(), quote);
                stored.put(quote.asset(), quote);
                if (old == null || old.usd() != quote.usd() || !Objects.equals(old.previousUsd(), quote.previousUsd())
                        || !old.source().equals(quote.source()) || !old.time().equals(quote.time())) {
                    changed.put(quote.asset(), quote);
                }
            }
        }
        if (changed.isEmpty()) {
            return stored;
        }
        for (MarketListener listener : listeners) {
            try {
                listener.quotesUpdated(changed);
            } catch (RuntimeException e) {
                LOG.log(WARNING, "Listener failed", e);
            }
        }
        return stored;
    }

    /**
     * Whether a fresh quote may replace the stored one. A background round and a request from the
     * dashboard can refresh the same asset at the same time and finish in any order, so a result
     * that arrives late must not overwrite a better one:
     * <ul>
     *   <li>an older price from the same provider never replaces a newer one, and</li>
     *   <li>a lower-ranked provider never replaces a better-ranked quote younger than
     *       {@code staleAfter} - the same rule as in {@link #nextQuoteProvider}.</li>
     * </ul>
     */
    private boolean mayReplace(Quote stored, Quote fresh, Instant now) {
        if (stored.source().equals(fresh.source())) {
            return !fresh.time().isBefore(stored.time());
        }
        List<String> chain = catalog.find(fresh.asset()).map(chains::quoteChain).orElse(List.of());
        int storedRank = chain.indexOf(stored.source());
        boolean storedIsRecent = stored.updatedAt().plus(settings.staleAfter()).isAfter(now);
        return !(storedIsRecent && storedRank >= 0 && storedRank < chain.indexOf(fresh.source()));
    }

    // ------------------------------------------------------------------------------------------
    // Background refresh
    // ------------------------------------------------------------------------------------------

    /** Starts the background refresh (idempotent). */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable ->
                Thread.ofPlatform().daemon().name("market-refresh").unstarted(runnable));
        scheduler.scheduleWithFixedDelay(this::refreshRound, 0, settings.tick().toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Remembers that somebody is using the app, which keeps the background refresh running. */
    public void touch() {
        lastActivity = clock.instant();
    }

    /** Marks assets as "on screen": they are refreshed every {@code hotInterval} for {@code hotTtl}. */
    public void markHot(Collection<Asset> assets) {
        touch();
        Instant until = clock.instant().plus(settings.hotTtl());
        for (Asset asset : assets) {
            hotUntil.put(asset.code(), until);
        }
    }

    public boolean isHot(String code) {
        Instant until = hotUntil.get(code);
        return until != null && until.isAfter(clock.instant());
    }

    public void addListener(MarketListener listener) {
        listeners.add(listener);
        touch();
    }

    public void removeListener(MarketListener listener) {
        listeners.remove(listener);
    }

    /** One scheduler tick: refresh whatever is due (package-private so tests can drive it). */
    void refreshRound() {
        try {
            List<Asset> due = dueAssets();
            if (!due.isEmpty()) {
                refresh(due);
            }
            if (!due.isEmpty()) {
                for (MarketListener listener : listeners) {
                    try {
                        listener.refreshFinished();
                    } catch (RuntimeException e) {
                        LOG.log(WARNING, "Listener failed", e);
                    }
                }
            }
        } catch (RuntimeException | Error e) {
            LOG.log(ERROR, "Refresh round failed", e);
        }
    }

    /** Assets whose refresh is due, most important first, at most {@code maxPerRound}. */
    List<Asset> dueAssets() {
        Instant now = clock.instant();
        boolean active = !listeners.isEmpty()
                || (lastActivity != null && lastActivity.plus(settings.idleAfter()).isAfter(now));
        List<Asset> due = new ArrayList<>();
        for (Asset asset : catalog.all()) {
            if (asset.isUsd()) {
                continue;
            }
            boolean hot = isHot(asset.code());
            if (!active && !hot) {
                continue;
            }
            Instant last = lastAttempt.get(asset.code());
            Duration interval = hot ? settings.hotInterval() : settings.coldInterval();
            if (last == null || !now.isBefore(last.plus(interval))) {
                due.add(asset);
            }
        }
        due.sort(Comparator
                .comparing((Asset a) -> !isHot(a.code()))                 // on-screen assets first
                .thenComparing(a -> lastAttempt.containsKey(a.code()))    // then never fetched
                .thenComparing(a -> a.category() != AssetCategory.FIAT)  // currencies are needed to convert others
                .thenComparing(a -> lastAttempt.getOrDefault(a.code(), Instant.EPOCH)));
        return due.size() <= settings.maxPerRound() ? due : List.copyOf(due.subList(0, settings.maxPerRound()));
    }

    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        workers.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------
    // History
    // ------------------------------------------------------------------------------------------

    /**
     * Price history of {@code base} in {@code quote}.
     *
     * @throws DataUnavailableException if no provider has a history for one of the two assets
     */
    public PairHistory history(Asset base, Asset quote, HistoryRange range) {
        touch();
        if (base.code().equals(quote.code())) {
            throw new IllegalArgumentException("Base and quote are the same asset: " + base.code());
        }
        PriceSeries baseUsd = base.isUsd() ? null : usdSeries(base, range);
        PriceSeries quoteUsd = quote.isUsd() ? null : usdSeries(quote, range);

        List<PricePoint> points;
        boolean intraday;
        if (quoteUsd == null) {
            points = baseUsd.points();
            intraday = baseUsd.intraday();
        } else if (baseUsd == null) {
            points = SeriesMath.invert(quoteUsd.points());
            intraday = quoteUsd.intraday();
        } else {
            points = SeriesMath.divide(baseUsd.points(), baseUsd.intraday(), quoteUsd.points(), quoteUsd.intraday());
            intraday = baseUsd.intraday() && quoteUsd.intraday();
        }

        String baseSource = baseUsd == null ? "fixed" : baseUsd.source();
        String quoteSource = quoteUsd == null ? "fixed" : quoteUsd.source();
        points = appendLivePoint(points, base, quote, baseSource, quoteSource);
        points = SeriesMath.downsample(points, MAX_CHART_POINTS);
        if (points.size() < 2) {
            throw new DataUnavailableException("Not enough history for " + base.code() + "/" + quote.code());
        }
        return new PairHistory(base.code(), quote.code(), range, intraday, points, List.of(baseSource, quoteSource));
    }

    /** History of one asset in USD, from the first provider of its history chain that delivers. */
    private PriceSeries usdSeries(Asset asset, HistoryRange range) {
        try {
            return usdSeriesCache.get(asset.code() + "|" + range, range.cacheTtl(), () -> loadUsdSeries(asset, range));
        } catch (DataUnavailableException e) {
            throw e;
        } catch (Exception e) {
            throw new DataUnavailableException("History for " + asset.code() + " failed: " + e.getMessage());
        }
    }

    private PriceSeries loadUsdSeries(Asset asset, HistoryRange range) {
        List<String> errors = new ArrayList<>();
        for (String providerId : chains.historyChain(asset)) {
            MarketDataProvider provider = providers.get(providerId);
            if (provider == null || !provider.supportsHistory(asset, range) || !isUsable(provider, clock.instant())) {
                continue;
            }
            try {
                PriceSeries series = provider.fetchHistory(asset, range);
                health.get(provider.id()).recordSuccess(clock.instant());
                if (series.isEmpty()) {
                    errors.add(provider.displayName() + ": empty");
                    continue;
                }
                if (Asset.USD.equals(series.currency())) {
                    return series;
                }
                PriceSeries converted = convertSeriesToUsd(series, range);
                if (converted != null) {
                    return converted;
                }
                errors.add(provider.displayName() + ": cannot convert " + series.currency() + " to USD");
            } catch (ProviderException e) {
                if (e.isProviderFault()) {
                    recordFailure(provider, e.getMessage(), null); // "no history for X" is no fault
                }
                errors.add(e.getMessage());
            } catch (DataUnavailableException e) {
                // The history of the currency needed for the conversion is missing - not this provider's fault.
                errors.add(e.getMessage());
            } catch (RuntimeException e) {
                recordFailure(provider, "Unexpected error: " + e, e);
                errors.add(e.toString());
            }
        }
        throw new DataUnavailableException("No price history available for " + asset.code() + " (" + range.label() + ")"
                + (errors.isEmpty() ? "" : ": " + String.join("; ", errors)));
    }

    private PriceSeries convertSeriesToUsd(PriceSeries series, HistoryRange range) {
        Optional<Asset> currency = catalog.find(series.currency()).filter(a -> a.category() == AssetCategory.FIAT);
        if (currency.isEmpty() || currency.get().isUsd()) {
            return null;
        }
        PriceSeries fx = usdSeries(currency.get(), range);
        List<PricePoint> points = SeriesMath.multiply(series.points(), series.intraday(), fx.points(), fx.intraday());
        return new PriceSeries(series.asset(), Asset.USD, points, series.source(), series.intraday() && fx.intraday());
    }

    /** Lets the chart end at the current live price - but only if the live price comes from the same sources. */
    private List<PricePoint> appendLivePoint(List<PricePoint> points, Asset base, Asset quote,
                                             String baseSource, String quoteSource) {
        if (points.isEmpty()) {
            return points;
        }
        Optional<Quote> baseQuote = quote(base.code());
        Optional<Quote> quoteQuote = quote(quote.code());
        if (baseQuote.isEmpty() || quoteQuote.isEmpty()
                || !sameSource(baseQuote.get(), baseSource) || !sameSource(quoteQuote.get(), quoteSource)) {
            return points;
        }
        PairQuote live = CrossRates.pair(baseQuote.get(), quoteQuote.get());
        long liveTime = Math.max(observedAt(baseQuote.get()), observedAt(quoteQuote.get()));
        if (liveTime <= points.getLast().time()) {
            return points;
        }
        List<PricePoint> extended = new ArrayList<>(points);
        extended.add(new PricePoint(liveTime, live.rate()));
        return extended;
    }

    private static boolean sameSource(Quote quote, String source) {
        return quote.asset().equals(Asset.USD) || quote.source().equals(source);
    }

    /**
     * When the price of one leg was observed, in epoch milliseconds. The dollar's quote is made on
     * the spot with the current time, so it must not count: otherwise the chart of XAU/USD would
     * show Friday's close as a price of Saturday noon.
     */
    private static long observedAt(Quote quote) {
        return quote.asset().equals(Asset.USD) ? Long.MIN_VALUE : quote.time().toEpochMilli();
    }

    // ------------------------------------------------------------------------------------------
    // Status
    // ------------------------------------------------------------------------------------------

    /** Health of every provider, for the dashboard's "data sources" panel and the doctor command. */
    public List<ProviderStatus> providerStatus() {
        Instant now = clock.instant();
        List<ProviderStatus> result = new ArrayList<>();
        for (MarketDataProvider provider : providers.values()) {
            ProviderHealth providerHealth = health.get(provider.id());
            Optional<Instant> cooldown = provider.cooldownUntil();
            ProviderHealth.Snapshot snapshot = providerHealth.snapshot();
            result.add(new ProviderStatus(provider.id(), provider.displayName(), provider.website(),
                    providerHealth.state(now, cooldown.isPresent()), snapshot, cooldown.orElse(null)));
        }
        return result;
    }

    /** Status of one provider. */
    public record ProviderStatus(String id, String name, String website, ProviderHealth.State state,
                                 ProviderHealth.Snapshot counters, Instant cooldownUntil) {
    }
}
