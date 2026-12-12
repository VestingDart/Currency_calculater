package io.github.vestingdart.currencycalculator.provider;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * The provider answered "too many requests" (HTTP 429) or we are still in the cool-down period
 * after such an answer. Callers should not retry before {@link #retryAfter()}.
 */
public class RateLimitedException extends ProviderException {

    private final Duration retryAfter;

    public RateLimitedException(String providerId, String message, Duration retryAfter) {
        super(providerId, message, 429, null);
        this.retryAfter = Objects.requireNonNull(retryAfter, "retryAfter");
    }

    @Override
    public Optional<Duration> retryAfter() {
        return Optional.of(retryAfter);
    }
}
