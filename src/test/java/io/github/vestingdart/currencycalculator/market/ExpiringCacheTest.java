package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Time-to-live, one shared load for concurrent callers, and no caching of failures. */
class ExpiringCacheTest {

    private static final Duration TTL = Duration.ofMinutes(1);

    private final MutableClock clock = MutableClock.atNoon();
    private final ExpiringCache<String, String> cache = new ExpiringCache<>(clock);
    private final AtomicInteger loads = new AtomicInteger();

    /** A loader that counts its calls and returns "value 1", "value 2", ... */
    private String load() {
        return "value " + loads.incrementAndGet();
    }

    /** A loader that signals {@code loading} and then waits for {@code release} before it returns. */
    private ExpiringCache.Loader<String> slowLoader(CountDownLatch loading, CountDownLatch release) {
        return () -> {
            int number = loads.incrementAndGet();
            loading.countDown();
            release.await(5, SECONDS);
            return "value " + number;
        };
    }

    @Test
    void aValueIsLoadedOnceAndReusedUntilItsTtlIsOver() throws Exception {
        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("value 1");

        clock.advance(TTL.minusMillis(1));
        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("value 1");

        clock.advance(Duration.ofMillis(1)); // exactly one TTL after loading: expired
        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("value 2");
    }

    @Test
    void everyKeyHasItsOwnValue() throws Exception {
        cache.get("gold", TTL, () -> "gold");
        cache.get("silver", TTL, () -> "silver");

        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("gold");
        assertThat(cache.get("silver", TTL, this::load)).isEqualTo("silver");
        assertThat(loads).hasValue(0);
    }

    @Test
    void failuresAreNotCached() throws Exception {
        IOException failure = new IOException("HTTP 500");

        assertThatThrownBy(() -> cache.get("gold", TTL, () -> {
            throw failure;
        })).isSameAs(failure); // the loader's own exception, not wrapped

        // The next call tries again at once - there is no TTL to wait for.
        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("value 1");
    }

    @Test
    void clearForgetsEverything() throws Exception {
        cache.get("gold", TTL, this::load);
        cache.clear();

        assertThat(cache.get("gold", TTL, this::load)).isEqualTo("value 2");
    }

    @Test
    void callersThatArriveDuringALoadWaitForItInsteadOfLoadingAgain() throws Exception {
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExpiringCache.Loader<String> loader = slowLoader(loading, release);

        Background<String> first = Background.start(() -> cache.get("gold", TTL, loader));
        assertThat(loading.await(5, SECONDS)).isTrue(); // the first caller is loading now
        List<Background<String>> others = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Background<String> other = Background.start(() -> cache.get("gold", TTL, loader));
            other.awaitBlocked();
            others.add(other);
        }
        release.countDown();

        assertThat(first.result()).isEqualTo("value 1");
        for (Background<String> other : others) {
            assertThat(other.result()).isEqualTo("value 1");
        }
        assertThat(loads).hasValue(1);
    }

    @Test
    void aLoadThatTakesLongerThanTheTtlIsStillShared() throws Exception {
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExpiringCache.Loader<String> loader = slowLoader(loading, release);

        Background<String> first = Background.start(() -> cache.get("gold", TTL, loader));
        assertThat(loading.await(5, SECONDS)).isTrue();
        clock.advance(TTL.multipliedBy(2)); // the load is slow ...
        Background<String> second = Background.start(() -> cache.get("gold", TTL, loader));
        second.awaitBlocked();
        release.countDown();

        assertThat(first.result()).isEqualTo("value 1");
        assertThat(second.result()).isEqualTo("value 1"); // ... but nobody starts a second one
        assertThat(loads).hasValue(1);
    }

    @Test
    void waitingCallersGetTheSameFailureAndTheNextCallTriesAgain() throws Exception {
        IOException failure = new IOException("HTTP 500");
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExpiringCache.Loader<String> failingLoader = () -> {
            loads.incrementAndGet();
            loading.countDown();
            release.await(5, SECONDS);
            throw failure;
        };

        Background<String> first = Background.start(() -> cache.get("gold", TTL, failingLoader));
        assertThat(loading.await(5, SECONDS)).isTrue();
        Background<String> second = Background.start(() -> cache.get("gold", TTL, failingLoader));
        second.awaitBlocked();
        release.countDown();

        assertThatThrownBy(first::result).isSameAs(failure);
        assertThatThrownBy(second::result).isSameAs(failure);
        assertThat(loads).hasValue(1);
        assertThat(cache.get("gold", TTL, () -> "recovered")).isEqualTo("recovered");
    }

    /** Runs a call on its own thread, so that a test can let it block and look at it. */
    private static final class Background<T> {

        private final FutureTask<T> task;
        private final Thread thread;

        private Background(Callable<T> call) {
            task = new FutureTask<>(call);
            thread = Thread.ofPlatform().daemon().start(task);
        }

        static <T> Background<T> start(Callable<T> call) {
            return new Background<>(call);
        }

        /** Waits until the call is blocked - e.g. waiting for a value that another thread loads. */
        void awaitBlocked() throws InterruptedException {
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.TIMED_WAITING) {
                if (thread.getState() == Thread.State.TERMINATED) {
                    throw new AssertionError("The call finished without waiting");
                }
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("The call never blocked, its thread is " + thread.getState());
                }
                Thread.sleep(1);
            }
        }

        /** The value the call returned, or the exception it threw. */
        T result() throws Exception {
            try {
                return task.get(5, SECONDS);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Exception cause) {
                    throw cause;
                }
                throw e;
            }
        }
    }
}
