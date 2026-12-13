package io.github.vestingdart.currencycalculator.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.ProviderChains;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * A real {@link DashboardServer} on a free port of 127.0.0.1, fed with simulated prices from the
 * {@link DemoProvider}, plus an HTTP client to call it. Nothing leaves this computer.
 *
 * <p>The clock starts at Saturday 2026-12-12 12:00 UTC and only moves when a test moves it.
 */
final class TestServer implements AutoCloseable {

    static final Instant NOON = Instant.parse("2026-12-12T12:00:00Z");
    static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    final MutableClock clock = new MutableClock(NOON);
    final DemoProvider demo = new DemoProvider(clock);
    final MarketDataService market;
    final DashboardServer server;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)  // the JDK's server speaks HTTP/1.1 only
            .proxy(HttpClient.Builder.NO_PROXY)    // local test traffic never goes through a proxy
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<EventStream> streams = new CopyOnWriteArrayList<>();
    private boolean serverStopped;

    private TestServer(ProviderChains chains, String homeCurrency, RefreshSettings settings, Path webDir)
            throws IOException {
        market = new MarketDataService(CATALOG, List.of(demo), chains, settings, clock);
        server = DashboardServer.start(market,
                new DashboardServer.Settings("127.0.0.1", 0, 1, "test", "demo", homeCurrency, webDir));
    }

    /** A server with demo prices for every asset and EUR as home currency. */
    static TestServer start() throws IOException {
        return start(ProviderChains.only(DemoProvider.ID), "EUR");
    }

    static TestServer start(ProviderChains chains, String homeCurrency) throws IOException {
        return new TestServer(chains, homeCurrency, RefreshSettings.defaults(), null);
    }

    /** A server whose market uses these refresh settings (the background refresh is not started). */
    static TestServer withRefresh(RefreshSettings settings) throws IOException {
        return new TestServer(ProviderChains.only(DemoProvider.ID), "EUR", settings, null);
    }

    /** A server that serves the dashboard files from a folder ({@code --web-dir}). */
    static TestServer withWebDir(Path webDir) throws IOException {
        return new TestServer(ProviderChains.only(DemoProvider.ID), "EUR", RefreshSettings.defaults(), webDir);
    }

    URI uri(String pathAndQuery) {
        return URI.create("http://127.0.0.1:" + server.port() + pathAndQuery);
    }

    /** {@code GET} with optional header name/value pairs. */
    HttpResponse<String> get(String pathAndQuery, String... headers) {
        return send(request(pathAndQuery, headers).GET(), HttpResponse.BodyHandlers.ofString());
    }

    /** {@code GET} with optional header name/value pairs, answered as raw bytes (for files). */
    HttpResponse<byte[]> getBytes(String pathAndQuery, String... headers) {
        return send(request(pathAndQuery, headers).GET(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** Any method, with a text body or none ({@code null}). */
    HttpResponse<String> send(String method, String pathAndQuery, String body) {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        return send(request(pathAndQuery).method(method, publisher), HttpResponse.BodyHandlers.ofString());
    }

    /** Opens {@code /api/stream}; it is closed together with the server (after it). */
    EventStream openStream(String pathAndQuery) {
        EventStream stream = new EventStream(send(request(pathAndQuery).GET(), HttpResponse.BodyHandlers.ofLines()));
        streams.add(stream);
        return stream;
    }

    /**
     * Sends a request target exactly as written and returns the status code. An HTTP client refuses
     * (or tidies up) targets like {@code /../x} or {@code /a\b} - an attacker would not.
     */
    int rawStatus(String requestTarget) {
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET " + requestTarget + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = in.readLine(); // e.g. "HTTP/1.1 404 Not Found"
            return Integer.parseInt(statusLine.split(" ")[1]);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private HttpRequest.Builder request(String pathAndQuery, String... headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(pathAndQuery)).timeout(Duration.ofSeconds(10));
        for (int i = 0; i < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return builder;
    }

    private <T> HttpResponse<T> send(HttpRequest.Builder request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request.build(), handler);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Stops the HTTP server, as Ctrl+C does; the client side stays open. */
    void stopServer() {
        if (!serverStopped) {
            serverStopped = true;
            server.close();
        }
    }

    /** Stops the server first, so that open live streams end the regular way. */
    @Override
    public void close() {
        stopServer();
        streams.forEach(EventStream::close);
        http.shutdownNow();
        market.close();
    }

    // ------------------------------------------------------------------------------------------
    // Helpers for the tests
    // ------------------------------------------------------------------------------------------

    static JsonNode json(HttpResponse<String> response) {
        return json(response.body());
    }

    static JsonNode json(String text) {
        try {
            return Json.parse(text);
        } catch (JsonProcessingException e) {
            throw new AssertionError("Not JSON: " + text, e);
        }
    }

    /** The texts of a JSON array, failing if the node is not an array. */
    static List<String> strings(JsonNode array) {
        if (!array.isArray()) {
            throw new AssertionError("Not a JSON array: " + array);
        }
        List<String> texts = new ArrayList<>();
        array.forEach(element -> texts.add(element.asText()));
        return texts;
    }

    /** The field names of a JSON object, in order. */
    static List<String> fieldNames(JsonNode object) {
        if (!object.isObject()) {
            throw new AssertionError("Not a JSON object: " + object);
        }
        return object.properties().stream().map(Map.Entry::getKey).toList();
    }

    /** The texts of one field of every element of a JSON array, e.g. all asset codes. */
    static List<String> texts(JsonNode array, String field) {
        if (!array.isArray()) {
            throw new AssertionError("Not a JSON array: " + array);
        }
        List<String> texts = new ArrayList<>();
        array.forEach(element -> texts.add(element.path(field).asText()));
        return texts;
    }

    /** A response header that must be there. */
    static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name)
                .orElseThrow(() -> new AssertionError("No " + name + " header in " + response.headers().map()));
    }

    /** The element of a JSON array whose {@code field} has the given text. */
    static JsonNode element(JsonNode array, String field, String value) {
        for (JsonNode element : array) {
            if (element.path(field).asText().equals(value)) {
                return element;
            }
        }
        throw new AssertionError("No element with " + field + "=" + value + " in " + array);
    }

    /** Waits until the condition holds, checking every 10 ms; fails after {@code timeout}. */
    static void await(Duration timeout, String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out after " + timeout + " waiting until " + description);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting until " + description, e);
            }
        }
    }

    /** Lines of a response body, without the line breaks. */
    static Stream<String> lines(HttpResponse<String> response) {
        return response.body().lines();
    }
}
