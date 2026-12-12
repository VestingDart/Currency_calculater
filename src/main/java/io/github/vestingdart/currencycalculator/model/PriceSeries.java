package io.github.vestingdart.currencycalculator.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * A price history of one asset, as delivered by a provider (in the provider's currency).
 *
 * @param asset    asset code
 * @param currency ISO code of the currency of {@code points} (sub-units already resolved)
 * @param points   price points sorted by time, oldest first (sorted and de-duplicated on creation)
 * @param source   id of the provider that delivered the series
 * @param intraday {@code true} if the points are intraday bars, {@code false} for daily or longer bars
 */
public record PriceSeries(String asset, String currency, List<PricePoint> points, String source, boolean intraday) {

    public PriceSeries {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(source, "source");
        points = sortedUnique(points == null ? List.of() : points);
    }

    public boolean isEmpty() {
        return points.isEmpty();
    }

    /** Sorts by time and keeps the last value for duplicate timestamps. */
    private static List<PricePoint> sortedUnique(List<PricePoint> input) {
        List<PricePoint> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingLong(PricePoint::time));
        List<PricePoint> result = new ArrayList<>(sorted.size());
        for (PricePoint point : sorted) {
            if (!result.isEmpty() && result.getLast().time() == point.time()) {
                result.set(result.size() - 1, point);
            } else {
                result.add(point);
            }
        }
        return List.copyOf(result);
    }
}
