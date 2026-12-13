package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;

import java.util.List;

/**
 * Price history of one pair, e.g. gold in EUR over one month.
 *
 * @param base     asset that is priced
 * @param quote    asset the price is expressed in
 * @param range    requested range
 * @param intraday {@code true} if the points are intraday bars
 * @param points   points sorted by time (at least two)
 * @param sources  providers used for the two legs (base first)
 */
public record PairHistory(String base, String quote, HistoryRange range, boolean intraday,
                          List<PricePoint> points, List<String> sources) {

    public PairHistory {
        points = List.copyOf(points);
        sources = List.copyOf(sources);
        if (points.isEmpty()) {
            throw new IllegalArgumentException("A history needs at least one point");
        }
    }

    public double first() {
        return points.getFirst().value();
    }

    public double last() {
        return points.getLast().value();
    }

    public double high() {
        return points.stream().mapToDouble(PricePoint::value).max().orElseThrow();
    }

    public double low() {
        return points.stream().mapToDouble(PricePoint::value).min().orElseThrow();
    }

    /** Change from the first to the last point in percent. */
    public double changePercent() {
        return (last() / first() - 1.0) * 100.0;
    }
}
