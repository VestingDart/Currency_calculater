package io.github.vestingdart.currencycalculator.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.market.MarketListener;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Quote;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static io.github.vestingdart.currencycalculator.server.TestServer.CATALOG;
import static io.github.vestingdart.currencycalculator.server.TestServer.NOON;
import static io.github.vestingdart.currencycalculator.server.TestServer.fieldNames;
import static io.github.vestingdart.currencycalculator.server.TestServer.header;
import static io.github.vestingdart.currencycalculator.server.TestServer.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

/** {@code GET /api/stream}: the Server-Sent Events that keep the dashboard up to date. */
class LiveStreamTest {

    private static final Asset XAU = CATALOG.require("XAU");
    private static final Asset EUR = CATALOG.require("EUR");

    private TestServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = TestServer.start();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void sendsRetrySnapshotAndStatusRightAfterConnecting() {
        EventStream stream = server.openStream("/api/stream?hot=XAU,EUR,nonsense");

        HttpResponse<?> response = stream.response();
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(header(response, "Content-Type")).isEqualTo("text/event-stream; charset=utf-8");
        assertThat(header(response, "Cache-Control")).isEqualTo("no-cache, no-transform");
        assertThat(header(response, "X-Accel-Buffering")).isEqualTo("no");
        assertThat(header(response, "X-Content-Type-Options")).isEqualTo("nosniff");

        assertThat(stream.next()).containsExactly(entry("retry", "3000"));

        Map<String, String> snapshot = stream.next();
        assertThat(snapshot).containsEntry("event", "snapshot");
        JsonNode quotes = json(snapshot.get("data"));
        assertThat(fieldNames(quotes)).containsExactly("time", "quotes", "missing"); // the same as GET /api/quotes
        assertThat(quotes.path("time").asLong()).isEqualTo(NOON.toEpochMilli());

        Map<String, String> status = stream.next();
        assertThat(status).containsEntry("event", "status");
        assertThat(fieldNames(json(status.get("data")))).isEqualTo(fieldNames(json(server.get("/api/status"))));
        assertThat(json(status.get("data")).path("mode").asText()).isEqualTo("demo");

        assertThat(server.server.liveClients()).isEqualTo(1);
        // "hot" marks the assets on screen, so they are refreshed more often
        assertThat(server.market.isHot("XAU")).isTrue();
        assertThat(server.market.isHot("EUR")).isTrue();
        assertThat(server.market.isHot("BTC")).isFalse();
    }

    @Test
    void pushesTheQuotesThatChanged() {
        EventStream stream = server.openStream("/api/stream");
        stream.nextEvent("status"); // what is sent on connect

        server.market.refresh(List.of(XAU));

        JsonNode update = json(stream.nextEvent("quotes").get("data"));
        assertThat(fieldNames(update)).containsExactly("time", "quotes"); // no "missing" in updates
        assertThat(fieldNames(update.path("quotes"))).containsExactly("XAU");
        assertThat(update.path("quotes").path("XAU").path("usd").asDouble()).isEqualTo(server.demo.price(XAU, NOON));

        server.market.refresh(List.of(XAU)); // the same price again: no news
        server.market.refresh(List.of(EUR)); // a new price

        JsonNode next = json(stream.nextEvent("quotes").get("data"));
        assertThat(fieldNames(next.path("quotes"))).containsExactly("EUR");
    }

    @Test
    void noticesWhenTheBrowserGoesAway() {
        EventStream stream = server.openStream("/api/stream");
        stream.nextEvent("status");
        assertThat(server.server.liveClients()).isEqualTo(1);

        stream.close();

        // The server only notices a closed connection when it writes; new prices make it write.
        TestServer.await(Duration.ofSeconds(5), "the server noticed the closed stream", () -> {
            server.clock.advance(Duration.ofSeconds(1));
            server.market.refresh(List.of(EUR));
            return server.server.liveClients() == 0;
        });
    }

