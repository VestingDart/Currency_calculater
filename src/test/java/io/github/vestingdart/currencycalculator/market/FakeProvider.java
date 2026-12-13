package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A {@link MarketDataProvider} for the service tests: everything happens in memory, no HTTP.
 *
 * <ul>
 *   <li>Quotes: it supports every asset (unless told otherwise with {@link #notSupporting}), but only
 *       answers for assets it has a price for - like a real API that does not know a symbol.</li>
 *   <li>History: it supports exactly the assets it has a series for.</li>
 *   <li>{@link #failing} makes every call throw a {@link ProviderException} (like an HTTP error),
 *       {@link #answeringNoData} one that is no fault of the provider (like an unknown symbol),
 *       {@link #crashing} an unexpected {@link IllegalStateException} (like a bug in the provider).</li>
 *   <li>Every call is recorded, so tests can check who was asked for what.</li>
 * </ul>
 */
final class FakeProvider implements MarketDataProvider {

    /** When the default prices were "observed" - one minute before {@link TestMarket#NOON}. */
    static final Instant OBSERVED = TestMarket.NOON.minusSeconds(60);

    private final String id;
    private final Map<String, ProviderQuote> prices = new ConcurrentHashMap<>();
    private final Map<String, PriceSeries> histories = new ConcurrentHashMap<>();
    private final Set<String> unsupported = ConcurrentHashMap.newKeySet();
    private final List<List<String>> quoteRequests = new CopyOnWriteArrayList<>();
    private final List<String> historyRequests = new CopyOnWriteArrayList<>();
    private volatile String failure;
    private volatile boolean failureIsNoData;
    private volatile boolean crashing;
    private volatile Instant cooldownUntil;
    private volatile Runnable beforeEachFetch = () -> { };

    FakeProvider(String id) {
        this.id = id;
    }

    // ---------------------------------------------------------------- set-up

    /** Answers {@code usd} for the asset, observed at {@link #OBSERVED}, without a previous close. */
    FakeProvider price(String asset, double usd) {
        return price(asset, usd, OBSERVED);
    }

    /** Answers {@code usd} for the asset, observed at {@code time}, without a previous close. */
    FakeProvider price(String asset, double usd, Instant time) {
        return price(new ProviderQuote(asset, usd, null, Asset.USD, time, id, Freshness.LIVE));
    }

    /** Answers exactly this quote (its source should be this provider's id). */
    FakeProvider price(ProviderQuote quote) {
        prices.put(quote.asset(), quote);
        return this;
    }

    /** Has this US-dollar history for the asset. */
    FakeProvider history(String asset, boolean intraday, List<PricePoint> points) {
        return history(new PriceSeries(asset, Asset.USD, points, id, intraday));
    }

    /** Has exactly this history (its currency may be other than USD). */
    FakeProvider history(PriceSeries series) {
        histories.put(series.asset(), series);
        return this;
    }

    /** From now on every call throws a {@link ProviderException} with this message. */
    FakeProvider failing(String message) {
        failure = message;
        failureIsNoData = false;
        return this;
    }

    /** From now on every call throws {@link ProviderException#noData}: the API works, but has nothing. */
    FakeProvider answeringNoData(String message) {
        failure = message;
        failureIsNoData = true;
        return this;
    }

    /** From now on every call throws an unexpected {@link IllegalStateException}. */
    FakeProvider crashing() {
        crashing = true;
        return this;
    }

    /** Undoes {@link #failing}, {@link #answeringNoData} and {@link #crashing}. */
    FakeProvider working() {
        failure = null;
        crashing = false;
        return this;
    }

    /** Pretends the API answered HTTP 429 and asked us to wait until {@code until} ({@code null}: no wait). */
    FakeProvider coolingDownUntil(Instant until) {
        cooldownUntil = until;
        return this;
    }

    /** {@link #supportsQuotes} answers {@code false} for this asset. */
    FakeProvider notSupporting(String asset) {
        unsupported.add(asset);
        return this;
    }

    /** Runs {@code action} at the start of every {@code fetchQuotes} call, e.g. to hold the call on a latch. */
    FakeProvider beforeEachFetch(Runnable action) {
        beforeEachFetch = action;
        return this;
    }

    // ---------------------------------------------------------------- inspection

    /** The asset codes of every {@code fetchQuotes} call, in call order. */
    List<List<String>> quoteRequests() {
        return List.copyOf(quoteRequests);
    }

    /** Every {@code fetchHistory} call as "CODE RANGE", e.g. {@code "XAU 1D"}. */
    List<String> historyRequests() {
        return List.copyOf(historyRequests);
    }

    // ---------------------------------------------------------------- MarketDataProvider

    @Override
    public String id() {
        return id;
    }

    @Override
    public String displayName() {
        return "Fake " + id;
    }

    @Override
    public String website() {
        return "https://example.org/" + id;
    }

    @Override
    public boolean supportsQuotes(Asset asset) {
        return !unsupported.contains(asset.code());
    }

    @Override
    public boolean supportsHistory(Asset asset, HistoryRange range) {
        return histories.containsKey(asset.code());
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        quoteRequests.add(assets.stream().map(Asset::code).toList());
        beforeEachFetch.run();
        throwIfBroken();
        Map<String, ProviderQuote> answer = new HashMap<>();
        for (Asset asset : assets) {
            ProviderQuote quote = prices.get(asset.code());
            if (quote != null) {
                answer.put(asset.code(), quote);
            }
        }
        return answer;
    }

    @Override
    public PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException {
        historyRequests.add(asset.code() + " " + range.label());
        throwIfBroken();
        return histories.get(asset.code()); // present: supportsHistory() said so
    }

    @Override
    public Optional<Instant> cooldownUntil() {
        return Optional.ofNullable(cooldownUntil);
    }

    private void throwIfBroken() throws ProviderException {
        if (crashing) {
            throw new IllegalStateException("bug in " + id);
        }
        String message = failure;
        if (message != null) {
            throw failureIsNoData ? ProviderException.noData(id, message) : new ProviderException(id, message);
        }
    }
}
