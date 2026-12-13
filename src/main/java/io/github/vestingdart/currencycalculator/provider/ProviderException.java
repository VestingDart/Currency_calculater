package io.github.vestingdart.currencycalculator.provider;

import java.time.Duration;
import java.util.Optional;

/**
 * Thrown when a data provider cannot deliver data: network error, HTTP error, unexpected JSON, ...
 *
 * <p>The {@code MarketDataService} catches it and simply asks the next provider in the fallback
 * chain, so one broken API never breaks the dashboard.
 *
 * <p>There are two kinds of failure, see {@link #isProviderFault()}: the provider itself is in
 * trouble (it is down, overloaded or answers garbage), or it works fine but has no data for this
 * one request (an unknown symbol, no history for that range). Only the first kind counts against
 * the provider's health - otherwise one exotic symbol could pause the provider for every asset.
 */
public class ProviderException extends Exception {

    private final String providerId;
    private final int httpStatus;
    private final boolean providerFault;

    /** A fault of the provider itself - the safe default when nobody knows better. */
    public ProviderException(String providerId, String message) {
        this(providerId, message, 0, null);
    }

    /** A fault of the provider itself - the safe default when nobody knows better. */
    public ProviderException(String providerId, String message, Throwable cause) {
        this(providerId, message, 0, cause);
    }

    /** A fault of the provider itself - the safe default when nobody knows better. */
    public ProviderException(String providerId, String message, int httpStatus, Throwable cause) {
        this(providerId, message, httpStatus, cause, true);
    }

    /**
     * Constructor with all details.
     *
     * @param providerFault see {@link #isProviderFault()}
     */
    public ProviderException(String providerId, String message, int httpStatus, Throwable cause,
                             boolean providerFault) {
        super("[" + providerId + "] " + message, cause);
        this.providerId = providerId;
        this.httpStatus = httpStatus;
        this.providerFault = providerFault;
    }

    /**
     * The provider works, but has no data for what was asked - e.g. no price for an unknown symbol
     * or no history for a range. This is not a fault of the provider.
     */
    public static ProviderException noData(String providerId, String message) {
        return new ProviderException(providerId, message, 0, null, false);
    }

    /** Id of the provider that failed. */
    public String providerId() {
        return providerId;
    }

    /** HTTP status code of the failed request, or 0 if the request never got a response. */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * {@code true} if the provider itself is in trouble: a network error, a server error (5xx),
     * "too many requests" (429), a refusal (401, 403) or an answer that cannot be read.
     * {@code false} if only this one request could not be answered: "bad request" or "not found"
     * (400, 404, 410, 422 - e.g. an unknown symbol) or "no data" for the asset or range
     * ({@link #noData}).
     */
    public boolean isProviderFault() {
        return providerFault;
    }

    /** How long to wait before retrying, if the provider told us. */
    public Optional<Duration> retryAfter() {
        return Optional.empty();
    }
}
