package io.github.vestingdart.currencycalculator.provider;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.HttpResponseData;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;

/**
 * Base class for providers that talk to a JSON web API.
 *
 * <p>It takes care of the boring but important parts, so that subclasses only contain the
 * API-specific URL building and parsing:
 * <ul>
 *   <li>client-side rate limiting ({@link RateLimiter}),</li>
 *   <li>turning HTTP errors into {@link ProviderException}s,</li>
 *   <li>backing off after HTTP 429 "Too Many Requests" (exponentially, honouring {@code Retry-After}),</li>
 *   <li>JSON parsing.</li>
 * </ul>
 */
public abstract class AbstractHttpProvider implements MarketDataProvider {

    private static final Duration MIN_BACKOFF = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(15);
    private static final int MAX_ERROR_BODY_CHARS = 200;

    protected final HttpFetcher http;
    protected final Clock clock;
    private final RateLimiter limiter;

    private final Object backoffLock = new Object();
    private Instant cooldownUntil;
    private Duration nextBackoff = MIN_BACKOFF;

    protected AbstractHttpProvider(HttpFetcher http, RateLimiter limiter, Clock clock) {
        this.http = http;
        this.limiter = limiter;
        this.clock = clock;
    }

    @Override
    public Optional<Instant> cooldownUntil() {
        synchronized (backoffLock) {
            if (cooldownUntil != null && clock.instant().isBefore(cooldownUntil)) {
                return Optional.of(cooldownUntil);
            }
            return Optional.empty();
        }
    }

    /** GETs {@code url} and parses the body as JSON. */
    protected JsonNode getJson(String url) throws ProviderException {
        return getJson(URI.create(url), Map.of());
    }

    /** GETs {@code uri} with extra headers and parses the body as JSON. */
    protected JsonNode getJson(URI uri, Map<String, String> headers) throws ProviderException {
        String body = getText(uri, headers);
        try {
            return Json.parse(body);
        } catch (JsonProcessingException e) {
            throw new ProviderException(id(), "Invalid JSON from " + uri.getHost() + ": " + shorten(body), e);
        }
    }

    /**
     * GETs {@code uri} and returns the body of a successful (2xx) response.
     *
     * @throws RateLimitedException if the provider answered 429 or is still cooling down
     * @throws ProviderException    for every other failure
     */
    protected String getText(URI uri, Map<String, String> headers) throws ProviderException {
        throwIfCoolingDown();

        HttpResponseData response;
        try {
            limiter.acquire();
            // Waiting for the limiter can take seconds - meanwhile another request may have got a 429.
            throwIfCoolingDown();
            response = http.get(uri, headers);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(id(), "Interrupted while calling " + uri.getHost(), e);
        } catch (IOException e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new ProviderException(id(), "Network error calling " + uri.getHost() + ": " + reason, e);
        }

        if (response.status() == 429) {
            Duration wait = startBackoff(response.retryAfter());
            throw new RateLimitedException(id(), "Too many requests (HTTP 429) - pausing for "
                    + wait.toSeconds() + " s", wait);
        }
        if (!response.isSuccess()) {
            // "Not found" and "bad request" (404 for an unknown symbol, 400 for a range the plan
            // does not include) concern only this request. A refusal (401, 403 - e.g. we are
            // blocked), server errors and anything unusual concern every request: the provider's fault.
            int status = response.status();
            throw new ProviderException(id(), "HTTP " + status + " from " + uri.getHost() + " "
                    + uri.getPath() + ": " + shorten(response.body()), status, null, !isRequestError(status));
        }
        resetBackoff();
        return response.body();
    }

    /** Statuses that say something about this one request, not about the provider. */
    private static boolean isRequestError(int status) {
        return status == 400 || status == 404 || status == 410 || status == 422;
    }

    private void throwIfCoolingDown() throws RateLimitedException {
        Optional<Instant> cooling = cooldownUntil();
        if (cooling.isPresent()) {
            throw new RateLimitedException(id(), "Cooling down after 'too many requests' until " + cooling.get(),
                    Duration.between(clock.instant(), cooling.get()));
        }
    }

    /** URL-encodes a query parameter value. */
    protected static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private Duration startBackoff(Optional<String> retryAfterHeader) {
        synchronized (backoffLock) {
            Duration wait = parseRetryAfter(retryAfterHeader).orElse(nextBackoff);
            if (wait.compareTo(MIN_BACKOFF) < 0) {
                wait = MIN_BACKOFF;
            }
            if (wait.compareTo(MAX_BACKOFF) > 0) {
                wait = MAX_BACKOFF;
            }
            cooldownUntil = clock.instant().plus(wait);
            Duration doubled = nextBackoff.multipliedBy(2);
            nextBackoff = doubled.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : doubled;
            return wait;
        }
    }

    /** After a success: the next 429 starts with a short pause again. */
    private void resetBackoff() {
        synchronized (backoffLock) {
            // A request that was sent before a 429 can still come back with 200 after it. That
            // must neither end the pause the server asked for, nor make the next pause shorter.
            if (cooldownUntil != null && clock.instant().isBefore(cooldownUntil)) {
                return;
            }
            cooldownUntil = null;
            nextBackoff = MIN_BACKOFF;
        }
    }

    private Optional<Duration> parseRetryAfter(Optional<String> header) {
        if (header.isEmpty() || header.get().isBlank()) {
            return Optional.empty();
        }
        String value = header.get().trim();
        try {
            return Optional.of(Duration.ofSeconds(Long.parseLong(value)));
        } catch (NumberFormatException ignored) {
            // not a number of seconds - maybe an HTTP date
        }
        try {
            ZonedDateTime when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            Duration wait = Duration.between(clock.instant(), when.toInstant());
            return wait.isNegative() ? Optional.empty() : Optional.of(wait);
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    private static String shorten(String body) {
        String oneLine = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= MAX_ERROR_BODY_CHARS ? oneLine : oneLine.substring(0, MAX_ERROR_BODY_CHARS) + "…";
    }
}
