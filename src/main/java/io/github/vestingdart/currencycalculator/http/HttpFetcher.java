package io.github.vestingdart.currencycalculator.http;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

/**
 * Minimal HTTP GET abstraction used by all data providers.
 *
 * <p>Production code uses {@link JdkHttpFetcher}; tests plug in a fake that serves recorded JSON
 * fixtures, so the test suite never needs network access.
 */
@FunctionalInterface
public interface HttpFetcher {

    /**
     * Performs an HTTP GET request.
     *
     * @param uri     the URL to fetch
     * @param headers additional request headers (may be empty, never {@code null})
     * @return status code, body and selected headers - also for non-2xx responses
     * @throws IOException          on network errors / timeouts
     * @throws InterruptedException if the calling thread was interrupted while waiting
     */
    HttpResponseData get(URI uri, Map<String, String> headers) throws IOException, InterruptedException;
}
