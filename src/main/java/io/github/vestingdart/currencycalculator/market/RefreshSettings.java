package io.github.vestingdart.currencycalculator.market;

import java.time.Duration;

/**
 * How often prices are refreshed in the background.
 *
 * <p>Free market data APIs are shared by many people, so we refresh only what is needed:
 * "hot" assets (the ones the dashboard currently shows) often, everything else rarely, and
 * nothing at all when no dashboard is open.
 *
 * @param hotInterval  refresh interval for assets that are currently on screen
 * @param coldInterval refresh interval for all other assets (e.g. the markets table)
 * @param tick         how often the scheduler checks what is due
 * @param maxPerRound  maximum number of assets refreshed per tick (results stream in progressively)
 * @param hotTtl       how long an asset stays "hot" after the dashboard asked for it
 * @param idleAfter    stop background refreshes if nobody used the app for this long
 * @param staleAfter   after this age a quote may be replaced by a lower-quality fallback source
 */
public record RefreshSettings(
        Duration hotInterval,
        Duration coldInterval,
        Duration tick,
        int maxPerRound,
        Duration hotTtl,
        Duration idleAfter,
        Duration staleAfter) {

    public RefreshSettings {
        if (hotInterval.isNegative() || hotInterval.isZero() || coldInterval.compareTo(hotInterval) < 0) {
            throw new IllegalArgumentException("Refresh intervals must be positive and cold >= hot");
        }
        if (maxPerRound < 1) {
            throw new IllegalArgumentException("maxPerRound must be at least 1");
        }
    }

    /** Defaults: hot every 20 s, the rest every 5 min, idle after 5 min without users. */
    public static RefreshSettings defaults() {
        return new RefreshSettings(
                Duration.ofSeconds(20),
                Duration.ofMinutes(5),
                Duration.ofSeconds(3),
                12,
                Duration.ofMinutes(10),
                Duration.ofMinutes(5),
                Duration.ofMinutes(15));
    }

    /** A copy with a different hot interval (the cold interval grows if necessary). */
    public RefreshSettings withHotInterval(Duration hot) {
        Duration cold = coldInterval.compareTo(hot) < 0 ? hot : coldInterval;
        return new RefreshSettings(hot, cold, tick, maxPerRound, hotTtl, idleAfter, staleAfter);
    }
}
