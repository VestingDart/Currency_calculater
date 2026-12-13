package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.PricePoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.DoubleBinaryOperator;

/**
 * Combines two price series, e.g. "gold in USD" and "euro in USD" into "gold in EUR".
 *
 * <p>The tricky part is that two series rarely have the same timestamps: currencies do not trade
 * on weekends but Bitcoin does, the ECB publishes one rate per day while Yahoo delivers 5-minute
 * bars, ... The solution is an "as-of join": walk through all timestamps of both series in order
 * and always use the most recent known value of the other series ("forward fill").
 *
 * <p>If at least one of the series is daily (or coarser), both are first reduced to one value per
 * UTC day - otherwise a daily series combined with an intraday one would produce saw-tooth charts.
 */
public final class SeriesMath {

    private static final long DAY_MILLIS = 86_400_000L;

    private SeriesMath() {
    }

    /** {@code a / b} at every common point in time (price of A in B, when both are in USD). */
    public static List<PricePoint> divide(List<PricePoint> a, boolean aIntraday,
                                          List<PricePoint> b, boolean bIntraday) {
        return combine(a, aIntraday, b, bIntraday, (x, y) -> x / y);
    }

    /** {@code a * b} at every common point in time (e.g. DAX in EUR × EUR in USD = DAX in USD). */
    public static List<PricePoint> multiply(List<PricePoint> a, boolean aIntraday,
                                            List<PricePoint> b, boolean bIntraday) {
        return combine(a, aIntraday, b, bIntraday, (x, y) -> x * y);
    }

    /** {@code 1 / value} for every point. */
    public static List<PricePoint> invert(List<PricePoint> points) {
        List<PricePoint> result = new ArrayList<>(points.size());
        for (PricePoint point : points) {
            if (point.value() != 0) {
                result.add(new PricePoint(point.time(), 1.0 / point.value()));
            }
        }
        return result;
    }

    /** Multiplies every value by a constant factor. */
    public static List<PricePoint> scale(List<PricePoint> points, double factor) {
        List<PricePoint> result = new ArrayList<>(points.size());
        for (PricePoint point : points) {
            result.add(new PricePoint(point.time(), point.value() * factor));
        }
        return result;
    }

    /**
     * The as-of join described in the class comment.
     *
     * @return points at the union of both time axes, starting as soon as both series have a value
     */
    static List<PricePoint> combine(List<PricePoint> a, boolean aIntraday,
                                    List<PricePoint> b, boolean bIntraday, DoubleBinaryOperator operator) {
        if (a.isEmpty() || b.isEmpty()) {
            return List.of();
        }
        boolean intraday = aIntraday && bIntraday;
        TreeMap<Long, Double> left = intraday ? toMap(a) : byDay(a);
        TreeMap<Long, Double> right = intraday ? toMap(b) : byDay(b);

        TreeSet<Long> times = new TreeSet<>(left.keySet());
        times.addAll(right.keySet());

        List<PricePoint> result = new ArrayList<>(times.size());
        Double lastLeft = null;
        Double lastRight = null;
        for (long time : times) {
            Double l = left.get(time);
            Double r = right.get(time);
            if (l != null) {
                lastLeft = l;
            }
            if (r != null) {
                lastRight = r;
            }
            if (lastLeft != null && lastRight != null) {
                double value = operator.applyAsDouble(lastLeft, lastRight);
                if (Double.isFinite(value) && value > 0) {
                    result.add(new PricePoint(time, value));
                }
            }
        }
        return result;
    }

    private static TreeMap<Long, Double> toMap(List<PricePoint> points) {
        TreeMap<Long, Double> map = new TreeMap<>();
        for (PricePoint point : points) {
            map.put(point.time(), point.value());
        }
        return map;
    }

    /** One value per UTC day: the last one of that day, keyed by the day's start (00:00 UTC). */
    static TreeMap<Long, Double> byDay(List<PricePoint> points) {
        TreeMap<Long, Double> map = new TreeMap<>();
        for (PricePoint point : points) {
            long day = Math.floorDiv(point.time(), DAY_MILLIS) * DAY_MILLIS;
            map.put(day, point.value()); // points are sorted, so the last one of the day wins
        }
        return map;
    }

    /**
     * Reduces a series to at most {@code maxPoints} points, keeping the first and the last point
     * and, within every bucket, the minimum and the maximum - so peaks do not disappear from charts.
     */
    public static List<PricePoint> downsample(List<PricePoint> points, int maxPoints) {
        if (maxPoints < 4 || points.size() <= maxPoints) {
            return points;
        }
        int buckets = (maxPoints - 2) / 2;
        int inner = points.size() - 2; // all points except the first and the last
        Map<Long, PricePoint> kept = new TreeMap<>();
        kept.put(points.getFirst().time(), points.getFirst());
        for (int bucket = 0; bucket < buckets; bucket++) {
            // Whole-number maths, so the last bucket ends exactly before the last point. (With
            // doubles, 59 × (121 / 59.0) is 120.99999999999999, and one point was never looked at.)
            int from = 1 + (int) ((long) bucket * inner / buckets);
            int to = 1 + (int) ((long) (bucket + 1) * inner / buckets);
            PricePoint min = null;
            PricePoint max = null;
            for (int i = from; i < to; i++) {
                PricePoint p = points.get(i);
                if (min == null || p.value() < min.value()) {
                    min = p;
                }
                if (max == null || p.value() > max.value()) {
                    max = p;
                }
            }
            if (min != null) {
                kept.put(min.time(), min);
                kept.put(max.time(), max);
            }
        }
        kept.put(points.getLast().time(), points.getLast());
        return new ArrayList<>(kept.values());
    }
}
