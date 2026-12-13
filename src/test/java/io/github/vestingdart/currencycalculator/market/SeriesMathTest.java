package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.PricePoint;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Combining, inverting and thinning out price series. */
class SeriesMathTest {

    /** A point at a UTC time given to the minute, e.g. {@code point("2026-12-11T09:05", 50)}. */
    private static PricePoint point(String utcMinute, double value) {
        return new PricePoint(Instant.parse(utcMinute + ":00Z").toEpochMilli(), value);
    }

    /** {@code size} points one minute apart; the values zig-zag between 100 and 109. */
    private static List<PricePoint> zigZag(int size) {
        List<PricePoint> points = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            points.add(new PricePoint(i * 60_000L, 100 + (i * 7 % 10)));
        }
        return points;
    }

    // ---------------------------------------------------------------- divide / multiply

    @Test
    void divideJoinsBothSeriesOnAllTheirTimesWithForwardFill() {
        List<PricePoint> gold = List.of(point("2026-12-11T09:00", 100), point("2026-12-11T09:10", 110),
                point("2026-12-11T09:20", 120));
        List<PricePoint> euro = List.of(point("2026-12-11T09:05", 2), point("2026-12-11T09:20", 4));

        List<PricePoint> goldInEuro = SeriesMath.divide(gold, true, euro, true);

        assertThat(goldInEuro).containsExactly(
                point("2026-12-11T09:05", 50),  // gold of 09:00 (still valid) / euro of 09:05
                point("2026-12-11T09:10", 55),  // new gold / euro of 09:05 (still valid)
                point("2026-12-11T09:20", 30)); // both new
    }

    @Test
    void neverUsesAValueBeforeItIsKnown() {
        // At 09:00 the euro rate of 09:05 is not known yet: no point rather than a peek into the future.
        // And at 09:10 the rate of 09:20 is not known yet either - the one of 09:05 is used.
        List<PricePoint> gold = List.of(point("2026-12-11T09:00", 100), point("2026-12-11T09:10", 110));
        List<PricePoint> euro = List.of(point("2026-12-11T09:05", 2), point("2026-12-11T09:20", 4));

        List<PricePoint> goldInEuro = SeriesMath.divide(gold, true, euro, true);

        assertThat(goldInEuro).first().isEqualTo(point("2026-12-11T09:05", 50));
        assertThat(goldInEuro).contains(point("2026-12-11T09:10", 55));
    }

    @Test
    void multiplyJoinsTheSameWay() {
        // The DAX in euros times the euro in dollars is the DAX in dollars.
        List<PricePoint> daxInEuro = List.of(point("2026-12-11T09:00", 20_000), point("2026-12-11T09:15", 20_100));
        List<PricePoint> euroInDollars = List.of(point("2026-12-11T09:00", 1.25), point("2026-12-11T09:10", 1.5));

        List<PricePoint> daxInDollars = SeriesMath.multiply(daxInEuro, true, euroInDollars, true);

        assertThat(daxInDollars).containsExactly(
                point("2026-12-11T09:00", 25_000),
                point("2026-12-11T09:10", 30_000),
                point("2026-12-11T09:15", 30_150));
    }

    @Test
    void aDailySeriesMakesTheResultDailyWithOneValuePerUtcDay() {
        // Daily reference rates (no rate on the 10th) and an intraday series.
        List<PricePoint> daily = List.of(point("2026-12-08T00:00", 10), point("2026-12-09T00:00", 11),
                point("2026-12-11T00:00", 13));
        List<PricePoint> intraday = List.of(
                point("2026-12-08T06:00", 2), point("2026-12-08T18:00", 4), // the last value of the day counts
                point("2026-12-09T12:00", 5),
                point("2026-12-10T12:00", 8),
                point("2026-12-11T23:59", 10));

        assertThat(SeriesMath.divide(daily, false, intraday, true)).containsExactly(
                point("2026-12-08T00:00", 2.5),    // 10 / 4
                point("2026-12-09T00:00", 2.2),    // 11 / 5
                point("2026-12-10T00:00", 1.375),  // 11 (still the rate of the 9th) / 8
                point("2026-12-11T00:00", 1.3));   // 13 / 10
        // It does not matter which side is the daily one.
        assertThat(SeriesMath.divide(intraday, true, daily, false)).containsExactly(
                point("2026-12-08T00:00", 4.0 / 10),
                point("2026-12-09T00:00", 5.0 / 11),
                point("2026-12-10T00:00", 8.0 / 11),
                point("2026-12-11T00:00", 10.0 / 13));
    }

    @Test
    void daysAreUtcDays() {
        // 23:59 and 00:00 are one minute apart but on two different days.
        List<PricePoint> intraday = List.of(point("2026-12-10T08:00", 1), point("2026-12-10T23:59", 2),
                point("2026-12-11T00:00", 3));
        List<PricePoint> one = List.of(point("2026-12-10T00:00", 1), point("2026-12-11T00:00", 1));

        assertThat(SeriesMath.multiply(intraday, true, one, false))
                .containsExactly(point("2026-12-10T00:00", 2), point("2026-12-11T00:00", 3));
    }

    @Test
    void resultsThatAreNotPositiveNumbersAreLeftOut() {
        List<PricePoint> a = List.of(point("2026-12-11T09:00", 1), point("2026-12-11T09:01", 0),
                point("2026-12-11T09:02", 3));
        List<PricePoint> b = List.of(point("2026-12-11T09:00", 0), point("2026-12-11T09:01", 2),
                point("2026-12-11T09:02", 2));

        // 1 / 0 is infinite and 0 / 2 is zero: neither is a price.
        assertThat(SeriesMath.divide(a, true, b, true)).containsExactly(point("2026-12-11T09:02", 1.5));
    }

    @Test
    void anEmptySeriesGivesAnEmptyResult() {
        List<PricePoint> some = List.of(point("2026-12-11T09:00", 1));

        assertThat(SeriesMath.divide(List.of(), true, some, true)).isEmpty();
        assertThat(SeriesMath.multiply(some, false, List.of(), false)).isEmpty();
    }

    // ---------------------------------------------------------------- invert / scale

    @Test
    void invertTurnsEveryValueUpsideDownAndSkipsZeros() {
        List<PricePoint> euro = List.of(point("2026-12-11T09:00", 1.25), point("2026-12-11T09:01", 0),
                point("2026-12-11T09:02", 2));

        assertThat(SeriesMath.invert(euro))
                .containsExactly(point("2026-12-11T09:00", 0.8), point("2026-12-11T09:02", 0.5));
    }

    @Test
    void scaleMultipliesEveryValue() {
        List<PricePoint> points = List.of(point("2026-12-11T09:00", 2), point("2026-12-11T09:01", 3));

        assertThat(SeriesMath.scale(points, 1.5))
                .containsExactly(point("2026-12-11T09:00", 3), point("2026-12-11T09:01", 4.5));
    }

    // ---------------------------------------------------------------- downsample

    @Test
    void shortSeriesAreLeftAlone() {
        List<PricePoint> ten = zigZag(10);

        assertThat(SeriesMath.downsample(ten, 10)).isEqualTo(ten);
        assertThat(SeriesMath.downsample(ten, 3)).isEqualTo(ten); // fewer than 4 points make no sense
    }

    @Test
    void downsampleKeepsTheFirstAndTheLastPointAndTheExtremesOfEveryBucket() {
        // 10 points, at most 6: the first, the last, and the lowest and highest of two buckets
        double[] values = {10, 5, 7, 9, 6, 8, 3, 12, 4, 11};
        List<PricePoint> points = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            points.add(new PricePoint(i, values[i]));
        }

        List<PricePoint> thinned = SeriesMath.downsample(points, 6);

        assertThat(thinned).containsExactly(
                points.get(0),                 // first
                points.get(1), points.get(3),  // bucket 1 (5, 7, 9, 6): lowest 5, highest 9
                points.get(6), points.get(7),  // bucket 2 (8, 3, 12, 4): lowest 3, highest 12
                points.get(9));                // last
    }

    @Test
    void theSecondToLastPointIsNotLostToRounding() {
        // 123 points thinned to the 120 points of a sparkline: with floating-point bucket borders the
        // last bucket ended one point too early, and a peak right before the end disappeared.
        List<PricePoint> points = new ArrayList<>(zigZag(123));
        PricePoint peak = new PricePoint(points.get(121).time(), 500);
        points.set(121, peak);

        assertThat(SeriesMath.downsample(points, 120)).contains(peak);
    }

    @Test
    void downsampleRespectsTheLimitAndKeepsEveryExtremeForManySizes() {
        for (int maxPoints : new int[] {4, 5, 6, 7, 10, 33, 120, 1500}) {
            for (int size = maxPoints + 1; size <= maxPoints + 300; size++) {
                List<PricePoint> points = new ArrayList<>(zigZag(size));
                // The lowest value right after the first point, the highest right before the last one.
                PricePoint low = new PricePoint(points.get(1).time(), 1);
                PricePoint high = new PricePoint(points.get(size - 2).time(), 1000);
                points.set(1, low);
                points.set(size - 2, high);

                List<PricePoint> thinned = SeriesMath.downsample(points, maxPoints);

                String situation = size + " points thinned to " + maxPoints;
                assertThat(thinned).as(situation).hasSizeLessThanOrEqualTo(maxPoints);
                assertThat(thinned.getFirst()).as(situation).isEqualTo(points.getFirst());
                assertThat(thinned.getLast()).as(situation).isEqualTo(points.getLast());
                assertThat(thinned).as(situation).contains(low, high);
                assertThat(thinned).as(situation).isSortedAccordingTo((x, y) -> Long.compare(x.time(), y.time()));
                Set<PricePoint> original = new HashSet<>(points);
                assertThat(thinned.stream().allMatch(original::contains)).as(situation + ": only original points")
                        .isTrue();
            }
        }
    }
}
