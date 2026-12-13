package io.github.vestingdart.currencycalculator.provider.demo;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simulated prices for the {@code --demo} mode: works offline, never hits a rate limit, and is
 * clearly marked as {@link Freshness#SIMULATED} everywhere in the UI.
 *
 * <h2>How the prices are generated</h2>
 * Each asset's (log) price is a sum of ~28 sine waves with periods from 10 minutes to 8 years and
 * random phases. Long waves get bigger amplitudes, which makes the curve look like a real market
 * (a "random walk") at every zoom level. Because the price is a pure function of time, the live
 * price, the intraday sparkline and the 5-year chart are always consistent with each other.
 *
 * <p>At 2026-12-12 00:00 UTC every price equals its anchor in {@code catalog/demo-prices.json}
 * (real daily rates of that day for currencies, metals and crypto; illustrative values otherwise).
 */
public final class DemoProvider implements MarketDataProvider {

    public static final String ID = "demo";

    private static final Instant ANCHOR_TIME = Instant.parse("2026-12-12T00:00:00Z");
    private static final double SECONDS_PER_YEAR = 365.25 * 24 * 3600;
    private static final double MIN_PERIOD = 10 * 60;               // 10 minutes
    private static final double MAX_PERIOD = 8 * SECONDS_PER_YEAR;   // 8 years
    private static final double PERIOD_RATIO = 1.6;

    private static final Set<String> PEGGED = Set.of("HKD", "SAR", "AED", "KWD", "CNY", "DKK");
    private static final Set<String> VOLATILE_FIAT = Set.of("TRY", "ARS", "NGN", "EGP", "UAH", "RUB");

    private final Clock clock;
    private final Map<String, Double> anchors;
    private final double[] periods;
    private final Map<String, Wave> waves = new ConcurrentHashMap<>();

    /** The sine components of one asset. */
    private record Wave(double[] amplitudes, double[] phases, double offset) {
    }

    public DemoProvider(Clock clock) {
        this(clock, loadAnchors());
    }

    DemoProvider(Clock clock, Map<String, Double> anchors) {
        this.clock = clock;
        this.anchors = Map.copyOf(anchors);
        List<Double> list = new ArrayList<>();
        for (double p = MIN_PERIOD; p <= MAX_PERIOD; p *= PERIOD_RATIO) {
            list.add(p);
        }
        this.periods = list.stream().mapToDouble(Double::doubleValue).toArray();
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Demo data (simulated)";
    }

    @Override
    public String website() {
        return "https://github.com/vestingdart/currency_calculater";
    }

    @Override
    public boolean supportsQuotes(Asset asset) {
        return !asset.isUsd();
    }

    @Override
    public boolean supportsHistory(Asset asset, HistoryRange range) {
        return !asset.isUsd();
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) {
        Instant now = clock.instant();
        Instant dayStart = now.truncatedTo(ChronoUnit.DAYS);
        Map<String, ProviderQuote> quotes = new HashMap<>();
        for (Asset asset : assets) {
            if (asset.isUsd()) {
                continue;
            }
            List<PricePoint> intraday = sample(asset, now.minus(Duration.ofDays(1)), now, Duration.ofMinutes(15));
            quotes.put(asset.code(), new ProviderQuote(asset.code(), nativePrice(asset, now), nativePrice(asset, dayStart),
                    currency(asset), now, ID, Freshness.SIMULATED, intraday));
        }
        return quotes;
    }

    @Override
    public PriceSeries fetchHistory(Asset asset, HistoryRange range) {
        Instant now = clock.instant();
        Duration step = switch (range) {
            case D1 -> Duration.ofMinutes(5);
            case W1 -> Duration.ofMinutes(30);
            case M1 -> Duration.ofHours(1);
            case M3, Y1 -> Duration.ofDays(1);
            case Y5 -> Duration.ofDays(7);
            case MAX -> Duration.ofDays(30);
        };
        Duration span = range == HistoryRange.MAX ? Duration.ofDays(20 * 365) : range.span();
        return new PriceSeries(asset.code(), currency(asset), sample(asset, now.minus(span), now, step), ID, range.intraday());
    }

    /**
     * Like real exchanges, stock indices are quoted in their own currency (the DAX in euros), so
     * the demo exercises the same currency conversion as live data. Everything else is in USD.
     */
    private String currency(Asset asset) {
        return asset.priceCurrency() != null && anchors.containsKey(asset.priceCurrency())
                ? asset.priceCurrency() : Asset.USD;
    }

    /** The simulated price in {@link #currency(Asset)}. */
    private double nativePrice(Asset asset, Instant time) {
        String currency = currency(asset);
        double price = price(asset, time);
        return currency.equals(Asset.USD) ? price : price / anchors.get(currency);
    }

    /**
     * The simulated price of one unit of {@code asset} at {@code time}: in USD, except for assets
     * with a price currency, where it is USD at the anchor's exchange rate (see {@link #nativePrice}).
     */
    public double price(Asset asset, Instant time) {
        double anchor = anchors.getOrDefault(asset.code(), 100.0);
        Wave wave = waves.computeIfAbsent(asset.code(), code -> createWave(asset));
        return anchor * Math.exp(logOffset(wave, time) - wave.offset());
    }

    private List<PricePoint> sample(Asset asset, Instant from, Instant to, Duration step) {
        List<PricePoint> points = new ArrayList<>();
        long stepMillis = step.toMillis();
        long start = Math.floorDiv(from.toEpochMilli(), stepMillis) * stepMillis + stepMillis;
        for (long t = start; t < to.toEpochMilli(); t += stepMillis) {
            points.add(new PricePoint(t, nativePrice(asset, Instant.ofEpochMilli(t))));
        }
        points.add(new PricePoint(to.toEpochMilli(), nativePrice(asset, to)));
        return points;
    }

    private double logOffset(Wave wave, Instant time) {
        double seconds = time.getEpochSecond() + time.getNano() / 1e9;
        double sum = 0;
        for (int k = 0; k < periods.length; k++) {
            sum += wave.amplitudes()[k] * Math.sin(2 * Math.PI * seconds / periods[k] + wave.phases()[k]);
        }
        return sum;
    }

    /**
     * Amplitudes grow with the square root of the period (like a random walk) and are scaled so
     * that the typical one-day move matches the asset's annual volatility.
     */
    private Wave createWave(Asset asset) {
        double volatility = volatility(asset);
        double day = 24 * 3600;
        double sum = 0;
        for (double period : periods) {
            sum += period * (1 - Math.cos(2 * Math.PI * day / period));
        }
        double c = volatility * volatility * (day / SECONDS_PER_YEAR) / sum;

        SplittableRandom random = new SplittableRandom(asset.code().hashCode() * 2654435761L);
        double[] amplitudes = new double[periods.length];
        double[] phases = new double[periods.length];
        for (int k = 0; k < periods.length; k++) {
            amplitudes[k] = Math.sqrt(c * periods[k]);
            phases[k] = random.nextDouble() * 2 * Math.PI;
        }
        Wave partial = new Wave(amplitudes, phases, 0);
        return new Wave(amplitudes, phases, logOffset(partial, ANCHOR_TIME));
    }

    private static double volatility(Asset asset) {
        String code = asset.code();
        AssetCategory category = asset.category();
        return switch (category) {
            case FIAT -> PEGGED.contains(code) ? 0.015 : VOLATILE_FIAT.contains(code) ? 0.22 : 0.08;
            case METAL -> switch (code) {
                case "XAU" -> 0.16;
                case "XAG" -> 0.30;
                case "XPD" -> 0.38;
                default -> 0.26;
            };
            case ENERGY -> "NATGAS".equals(code) ? 0.60 : 0.34;
            case AGRICULTURE -> 0.28;
            case INDEX -> 0.17;
            case CRYPTO -> switch (code) {
                case "BTC" -> 0.55;
                case "ETH" -> 0.70;
                default -> 0.90;
            };
        };
    }

    private static Map<String, Double> loadAnchors() {
        try (InputStream in = DemoProvider.class.getResourceAsStream("/catalog/demo-prices.json")) {
            if (in == null) {
                return Map.of();
            }
            JsonNode usd = Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).path("usd");
            Map<String, Double> anchors = new HashMap<>();
            for (Map.Entry<String, JsonNode> entry : usd.properties()) {
                Json.number(entry.getValue()).filter(v -> v > 0).ifPresent(v -> anchors.put(entry.getKey(), v));
            }
            return anchors;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read demo-prices.json", e);
        }
    }
}
