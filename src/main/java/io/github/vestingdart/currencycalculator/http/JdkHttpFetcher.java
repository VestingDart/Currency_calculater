package io.github.vestingdart.currencycalculator.http;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * {@link HttpFetcher} based on the JDK's built-in {@link HttpClient} (no extra library needed).
 *
 * <ul>
 *   <li>Sends an honest, browser-compatible {@code User-Agent} - some APIs (Yahoo) reject requests
 *       without one.</li>
 *   <li>Keeps cookies between requests, like a browser would.</li>
 *   <li>Uses short timeouts so that one slow provider never blocks the dashboard.</li>
 * </ul>
 */
public final class JdkHttpFetcher implements HttpFetcher {

    private final HttpClient client;
    private final String userAgent;
    private final Duration requestTimeout;

    public JdkHttpFetcher(String userAgent, Duration connectTimeout, Duration requestTimeout) {
        this.userAgent = userAgent;
        this.requestTimeout = requestTimeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();
    }

    /** Creates a fetcher with sensible defaults for the given application version. */
    public static JdkHttpFetcher withDefaults(String appVersion) {
        return new JdkHttpFetcher(
                "Mozilla/5.0 (compatible; currency-calculator/" + appVersion + ")",
                Duration.ofSeconds(8),
                Duration.ofSeconds(15));
    }

    @Override
    public HttpResponseData get(URI uri, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(requestTimeout)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json, text/plain, */*");
        headers.forEach(request::setHeader);

        HttpResponse<String> response = client.send(request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new HttpResponseData(
                response.statusCode(),
                response.body(),
                response.headers().firstValue("Retry-After"));
    }
}
