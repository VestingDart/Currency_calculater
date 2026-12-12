package io.github.vestingdart.currencycalculator.http;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * A small token-bucket rate limiter, so that we stay polite towards free APIs.
 *
 * <p>The bucket holds up to {@code burst} tokens and refills at {@code permitsPerSecond}. Each
 * request takes one token; if the bucket is empty, {@link #acquire()} waits until a token is free.
 * Waiting is cheap because requests run on virtual threads.
 */
public final class RateLimiter {

    private final double permitsPerNano;
    private final double burst;
    private final LongSupplier nanoClock;
    private double tokens;
    private long lastRefill;

    public RateLimiter(double permitsPerSecond, int burst) {
        this(permitsPerSecond, burst, System::nanoTime);
    }

    /** Constructor with an injectable clock (for tests). */
    RateLimiter(double permitsPerSecond, int burst, LongSupplier nanoClock) {
        if (!(permitsPerSecond > 0) || burst < 1) {
            throw new IllegalArgumentException("permitsPerSecond must be > 0 and burst >= 1");
        }
        this.permitsPerNano = permitsPerSecond / TimeUnit.SECONDS.toNanos(1);
        this.burst = burst;
        this.nanoClock = nanoClock;
        this.tokens = burst;
        this.lastRefill = nanoClock.getAsLong();
    }

    /** Blocks until a permit is available. */
    public void acquire() throws InterruptedException {
        while (true) {
            Duration wait = tryReserve();
            if (wait.isZero()) {
                return;
            }
            TimeUnit.NANOSECONDS.sleep(Math.max(wait.toNanos(), TimeUnit.MILLISECONDS.toNanos(1)));
        }
    }

    /** Takes a permit if one is available right now. */
    public synchronized boolean tryAcquire() {
        refill();
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }

    /** Takes a permit and returns {@link Duration#ZERO}, or returns how long to wait for the next one. */
    private synchronized Duration tryReserve() {
        refill();
        if (tokens >= 1) {
            tokens -= 1;
            return Duration.ZERO;
        }
        double missing = 1 - tokens;
        return Duration.ofNanos((long) Math.ceil(missing / permitsPerNano));
    }

    private void refill() {
        long now = nanoClock.getAsLong();
        long elapsed = now - lastRefill;
        if (elapsed > 0) {
            tokens = Math.min(burst, tokens + elapsed * permitsPerNano);
            lastRefill = now;
        }
    }
}
