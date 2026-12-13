package io.github.vestingdart.currencycalculator.http;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The token bucket, driven by a fake nano clock that only moves when the test says so. */
class RateLimiterTest {

    /** Stands in for {@code System.nanoTime()}. */
    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);

    private RateLimiter limiter(double permitsPerSecond, int burst) {
        return new RateLimiter(permitsPerSecond, burst, nanos::get);
    }

    private void advance(Duration duration) {
        nanos.addAndGet(duration.toNanos());
    }

    @Test
    void aNewLimiterAllowsAFullBurst() {
        RateLimiter limiter = limiter(1, 3);

        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isFalse();
    }

    @Test
    void tokensComeBackAtTheConfiguredRate() {
        RateLimiter limiter = limiter(2, 1); // one token every 500 ms
        assertThat(limiter.tryAcquire()).isTrue();

        advance(Duration.ofMillis(499));
        assertThat(limiter.tryAcquire()).isFalse();

        advance(Duration.ofMillis(2));
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isFalse();
    }

    @Test
    void slowRatesWorkToo() {
        RateLimiter limiter = limiter(5.0 / 60, 1); // 5 requests per minute: one every 12 s
        assertThat(limiter.tryAcquire()).isTrue();

        advance(Duration.ofMillis(11_900));
        assertThat(limiter.tryAcquire()).isFalse();

        advance(Duration.ofMillis(200));
        assertThat(limiter.tryAcquire()).isTrue();
    }

    @Test
    void theBucketNeverHoldsMoreThanTheBurst() {
        RateLimiter limiter = limiter(10, 2);

        advance(Duration.ofHours(1)); // a long quiet time ...
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isTrue();
        assertThat(limiter.tryAcquire()).isFalse(); // ... still allows only a burst of 2
    }

    @Test
    void acquireReturnsAtOnceWhileTokensAreLeft() {
        RateLimiter limiter = limiter(1, 2);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            limiter.acquire();
            limiter.acquire();
        });
        assertThat(limiter.tryAcquire()).isFalse();
    }

    @Test
    void acquireWaitsUntilTheNextTokenIsDue() throws InterruptedException {
        RateLimiter limiter = limiter(1000, 1); // one token per millisecond
        assertThat(limiter.tryAcquire()).isTrue(); // the bucket is empty now
        AtomicBoolean acquired = new AtomicBoolean();
        Thread caller = Thread.ofPlatform().daemon().start(() -> {
            try {
                limiter.acquire();
                acquired.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        caller.join(50);                 // the fake clock stands still ...
        assertThat(acquired).isFalse();  // ... so no new token is due

        advance(Duration.ofMillis(2));
        caller.join(5_000);
        assertThat(acquired).isTrue();
        assertThat(limiter.tryAcquire()).isFalse(); // the waiting caller took the new token
    }

    @Test
    void aWaitingCallerCanBeInterrupted() throws InterruptedException {
        RateLimiter limiter = limiter(1000, 1);
        assertThat(limiter.tryAcquire()).isTrue();
        AtomicReference<Exception> outcome = new AtomicReference<>();
        Thread caller = Thread.ofPlatform().daemon().start(() -> {
            try {
                limiter.acquire();
            } catch (InterruptedException e) {
                outcome.set(e);
            }
        });

        caller.interrupt();
        caller.join(5_000);

        assertThat(caller.isAlive()).isFalse();
        assertThat(outcome.get()).isInstanceOf(InterruptedException.class);
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThatThrownBy(() -> new RateLimiter(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimiter(-1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimiter(Double.NaN, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimiter(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
