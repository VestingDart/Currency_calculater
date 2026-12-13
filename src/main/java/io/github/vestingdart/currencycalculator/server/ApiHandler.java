package io.github.vestingdart.currencycalculator.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.market.CrossRates;
import io.github.vestingdart.currencycalculator.market.DataUnavailableException;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.PairHistory;
import io.github.vestingdart.currencycalculator.market.PairQuote;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.util.Amounts;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static java.lang.System.Logger.Level.WARNING;

/**
 * The JSON API below {@code /api/} - see {@code docs/API.md} for the documented responses.
 */
final class ApiHandler implements HttpHandler {

    private static final System.Logger LOG = System.getLogger(ApiHandler.class.getName());

    /** Prices used by /api/rate and /api/convert may be at most this old. */
    private static final Duration MAX_QUOTE_AGE = Duration.ofSeconds(60);
    private static final int MAX_HOT_ASSETS = 40;

    private final MarketDataService market;
    private final SseHub sse;
    private final String version;
    private final String mode;
    private final String home;

    ApiHandler(MarketDataService market, String version, String mode, String home) {
        this.market = market;
        this.version = version;
        this.mode = mode;
        this.home = home;
        this.sse = new SseHub(market, () -> JsonViews.status(market, version, mode));
    }

    SseHub sse() {
        return sse;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        try {
            switch (path) {
                case "/api/meta" -> get(method, () -> HttpExchanges.sendJson(exchange, 200, JsonViews.meta(market, version, mode, home)));
                case "/api/quotes" -> get(method, () -> quotes(exchange));
                case "/api/rate" -> get(method, () -> rate(exchange));
                case "/api/convert" -> get(method, () -> convert(exchange));
                case "/api/history" -> get(method, () -> history(exchange));
                case "/api/status" -> get(method, () -> HttpExchanges.sendJson(exchange, 200, JsonViews.status(market, version, mode)));
                case "/api/stream" -> get(method, () -> stream(exchange));
                case "/api/hot" -> {
                    if (!"POST".equals(method)) {
                        throw new HttpExchanges.MethodNotAllowedException(method);
                    }
                    hot(exchange);
                }
                default -> HttpExchanges.sendError(exchange, 404, "Unknown API endpoint " + path);
            }
        } catch (AssetCatalog.UnknownAssetException e) {
            HttpExchanges.sendError(exchange, 404, e.getMessage());
        } catch (HttpExchanges.BadRequestException | IllegalArgumentException e) {
            HttpExchanges.sendError(exchange, 400, e.getMessage());
        } catch (HttpExchanges.MethodNotAllowedException e) {
            exchange.getResponseHeaders().set("Allow", "/api/hot".equals(path) ? "POST" : "GET, HEAD");
            HttpExchanges.sendError(exchange, 405, e.getMessage());
        } catch (DataUnavailableException e) {
            HttpExchanges.sendError(exchange, 503, e.getMessage());
        } catch (IOException e) {
            throw e; // the client went away - nothing we can send any more
        } catch (RuntimeException e) {
            LOG.log(WARNING, "Request " + exchange.getRequestURI() + " failed", e);
            HttpExchanges.sendError(exchange, 500, "Internal error: " + e.getClass().getSimpleName());
        } finally {
            exchange.close();
        }
    }

    @FunctionalInterface
    private interface Action {
        void run() throws IOException;
    }