    @Test
    void endsOpenStreamsWhenTheServerStops() {
        EventStream stream = server.openStream("/api/stream");
        stream.nextEvent("status");

        server.stopServer();

        assertThat(stream.next()).containsExactly(entry(":", "bye"));
        assertThat(stream.ends()).isTrue();
    }

    @Test
    void refusesMoreThan64OpenStreams() {
        for (int i = 0; i < 64; i++) {
            server.openStream("/api/stream").nextEvent("status");
        }
        assertThat(server.server.liveClients()).isEqualTo(64);

        HttpResponse<String> refused = server.get("/api/stream");

        assertThat(refused.statusCode()).isEqualTo(503);
        assertThat(json(refused).path("error").asText()).isEqualTo("Too many open live connections");
    }

    @Test
    void headRequestGetsTheHeadersWithoutAStream() {
        // Before the fix the JDK logged "sendResponseHeaders: being invoked with a content length for a
        // HEAD request", because the stream was opened for HEAD requests, too.
        Logger jdkServerLog = Logger.getLogger("com.sun.net.httpserver");
        Level oldLevel = jdkServerLog.getLevel();
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler collector = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        jdkServerLog.setLevel(Level.WARNING);
        jdkServerLog.addHandler(collector);
        try {
            HttpResponse<String> head = server.send("HEAD", "/api/stream", null);

            assertThat(head.statusCode()).isEqualTo(200);
            assertThat(header(head, "Content-Type")).isEqualTo("text/event-stream; charset=utf-8");
            assertThat(head.body()).isEmpty();
            assertThat(server.server.liveClients()).isZero();
            assertThat(warnings).isEmpty();
        } finally {
            jdkServerLog.removeHandler(collector);
            jdkServerLog.setLevel(oldLevel);
        }
    }

    @Test
    void sendsStatusAfterRefreshRoundsButAtMostEveryTenSeconds() throws Exception {
        // Everything is due every 2 s; the scheduler looks every 10 ms. The clock still only moves
        // when the test moves it, so each step below is exactly one refresh round.
        RefreshSettings everyTwoSeconds = new RefreshSettings(Duration.ofSeconds(2), Duration.ofSeconds(2),
                Duration.ofMillis(10), 100, Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(15));
        try (TestServer busy = TestServer.withRefresh(everyTwoSeconds)) {
            EventStream stream = busy.openStream("/api/stream");
            stream.nextEvent("status"); // the one on connect
            Semaphore roundsFinished = new Semaphore(0);
            busy.market.addListener(new MarketListener() { // called after the live stream's listener
                @Override
                public void quotesUpdated(Map<String, Quote> changed) {
                }

                @Override
                public void refreshFinished() {
                    roundsFinished.release();
                }
            });

            busy.market.start(); // round 1 at 12:00:00 loads every price
            awaitRound(roundsFinished);
            assertThat(stream.next()).containsEntry("event", "quotes");
            assertThat(stream.next()).containsEntry("event", "status");

            busy.clock.advance(Duration.ofSeconds(5)); // round 2: new prices, but the last status is only 5 s old
            awaitRound(roundsFinished);
            busy.clock.advance(Duration.ofSeconds(6)); // round 3: 11 s after the last status
            awaitRound(roundsFinished);

            assertThat(stream.next()).containsEntry("event", "quotes");
            assertThat(stream.next()).containsEntry("event", "quotes");
            Map<String, String> status = stream.next();
            assertThat(status).containsEntry("event", "status");
            assertThat(json(status.get("data")).path("now").asLong())
                    .isEqualTo(NOON.plus(Duration.ofSeconds(11)).toEpochMilli());
        }
    }

    private static void awaitRound(Semaphore roundsFinished) throws InterruptedException {
        assertThat(roundsFinished.tryAcquire(5, TimeUnit.SECONDS)).as("a refresh round finished").isTrue();
    }
}
