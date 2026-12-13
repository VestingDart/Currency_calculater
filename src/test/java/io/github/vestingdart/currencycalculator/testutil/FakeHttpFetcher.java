package io.github.vestingdart.currencycalculator.testutil;

import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.HttpResponseData;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * {@link HttpFetcher} for tests: answers requests from a list of rules instead of the network.
 *
 * <pre>{@code
 * FakeHttpFetcher http = new FakeHttpFetcher()
 *         .on("currency-api@latest", Fixtures.read("currencyapi/usd-2026-12-12.min.json"))
 *         .onStatus("pages.dev", 503, "down");
 * }</pre>
 *
 * Rules are checked in the order they were added; the first rule whose URL substring matches
 * wins. Unmatched requests get HTTP 404. All requested URLs are recorded in {@link #requests()}.
 */
public final class FakeHttpFetcher implements HttpFetcher {

    private record Rule(Predicate<URI> matcher, Responder responder) {
    }

    /** Produces a response or throws, like a real network call. */
    @FunctionalInterface
    public interface Responder {
        HttpResponseData respond(URI uri) throws IOException;
    }

    private final List<Rule> rules = new ArrayList<>();
    private final List<URI> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<Map<String, String>> requestHeaders = Collections.synchronizedList(new ArrayList<>());

    /** Answers 200 with {@code body} for every URL containing {@code urlPart}. */
    public FakeHttpFetcher on(String urlPart, String body) {
        return on(urlPart, HttpResponseData.ok(body));
    }

    /** Answers with the given response for every URL containing {@code urlPart}. */
    public FakeHttpFetcher on(String urlPart, HttpResponseData response) {
        rules.add(new Rule(uri -> uri.toString().contains(urlPart), uri -> response));
        return this;
    }

    /** Answers with the given status for every URL containing {@code urlPart}. */
    public FakeHttpFetcher onStatus(String urlPart, int status, String body) {
        return on(urlPart, HttpResponseData.of(status, body));
    }

    /** Throws an {@link IOException} (like a timeout) for every URL containing {@code urlPart}. */
    public FakeHttpFetcher onNetworkError(String urlPart) {
        rules.add(new Rule(uri -> uri.toString().contains(urlPart), uri -> {
            throw new IOException("simulated network error for " + uri);
        }));
        return this;
    }

    /** Fully custom rule. */
    public FakeHttpFetcher on(Predicate<URI> matcher, Responder responder) {
        rules.add(new Rule(matcher, responder));
        return this;
    }

    @Override
    public HttpResponseData get(URI uri, Map<String, String> headers) throws IOException {
        requests.add(uri);
        requestHeaders.add(Map.copyOf(headers));
        for (Rule rule : rules) {
            if (rule.matcher().test(uri)) {
                return rule.responder().respond(uri);
            }
        }
        return HttpResponseData.of(404, "no fake response configured for " + uri);
    }

    /** All URLs requested so far, in order. */
    public List<URI> requests() {
        synchronized (requests) {
            return List.copyOf(requests);
        }
    }

    /** Headers of all requests so far, in the same order as {@link #requests()}. */
    public List<Map<String, String>> requestHeaders() {
        synchronized (requestHeaders) {
            return List.copyOf(requestHeaders);
        }
    }

    /** Number of requested URLs containing {@code urlPart}. */
    public long count(String urlPart) {
        return requests().stream().filter(uri -> uri.toString().contains(urlPart)).count();
    }
}
