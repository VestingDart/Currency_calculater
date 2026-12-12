package io.github.vestingdart.currencycalculator.provider;

import java.time.Duration;
import java.util.Optional;

/**
 * Thrown when a data provider cannot deliver data: network error, HTTP error, unexpected JSON, ...
 *
 * <p>The {@code MarketDataService} catches it and simply asks the next provider in the fallback
 * chain, so one broken API never breaks the dashboard.
 */
public class ProviderException extends Exception {

    private final String providerId;
    private final int httpStatus;

    public ProviderException(String providerId, String message) {
        this(providerId, message, 0, null);
    }

    public ProviderException(String providerId, String message, Throwable cause) {
        this(providerId, message, 0, cause);
    }

    public ProviderException(String providerId, String message, int httpStatus, Throwable cause) {
        super("[" + providerId + "] " + message, cause);
        this.providerId = providerId;
        this.httpStatus = httpStatus;
    }

    /** Id of the provider that failed. */
    public String providerId() {
        return providerId;
    }

    /** HTTP status code of the failed request, or 0 if the request never got a response. */
    public int httpStatus() {
        return httpStatus;
    }

    /** How long to wait before retrying, if the provider told us. */
    public Optional<Duration> retryAfter() {
        return Optional.empty();
    }
}