    private static void get(String method, Action action) throws IOException {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            throw new HttpExchanges.MethodNotAllowedException(method);
        }
        action.run();
    }

    private void quotes(HttpExchange exchange) throws IOException {
        market.touch();
        HttpExchanges.sendJson(exchange, 200, JsonViews.quotes(market.snapshot(), market.clock().instant(), market.missing()));
    }

    private void rate(HttpExchange exchange) throws IOException {
        Map<String, String> params = HttpExchanges.queryParams(exchange);
        Asset base = asset(HttpExchanges.required(params, "base"));
        Asset quote = asset(HttpExchanges.required(params, "quote"));
        PairQuote pair = market.pair(base, quote, MAX_QUOTE_AGE);
        HttpExchanges.sendJson(exchange, 200, JsonViews.rate(pair));
    }

    private void convert(HttpExchange exchange) throws IOException {
        Map<String, String> params = HttpExchanges.queryParams(exchange);
        double amount = parseAmount(HttpExchanges.optional(params, "amount").orElse("1"));
        Asset from = asset(HttpExchanges.required(params, "from"));
        Asset to = asset(HttpExchanges.required(params, "to"));
        MassUnit fromUnit = HttpExchanges.optional(params, "fromUnit").map(ApiHandler::massUnit).orElse(null);
        MassUnit toUnit = HttpExchanges.optional(params, "toUnit").map(ApiHandler::massUnit).orElse(null);

        PairQuote pair = market.pair(from, to, MAX_QUOTE_AGE);
        double unitRate = CrossRates.unitRate(from, fromUnit, to, toUnit, pair);
        HttpExchanges.sendJson(exchange, 200,
                JsonViews.conversion(amount, from, fromUnit, to, toUnit, amount * unitRate, unitRate, pair));
    }

    private void history(HttpExchange exchange) throws IOException {
        Map<String, String> params = HttpExchanges.queryParams(exchange);
        Asset base = asset(HttpExchanges.required(params, "base"));
        Asset quote = asset(HttpExchanges.required(params, "quote"));
        String rangeText = HttpExchanges.optional(params, "range").orElse("1M");
        HistoryRange range = HistoryRange.parse(rangeText)
                .orElseThrow(() -> new HttpExchanges.BadRequestException("Unknown range '" + rangeText
                        + "' - use 1D, 1W, 1M, 3M, 1Y, 5Y or MAX"));
        PairHistory history = market.history(base, quote, range);
        HttpExchanges.sendJson(exchange, 200, JsonViews.history(history));
    }

    private void stream(HttpExchange exchange) throws IOException {
        Map<String, String> params = HttpExchanges.queryParams(exchange);
        HttpExchanges.optional(params, "hot").ifPresent(list -> market.markHot(knownAssets(List.of(list.split(",")))));
        sse.handle(exchange);
    }

    private void hot(HttpExchange exchange) throws IOException {
        JsonNode body;
        try {
            body = Json.parse(HttpExchanges.readBody(exchange));
        } catch (IOException e) {
            throw new HttpExchanges.BadRequestException("Body must be JSON like {\"assets\": [\"XAU\", \"EUR\"]}");
        }
        JsonNode list = body.path("assets");
        if (!list.isArray()) {
            throw new HttpExchanges.BadRequestException("Body must be JSON like {\"assets\": [\"XAU\", \"EUR\"]}");
        }
        List<String> codes = new ArrayList<>();
        list.forEach(node -> codes.add(node.asText()));
        market.markHot(knownAssets(codes));
        HttpExchanges.addSecurityHeaders(exchange);
        HttpExchanges.sendEmpty(exchange, 204);
    }

    /** Resolves codes, silently ignoring unknown ones (the dashboard may have stale localStorage). */
    private List<Asset> knownAssets(List<String> codes) {
        return codes.stream()
                .limit(MAX_HOT_ASSETS)
                .map(code -> market.catalog().find(code.trim()))
                .flatMap(java.util.Optional::stream)
                .distinct()
                .toList();
    }

    private Asset asset(String code) {
        return market.catalog().require(code);
    }

    private static MassUnit massUnit(String text) {
        return MassUnit.parse(text).orElseThrow(() ->
                new HttpExchanges.BadRequestException("Unknown unit '" + text + "' - use oz, g, kg, lb or t"));
    }

    /** Accepts "1234.5", "1234,5" and "1,234.5" (see {@link Amounts#parse}); rejects negative or absurd values. */
    static double parseAmount(String text) {
        return Amounts.parse(text).orElseThrow(() -> new HttpExchanges.BadRequestException(
                "'" + text + "' is not a valid amount (a number between 0 and 1e15)"));
    }
}
