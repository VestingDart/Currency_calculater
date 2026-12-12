package io.github.vestingdart.currencycalculator.http;

import java.util.Objects;
import java.util.Optional;

/**
 * The parts of an HTTP response the providers care about.
 *
 * @param status     HTTP status code
 * @param body       response body as text (empty string if there was none)
 * @param retryAfter value of the {@code Retry-After} header if present (seconds or an HTTP date)
 */
public record HttpResponseData(int status, String body, Optional<String> retryAfter) {

    public HttpResponseData {
        body = body == null ? "" : body;
        retryAfter = Objects.requireNonNullElse(retryAfter, Optional.empty());
    }

    /** A 200 response with the given body - handy in tests. */
    public static HttpResponseData ok(String body) {
        return new HttpResponseData(200, body, Optional.empty());
    }

    /** A response with the given status and body. */
    public static HttpResponseData of(int status, String body) {
        return new HttpResponseData(status, body, Optional.empty());
    }

    public boolean isSuccess() {
        return status >= 200 && status < 300;
    }
}
