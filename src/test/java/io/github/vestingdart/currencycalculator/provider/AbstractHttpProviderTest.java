package io.github.vestingdart.currencycalculator.provider;

import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.HttpResponseData;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What every HTTP provider inherits: the back-off after "429 Too Many Requests" and error handling. */
class AbstractHttpProviderTest {

    private static final URI SLOW = URI.create("https://api.example.org/slow");
    private static final URI BUSY = URI.create("https://api.example.org/busy");

    private final MutableClock clock = MutableClock.atNoon();

    /** The smallest possible HTTP provider: tests call {@code getText} and {@code getJson} directly. */
    private static final class TestProvider extends AbstractHttpProvider {

        TestProvider(HttpFetcher http, RateLimiter limiter, Clock clock) {
            super(http, limiter, clock);
        }

        String get(URI uri) throws ProviderException {
            return getText(uri, Map.of());
        }

        String json(URI uri) throws ProviderException {
            return getJson(uri, Map.of()).toString();
        }

        @Override
        public String id() {
            return "test";
        }

        @Override
        public String displayName() {
            return "Test API";
        }

        @Override
        public String website() {
            return "https://example.org";
        }

        @Override
        public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) {
            return Map.of();
        }
    }

    /** A call running on its own thread. */
    private record Call(Thread thread, FutureTask<String> task) {

        static Call start(Callable<String> call) {
            FutureTask<String> task = new FutureTask<>(call);
            return new Call(Thread.ofPlatform().daemon().start(task), task);
        }

        /** Waits until the call sleeps, e.g. in the rate limiter. */
        void awaitSleeping() throws InterruptedException {
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.TIMED_WAITING) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("The call never waited, its thread is " + thread.getState());
                }
                Thread.sleep(1);
            }
        }

        /** The body the call returned, or the exception it threw. */
        String result() throws Exception {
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

    /** Waits for the latch inside a fake server, where only IOExceptions may be thrown. */
    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(5, SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the test");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- whose fault is it?

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 410, 422})
    void aClientErrorConcernsOnlyThisRequest(int status) {
        // e.g. 404 for an unknown symbol - the provider itself works fine
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("example.org", status, "not here");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThatThrownBy(() -> provider.get(SLOW))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.isProviderFault()).isFalse();
                    assertThat(e.httpStatus()).isEqualTo(status);
                    assertThat(e).hasMessageContaining("HTTP " + status).hasMessageContaining("not here");
                });
        assertThat(provider.cooldownUntil()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 407, 451})
    void aRefusalIsAFaultOfTheProvider(int status) {
        // e.g. Yahoo blocking us, or an invalid API key: every other request fails the same way
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("example.org", status, "go away");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThatThrownBy(() -> provider.get(SLOW))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.isProviderFault()).isTrue();
                    assertThat(e.httpStatus()).isEqualTo(status);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503, 504, 302})
    void aServerErrorOrAnUnexpectedStatusIsAFaultOfTheProvider(int status) {
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("example.org", status, "oops");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThatThrownBy(() -> provider.get(SLOW))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.isProviderFault()).isTrue();
                    assertThat(e.httpStatus()).isEqualTo(status);
                });
    }

    @Test
    void aNetworkErrorIsAFaultOfTheProvider() {
        FakeHttpFetcher http = new FakeHttpFetcher().onNetworkError("example.org");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThatThrownBy(() -> provider.get(SLOW))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.isProviderFault()).isTrue();
                    assertThat(e.httpStatus()).isZero(); // there was no answer at all
                    assertThat(e).hasMessageContaining("Network error").hasCauseInstanceOf(IOException.class);
                });
    }

    @Test
    void anAnswerThatIsNoJsonIsAFaultOfTheProvider() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on("/slow", "{\"price\": 1.5}")
                .on("/busy", "<html>Service temporarily unavailable</html>");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThat(provider.json(SLOW)).isEqualTo("{\"price\":1.5}");
        assertThatThrownBy(() -> provider.json(BUSY))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.isProviderFault()).isTrue();
                    assertThat(e).hasMessageContaining("Invalid JSON").hasMessageContaining("temporarily unavailable");
                });
    }

    @Test
    void tooManyRequestsIsAFaultOfTheProvider() {
        FakeHttpFetcher http = new FakeHttpFetcher().onStatus("example.org", 429, "slow down");
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        assertThatThrownBy(() -> provider.get(BUSY))
                .isInstanceOfSatisfying(RateLimitedException.class, e -> {
                    assertThat(e.isProviderFault()).isTrue();
                    assertThat(e.httpStatus()).isEqualTo(429);
                    assertThat(e.retryAfter()).contains(Duration.ofSeconds(30));
                });
    }

    @Test
    void noDataIsNotAFaultOfTheProviderButEverythingElseIsByDefault() {
        ProviderException noData = ProviderException.noData("test", "No price for XYZ");
        assertThat(noData.isProviderFault()).isFalse();
        assertThat(noData.providerId()).isEqualTo("test");
        assertThat(noData.httpStatus()).isZero();
        assertThat(noData).hasMessage("[test] No price for XYZ");

        // Whoever does not say what kind of failure it is gets the safe default.
        assertThat(new ProviderException("test", "boom").isProviderFault()).isTrue();
        assertThat(new ProviderException("test", "boom", new IOException()).isProviderFault()).isTrue();
        assertThat(new ProviderException("test", "boom", 404, null).isProviderFault()).isTrue();
        assertThat(new ProviderException("test", "boom", 404, null, false).isProviderFault()).isFalse();
    }

    // ---------------------------------------------------------------- 429 back-off

    @Test
    void aSuccessThatArrivesDuringAPauseDoesNotEndThePause() throws Exception {
        CountDownLatch slowRequestSent = new CountDownLatch(1);
        CountDownLatch slowRequestMayAnswer = new CountDownLatch(1);
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(uri -> uri.equals(SLOW), uri -> {
                    slowRequestSent.countDown();
                    awaitQuietly(slowRequestMayAnswer);
                    return HttpResponseData.ok("{}");
                })
                .on(uri -> uri.equals(BUSY), uri -> HttpResponseData.of(429, "Too Many Requests"));
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);

        // A request is on its way when another one is answered with "429 Too Many Requests" ...
        Call slow = Call.start(() -> provider.get(SLOW));
        assertThat(slowRequestSent.await(5, SECONDS)).isTrue();
        assertThatThrownBy(() -> provider.get(BUSY))
                .isInstanceOf(RateLimitedException.class)
                .hasMessageContaining("30 s");
        Instant pauseEnds = provider.cooldownUntil().orElseThrow();
        // ... and only then the first one comes back with 200.
        slowRequestMayAnswer.countDown();
        assertThat(slow.result()).isEqualTo("{}");

        assertThat(provider.cooldownUntil()).contains(pauseEnds); // the pause goes on
        assertThatThrownBy(() -> provider.get(SLOW)).isInstanceOf(RateLimitedException.class);
        assertThat(http.requests()).hasSize(2);

        // The next 429 after the pause doubles it: the late success did not reset the back-off.
        clock.set(pauseEnds);
        assertThatThrownBy(() -> provider.get(BUSY))
                .isInstanceOf(RateLimitedException.class)
                .hasMessageContaining("60 s");
        assertThat(provider.cooldownUntil()).contains(pauseEnds.plusSeconds(60));
    }

    @Test
    void aSuccessAfterThePauseResetsTheBackOff() throws ProviderException {
        FakeHttpFetcher http = new FakeHttpFetcher()
                .on(uri -> uri.equals(SLOW), uri -> HttpResponseData.ok("{}"))
                .on(uri -> uri.equals(BUSY), uri -> HttpResponseData.of(429, "Too Many Requests"));
        TestProvider provider = new TestProvider(http, new RateLimiter(1000, 10), clock);
        assertThatThrownBy(() -> provider.get(BUSY)).hasMessageContaining("30 s");

        clock.advance(Duration.ofSeconds(30));
        assertThat(provider.cooldownUntil()).isEmpty();
        provider.get(SLOW); // works again

        assertThatThrownBy(() -> provider.get(BUSY)).hasMessageContaining("30 s"); // starts small again
    }

    @Test
    void requestsThatWereWaitingForTheRateLimiterAreNotSentAfterA429() throws Exception {
        CountDownLatch firstRequestSent = new CountDownLatch(1);
        CountDownLatch serverMayAnswer = new CountDownLatch(1);
        FakeHttpFetcher http = new FakeHttpFetcher().on(uri -> true, uri -> {
            firstRequestSent.countDown();
            awaitQuietly(serverMayAnswer);
            return HttpResponseData.of(429, "Too Many Requests");
        });
        // One request right away, after that one every 250 ms.
        TestProvider provider = new TestProvider(http, new RateLimiter(4, 1), clock);

        Call first = Call.start(() -> provider.get(BUSY));
        assertThat(firstRequestSent.await(5, SECONDS)).isTrue();
        Call second = Call.start(() -> provider.get(BUSY));
        second.awaitSleeping();      // the second call waits for the rate limiter ...
        serverMayAnswer.countDown(); // ... while the first one gets its 429

        assertThatThrownBy(first::result).isInstanceOf(RateLimitedException.class);
        assertThatThrownBy(second::result).isInstanceOf(RateLimitedException.class);
        assertThat(http.requests()).hasSize(1); // the second request was never sent
    }
}
