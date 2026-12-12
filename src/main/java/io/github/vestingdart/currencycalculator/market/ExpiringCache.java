package io.github.vestingdart.currencycalculator.market;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

/**
 * A tiny cache whose entries expire after a time-to-live.
 *
 * <p>Two things make it more useful than a plain map:
 * <ol>
 *   <li>If several threads ask for the same missing key at the same time (the dashboard loads six
 *       watchlist charts at once), the value is loaded only once and shared.</li>
 *   <li>Failures are not cached - the next call tries again.</li>
 * </ol>
 */
final class ExpiringCache<K, V> {

    /** Something that loads a value and may fail. */
    @FunctionalInterface
    interface Loader<V> {
        V load() throws Exception;
    }

    private record Entry<V>(CompletableFuture<V> value, Instant expiresAt) {
    }

    private static final int CLEANUP_THRESHOLD = 512;

    private final ConcurrentHashMap<K, Entry<V>> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    ExpiringCache(Clock clock) {
        this.clock = clock;
    }

    /**
     * Returns the cached value or loads it.
     *
     * @throws Exception whatever the loader threw (unwrapped)
     */
    V get(K key, Duration ttl, Loader<V> loader) throws Exception {
        Instant now = clock.instant();
        Entry<V> fresh = new Entry<>(new CompletableFuture<>(), now.plus(ttl));
        Entry<V> current = entries.compute(key, (k, old) ->
                old != null && (!old.value().isDone() || now.isBefore(old.expiresAt())) ? old : fresh);

        if (current != fresh) {
            return await(current.value());
        }
        try {
            V value = loader.load();
            fresh.value().complete(value);
            cleanupIfLarge(now);
            return value;
        } catch (Exception | Error e) {
            fresh.value().completeExceptionally(e);
            entries.remove(key, fresh);
            throw e;
        }
    }

    /** Removes everything. */
    void clear() {
        entries.clear();
    }

    private static <V> V await(CompletableFuture<V> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private void cleanupIfLarge(Instant now) {
        if (entries.size() > CLEANUP_THRESHOLD) {
            entries.entrySet().removeIf(e -> e.getValue().value().isDone() && !now.isBefore(e.getValue().expiresAt()));
        }
    }
}
