package io.github.vestingdart.currencycalculator.server;

import com.sun.net.httpserver.HttpServer;
import io.github.vestingdart.currencycalculator.market.MarketDataService;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The web server of the dashboard, built on the JDK's own {@link HttpServer} - no framework needed.
 *
 * <p>Every request runs on its own virtual thread (Java 21), so even long-lived live streams
 * (Server-Sent Events) cost almost nothing.
 */
public final class DashboardServer implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService executor;
    private final ApiHandler api;

    private DashboardServer(HttpServer server, ExecutorService executor, ApiHandler api) {
        this.server = server;
        this.executor = executor;
        this.api = api;
    }

    /**
     * What the server needs to know at start-up.
     *
     * @param host         interface to bind to; {@code 127.0.0.1} = only this computer can connect
     * @param port         port to listen on; 0 picks a free one
     * @param portTries    how many following ports to try if {@code port} is taken (1 = only this one)
     * @param version      application version, shown in the dashboard
     * @param mode         {@code "live"} or {@code "demo"}
     * @param homeCurrency code of the user's own currency, the dashboard's default quote currency
     * @param webDir       folder to serve the dashboard files from instead of the jar (development),
     *                     or {@code null}
     */
    public record Settings(String host, int port, int portTries, String version, String mode, String homeCurrency,
                           Path webDir) {

        /** Settings that serve the dashboard built into the jar. */
        public Settings(String host, int port, int portTries, String version, String mode, String homeCurrency) {
            this(host, port, portTries, version, mode, homeCurrency, null);
        }
    }

    /** Starts the server. */
    public static DashboardServer start(MarketDataService market, Settings settings) throws IOException {
        HttpServer server = bind(settings.host(), settings.port(), Math.max(1, settings.portTries()));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        ApiHandler api = new ApiHandler(market, settings.version(), settings.mode(), settings.homeCurrency());
        server.createContext("/api/", api);
        server.createContext("/", new StaticFileHandler(settings.webDir()));
        server.setExecutor(executor);
        server.start();
        return new DashboardServer(server, executor, api);
    }

    private static HttpServer bind(String host, int port, int tries) throws IOException {
        BindException last = null;
        for (int i = 0; i < tries; i++) {
            int candidate = port == 0 ? 0 : port + i;
            try {
                return HttpServer.create(new InetSocketAddress(host, candidate), 64);
            } catch (BindException e) {
                last = e;
            }
        }
        BindException failure = new BindException("Port " + port
                + (tries > 1 ? "-" + (port + tries - 1) : "") + " is already in use. Use --port to pick another one.");
        failure.initCause(last);
        throw failure;
    }

    /** The port the server actually listens on. */
    public int port() {
        return server.getAddress().getPort();
    }

    /** URL of the dashboard, e.g. {@code http://localhost:8080/}. */
    public URI url() {
        String host = server.getAddress().getAddress().isAnyLocalAddress()
                || server.getAddress().getAddress().isLoopbackAddress()
                ? "localhost" : server.getAddress().getHostString();
        return URI.create("http://" + host + ":" + port() + "/");
    }

    /** Number of browsers currently connected to the live stream. */
    public int liveClients() {
        return api.sse().clientCount();
    }

    @Override
    public void close() {
        api.sse().closeAll();
        server.stop(1);
        executor.shutdownNow();
    }
}
