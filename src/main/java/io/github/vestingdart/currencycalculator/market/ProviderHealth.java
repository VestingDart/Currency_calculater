package io.github.vestingdart.currencycalculator.market;

import java.time.Duration;
import java.time.Instant;

/**
 * Bookkeeping about one provider: how often it worked, its last error, and whether it should be
 * skipped for a while ("circuit breaker") because it failed several times in a row.
 */
public final class ProviderHealth {

    /** What the dashboard shows as provider state. */
    public enum State { OK, DEGRADED, DOWN, COOLDOWN, IDLE }

    /** Errors younger than this make a provider look "degraded" or "down". */
    static final Duration RECENT = Duration.ofMinutes(10);

    private static final int FAILURES_BEFORE_PAUSE = 3;
    private static final Duration FIRST_PAUSE = Duration.ofSeconds(30);
    private static final Duration MAX_PAUSE = Duration.ofMinutes(10);

    private long successCount;
    private long errorCount;
    private int consecutiveFailures;
    private Instant lastSuccess;
    private Instant lastErrorAt;
    private String lastError;

    public synchronized void recordSuccess(Instant now) {
        successCount++;
        consecutiveFailures = 0;
        lastSuccess = now;
    }

    public synchronized void recordFailure(Instant now, String message) {
        errorCount++;
        consecutiveFailures++;
        lastErrorAt = now;
        lastError = message;
    }

    /**
     * {@code false} while the circuit breaker is open: after 3 failures in a row the provider is
     * paused for 30 s, then 60 s, 120 s, ... up to 10 minutes, before it gets another chance.
     */
    public synchronized boolean isAvailable(Instant now) {
        if (consecutiveFailures < FAILURES_BEFORE_PAUSE || lastErrorAt == null) {
            return true;
        }
        int doublings = Math.min(consecutiveFailures - FAILURES_BEFORE_PAUSE, 10);
        Duration pause = FIRST_PAUSE.multipliedBy(1L << doublings);
        if (pause.compareTo(MAX_PAUSE) > 0) {
            pause = MAX_PAUSE;
        }
        return !now.isBefore(lastErrorAt.plus(pause));
    }

    public synchronized State state(Instant now, boolean coolingDown) {
        if (coolingDown) {
            return State.COOLDOWN;
        }
        if (successCount == 0 && errorCount == 0) {
            return State.IDLE;
        }
        boolean recentError = lastErrorAt != null && lastErrorAt.isAfter(now.minus(RECENT));
        if (!recentError && consecutiveFailures == 0) {
            return State.OK; // the last call worked, and any error is long ago
        }
        // Recent errors, or the last calls failed (however long ago - maybe nobody asked since):
        // "degraded" if it also worked recently (and is not failing right now), else "down".
        boolean recentSuccess = lastSuccess != null && lastSuccess.isAfter(now.minus(RECENT));
        return recentSuccess && consecutiveFailures < FAILURES_BEFORE_PAUSE ? State.DEGRADED : State.DOWN;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(successCount, errorCount, consecutiveFailures, lastSuccess, lastErrorAt, lastError);
    }

    /** Immutable copy of the counters, for status output. */
    public record Snapshot(long successCount, long errorCount, int consecutiveFailures,
                           Instant lastSuccess, Instant lastErrorAt, String lastError) {
    }
}
