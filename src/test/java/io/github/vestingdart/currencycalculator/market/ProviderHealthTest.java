package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.market.ProviderHealth.State;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** The state shown in the dashboard, and the circuit breaker that pauses a failing provider. */
class ProviderHealthTest {

    private final MutableClock clock = MutableClock.atNoon();
    private final ProviderHealth health = new ProviderHealth();

    private void succeed() {
        health.recordSuccess(clock.instant());
    }

    private void fail() {
        health.recordFailure(clock.instant(), "HTTP 500");
    }

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            fail();
        }
    }

    private State state() {
        return health.state(clock.instant(), false);
    }

    private boolean available() {
        return health.isAvailable(clock.instant());
    }

    // ---------------------------------------------------------------- state()

    @Test
    void aProviderThatWasNeverAskedIsIdle() {
        assertThat(state()).isEqualTo(State.IDLE);
        assertThat(available()).isTrue();
    }

    @Test
    void aWorkingProviderIsOkAndStaysOk() {
        succeed();
        clock.advance(Duration.ofHours(5)); // successes do not expire

        assertThat(state()).isEqualTo(State.OK);
    }

    @Test
    void aRecentErrorAfterARecentSuccessIsDegraded() {
        succeed();
        clock.advance(Duration.ofMinutes(1));
        fail();

        assertThat(state()).isEqualTo(State.DEGRADED);
    }

    @Test
    void aProviderThatRecoveredIsDegradedUntilItsLastErrorIsTenMinutesOld() {
        fail();
        succeed();
        assertThat(state()).isEqualTo(State.DEGRADED);

        clock.advance(Duration.ofMinutes(10));
        assertThat(state()).isEqualTo(State.OK);
    }

    @Test
    void aProviderThatNeverWorkedIsDown() {
        fail();
        assertThat(state()).isEqualTo(State.DOWN);

        clock.advance(Duration.ofHours(1));
        assertThat(state()).isEqualTo(State.DOWN);
    }

    @Test
    void threeFailuresInARowAreDownEvenRightAfterASuccess() {
        succeed();
        fail(2);
        assertThat(state()).isEqualTo(State.DEGRADED);

        fail();
        assertThat(state()).isEqualTo(State.DOWN);
    }

    @Test
    void anOldSuccessDoesNotMakeARecentErrorLookHarmless() {
        succeed();
        clock.advance(Duration.ofMinutes(11));
        fail();

        assertThat(state()).isEqualTo(State.DOWN);
    }

    @Test
    void aProviderWhoseLastCallsFailedIsNotOkJustBecauseTheErrorsAreOld() {
        // Nobody asked the provider again (the app was idle, or the circuit breaker paused it):
        // its last calls failed, so it must not look healthy 12 minutes later.
        succeed();
        clock.advance(Duration.ofMinutes(1));
        fail(5);
        clock.advance(Duration.ofMinutes(12));

        assertThat(state()).isEqualTo(State.DOWN);
    }

    @Test
    void aCooldownIsShownWhateverElseHappened() {
        assertThat(health.state(clock.instant(), true)).isEqualTo(State.COOLDOWN);

        succeed();
        assertThat(health.state(clock.instant(), true)).isEqualTo(State.COOLDOWN);
    }

    // ---------------------------------------------------------------- circuit breaker

    @Test
    void twoFailuresInARowDoNotPauseTheProvider() {
        fail(2);

        assertThat(available()).isTrue();
    }

    @Test
    void threeFailuresInARowPauseTheProviderForThirtySeconds() {
        fail(3);
        assertThat(available()).isFalse();

        clock.advance(Duration.ofSeconds(29));
        assertThat(available()).isFalse();

        clock.advance(Duration.ofSeconds(1));
        assertThat(available()).isTrue();
    }

    @Test
    void everyFurtherFailureDoublesThePauseUpToTenMinutes() {
        fail(2);
        // pause after failure no.    3   4    5    6    7    8 ... (never more than 10 minutes)
        long[] pauseSeconds = {30, 60, 120, 240, 480, 600, 600, 600, 600, 600, 600, 600, 600, 600, 600};
        for (long seconds : pauseSeconds) {
            fail(); // the provider got its next chance - and failed again
            Instant failedAt = clock.instant();

            clock.set(failedAt.plusSeconds(seconds).minusMillis(1));
            assertThat(available()).as("%d s after the failure", seconds).isFalse();

            clock.set(failedAt.plusSeconds(seconds));
            assertThat(available()).as("%d s after the failure", seconds).isTrue();
        }
    }

    @Test
    void oneSuccessClosesTheCircuitAgain() {
        fail(3);
        clock.advance(Duration.ofSeconds(30));
        succeed();
        fail(); // a single new failure is no reason for a pause

        assertThat(available()).isTrue();
        assertThat(health.snapshot().consecutiveFailures()).isEqualTo(1);
    }

    @Test
    void theSnapshotCountsEverything() {
        succeed();
        clock.advance(Duration.ofMinutes(1));
        health.recordFailure(clock.instant(), "HTTP 429");

        ProviderHealth.Snapshot snapshot = health.snapshot();

        assertThat(snapshot.successCount()).isEqualTo(1);
        assertThat(snapshot.errorCount()).isEqualTo(1);
        assertThat(snapshot.consecutiveFailures()).isEqualTo(1);
        assertThat(snapshot.lastSuccess()).isEqualTo(TestMarket.NOON);
        assertThat(snapshot.lastErrorAt()).isEqualTo(TestMarket.NOON.plusSeconds(60));
        assertThat(snapshot.lastError()).isEqualTo("HTTP 429");
    }
}
