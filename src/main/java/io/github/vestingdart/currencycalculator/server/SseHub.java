package io.github.vestingdart.currencycalculator.server;

import com.sun.net.httpserver.HttpExchange;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.MarketListener;
import io.github.vestingdart.currencycalculator.model.Quote;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static java.lang.System.Logger.Level.DEBUG;

/**
 * Pushes live price updates to all open dashboards using Server-Sent Events (SSE).
 *
 * <p>SSE is a simple, one-directional stream over a normal HTTP response: the server writes
 * {@code event: ...} / {@code data: ...} blocks and the browser's {@code EventSource} receives them
 * and reconnects automatically. Each connected browser gets its own (virtual) thread that waits on
 * a queue and writes whatever arrives - plus a {@code : ping} comment every 15 seconds so proxies
 * and browsers do not close an idle connection.
 */
final class SseHub implements MarketListener {

    private static final System.Logger LOG = System.getLogger(SseHub.class.getName());
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);
    private static final Duration MIN_STATUS_INTERVAL = Duration.ofSeconds(10);
    private static final int MAX_CLIENTS = 64;
    private static final int QUEUE_CAPACITY = 256;

    private final MarketDataService market;
    private final Supplier<Object> statusSupplier;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private volatile Instant lastStatusSent = Instant.EPOCH;

    /** One connected browser. */
    private static final class Client {
        final BlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        volatile boolean closed;
    }

    SseHub(MarketDataService market, Supplier<Object> statusSupplier) {
        this.market = market;
        this.statusSupplier = statusSupplier;
    }

    int clientCount() {
        return clients.size();
    }

    /** Handles {@code GET /api/stream}. Blocks (on a virtual thread) for as long as the browser listens. */
    void handle(HttpExchange exchange) throws IOException {
        boolean head = "HEAD".equalsIgnoreCase(exchange.getRequestMethod());
        Client client = new Client();
        if (!head && !clientJoined(client)) {
            HttpExchanges.sendError(exchange, 503, "Too many open live connections");
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        HttpExchanges.addSecurityHeaders(exchange);
        if (head) {
            exchange.sendResponseHeaders(200, -1); // HEAD: only the headers, no stream to keep open
            return;
        }
        LOG.log(DEBUG, "Live client connected ({0} open)", clients.size());

        try {
            exchange.sendResponseHeaders(200, 0); // 0 = chunked, the response stays open
            OutputStream out = exchange.getResponseBody(); // closed with the exchange
            write(out, "retry: 3000\n\n");
            write(out, event("snapshot", JsonViews.quotes(market.snapshot(), market.clock().instant(), market.missing())));
            write(out, event("status", statusSupplier.get()));
            while (!client.closed) {
                String message = client.queue.poll(HEARTBEAT.toMillis(), TimeUnit.MILLISECONDS);
                write(out, message != null ? message : ": ping\n\n");
            }
        } catch (IOException e) {
            LOG.log(DEBUG, "Live client went away: {0}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            client.closed = true;
            clientLeft(client);
            exchange.close();
        }
    }

    /**
     * Counts the browser in, unless {@value #MAX_CLIENTS} are connected already - checked and
     * counted in one step, so a burst of connections cannot pass the limit. Only listens to the
     * market while at least one browser is connected (keeps the app idle otherwise).
     */
    private synchronized boolean clientJoined(Client client) {
        if (clients.size() >= MAX_CLIENTS) {
            return false;
        }
        clients.add(client);
        if (clients.size() == 1) {
            market.addListener(this);
        }
        return true;
    }

    private synchronized void clientLeft(Client client) {
        clients.remove(client);
        if (clients.isEmpty()) {
            market.removeListener(this);
        }
    }

    @Override
    public void quotesUpdated(Map<String, Quote> changed) {
        broadcast(event("quotes", JsonViews.quotes(changed, market.clock().instant(), null)));
    }

    @Override
    public void refreshFinished() {
        Instant now = market.clock().instant();
        if (now.isBefore(lastStatusSent.plus(MIN_STATUS_INTERVAL))) {
            return;
        }
        lastStatusSent = now;
        broadcast(event("status", statusSupplier.get()));
    }

    /** Closes all streams (server shutdown). */
    void closeAll() {
        for (Client client : clients) {
            client.closed = true;
            client.queue.offer(": bye\n\n");
        }
    }

    private void broadcast(String message) {
        for (Client client : clients) {
            if (!client.queue.offer(message)) {
                client.closed = true; // the browser cannot keep up - drop it, EventSource will reconnect
            }
        }
    }

    private static String event(String name, Object data) {
        return "event: " + name + "\ndata: " + Json.write(data) + "\n\n";
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
