package io.github.vestingdart.currencycalculator.model;

/**
 * One point of a price series.
 *
 * @param time  timestamp in epoch milliseconds (UTC)
 * @param value price at that time
 */
public record PricePoint(long time, double value) {

    public PricePoint {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Price must be a finite number but was " + value);
        }
    }
}
