package io.github.vestingdart.currencycalculator.provider.frankfurter;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.http.HttpFetcher;
import io.github.vestingdart.currencycalculator.http.RateLimiter;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.AbstractHttpProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.util.Json;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Official daily reference rates of central banks, served by <a href="https://frankfurter.dev">Frankfurter</a>
 * (open source, free, no API key).
 *
 * <p>Frankfurter has two API versions, and this provider uses both:
 * <ul>
 *   <li><b>v1</b>: the reference rates of the European Central Bank - about 30 currencies, back to 1999,
 *       in a long-established format. A time series {@code /v1/2026-12-02..?base=USD&symbols=EUR,GBP}
 *       (no end date means "until the latest day") returns
 *       <pre>{"amount":1.0,"base":"USD","start_date":"2026-12-02","end_date":"2026-12-11",
 * "rates":{"2026-12-10":{"EUR":0.9268,"GBP":0.7735},"2026-12-11":{"EUR":0.9257,"GBP":0.7729}}}</pre></li>
 *   <li><b>v2</b>: about 200 currencies from 84 central banks.
 *       {@code /v2/rates?base=USD&quotes=AED,EUR&from=2026-12-02&to=2026-12-12} returns one flat row per
 *       currency and day:
 *       <pre>[{"date":"2026-12-11","base":"USD","quote":"AED","rate":3.6725}, ...]</pre>
 *       This format is newer and only partly verified, so it is parsed tolerantly.</li>
 * </ul>
 * The ECB currencies come from v1. v2 serves all other currencies and is the fallback whenever v1
 * fails or does not deliver a currency.
 *
 * <p>Every rate means "units of X per 1 USD", so the USD price of X is {@code 1 / rate}. Rates exist
 * for business days only (weekends and holidays are simply missing), so the "previous close" is the
 * rate of the business day before the latest one.
 */
public final class FrankfurterProvider extends AbstractHttpProvider {

    public static final String ID = "frankfurter";

    private static final String BASE_URL = "https://api.frankfurter.dev";

    /** Everything v1 (the ECB reference rates) knows. Other codes are never sent to v1. */
    private static final Set<String> V1_CURRENCIES = Set.of(
            "AUD", "BRL", "CAD", "CHF", "CNY", "CZK", "DKK", "EUR", "GBP", "HKD",
            "HUF", "IDR", "ILS", "INR", "ISK", "JPY", "KRW", "MXN", "MYR", "NOK",
            "NZD", "PHP", "PLN", "RON", "SEK", "SGD", "THB", "TRY", "USD", "ZAR");

    /** First day of the ECB reference rates - where the "MAX" chart starts. */
    private static final LocalDate FIRST_DAY = LocalDate.of(1999, 1, 4);

    /** Quotes look back this many days - normally enough to see the latest two business days. */
    private static final int QUOTE_LOOKBACK_DAYS = 10;

    /** Longer series are thinned to at most this many points - still plenty for a chart. */
    private static final int MAX_HISTORY_POINTS = 1500;

    public FrankfurterProvider(HttpFetcher http, Clock clock) {
        super(http, new RateLimiter(2, 4), clock);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Frankfurter (ECB & central banks)";
    }

    @Override
    public String website() {
        return "https://frankfurter.dev";
    }

    @Override
    public boolean supportsQuotes(Asset asset) {
        return symbolOf(asset).isPresent();
    }

    @Override
    public boolean supportsHistory(Asset asset, HistoryRange range) {
        boolean dailyRange = switch (range) {
            case D1 -> false; // one rate per day cannot draw a 1-day chart
            case W1, M1, M3, Y1, Y5, MAX -> true;
        };
        return dailyRange && symbolOf(asset).isPresent();
    }

    @Override
    public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
        List<String> symbols = assets.stream()
                .map(FrankfurterProvider::symbolOf)
                .flatMap(Optional::stream)
                .distinct()
                .toList();
        if (symbols.isEmpty()) {
            return Map.of();
        }

        // Ten days contain the latest AND the previous business day, even across holidays such as
        // Christmas. (After an unusually long closure only one day may be left: previousClose is then null.)
        LocalDate today = today();
        LocalDate from = today.minusDays(QUOTE_LOOKBACK_DAYS);
        Map<String, NavigableMap<LocalDate, Double>> rates = new HashMap<>();
        List<ProviderException> failures = new ArrayList<>();

        // 1) The ECB currencies from v1. The open end ("2026-12-02..") means "until the latest day".
        List<String> ecbSymbols = symbols.stream().filter(V1_CURRENCIES::contains).toList();
        if (!ecbSymbols.isEmpty()) {
            try {
                rates.putAll(fetchV1(from + "..", ecbSymbols));
            } catch (ProviderException e) {
                failures.add(e);
            }
        }

        // 2) All other currencies - and every ECB currency that v1 did not deliver - from v2.
        List<String> missing = symbols.stream().filter(symbol -> !rates.containsKey(symbol)).toList();
        if (!missing.isEmpty()) {
            try {
                rates.putAll(fetchV2(from, today, missing));
            } catch (ProviderException e) {
                failures.add(e);
            }
        }

        if (rates.isEmpty() && !failures.isEmpty()) {
            throw firstOf(failures); // nothing worked at all
        }

        Map<String, ProviderQuote> quotes = new HashMap<>();
        for (Asset asset : assets) {
            Optional<String> symbol = symbolOf(asset);
            if (symbol.isEmpty() || !rates.containsKey(symbol.get())) {
                continue; // not a Frankfurter currency, or no API had a rate - the next provider may have one
            }
            NavigableMap<LocalDate, Double> daily = rates.get(symbol.get());
            Map.Entry<LocalDate, Double> latest = daily.lastEntry();
            Map.Entry<LocalDate, Double> previous = daily.lowerEntry(latest.getKey()); // the business day before
            quotes.put(asset.code(), new ProviderQuote(
                    asset.code(),
                    1.0 / latest.getValue(),
                    previous == null ? null : 1.0 / previous.getValue(),
                    Asset.USD,
                    startOfDay(latest.getKey()),
                    ID,
                    Freshness.DAILY));
        }
        return quotes;
    }

    @Override
    public PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException {
        if (!supportsHistory(asset, range)) {
            throw ProviderException.noData(ID, "No " + range.label() + " history for " + asset.code()
                    + " (Frankfurter has one rate per business day, for currencies only)");
        }
        String symbol = symbolOf(asset).orElseThrow(); // present - supportsHistory() checked it
        LocalDate today = today();
        LocalDate wanted = today.minusDays(range.span().toDays());
        LocalDate from = wanted.isBefore(FIRST_DAY) ? FIRST_DAY : wanted; // "MAX" starts with the euro in 1999

        List<PricePoint> points = new ArrayList<>();
        fetchDailyRates(symbol, from, today).forEach((date, perUsd) ->
                points.add(new PricePoint(startOfDay(date).toEpochMilli(), 1.0 / perUsd)));
        return new PriceSeries(asset.code(), Asset.USD, thin(points, MAX_HISTORY_POINTS), ID, false);
    }

    /** Daily rates of one currency: from v1 for ECB currencies, from v2 for all others and if v1 fails. */
    private NavigableMap<LocalDate, Double> fetchDailyRates(String symbol, LocalDate from, LocalDate to)
            throws ProviderException {
        ProviderException v1Failure = null;
        if (V1_CURRENCIES.contains(symbol)) {
            try {
                NavigableMap<LocalDate, Double> rates = fetchV1(from + ".." + to, List.of(symbol)).get(symbol);
                if (rates != null) {
                    return rates;
                }
            } catch (ProviderException e) {
                v1Failure = e; // try v2 below
            }
        }
        try {
            NavigableMap<LocalDate, Double> rates = fetchV2(from, to, List.of(symbol)).get(symbol);
            if (rates == null) {
                throw ProviderException.noData(ID, "No " + symbol + " rates between " + from + " and " + to);
            }
            return rates;
        } catch (ProviderException v2Failure) {
            if (v1Failure != null) {
                v2Failure.addSuppressed(v1Failure); // keep the v1 error for the log
            }
            throw v2Failure;
        }
    }

    /**
     * Fetches a v1 time series and returns currency code → (business day → units per 1 USD), each
     * currency's days sorted oldest first.
     *
     * @param period {@code "2026-11-11..2026-12-12"}, or open-ended {@code "2026-12-02.."} (until the latest day)
     */
    private Map<String, NavigableMap<LocalDate, Double>> fetchV1(String period, List<String> symbols)
            throws ProviderException {
        JsonNode root = getJson(BASE_URL + "/v1/" + period + "?base=USD&symbols=" + joinEncoded(symbols));
        Optional<String> base = Json.text(root, "base");
        if (base.isPresent() && !base.get().equalsIgnoreCase(Asset.USD)) {
            throw new ProviderException(ID, "Expected rates for 1 USD from v1 but got rates for " + base.get());
        }
        JsonNode days = root.path("rates");
        if (!days.isObject()) {
            throw new ProviderException(ID, "v1 response has no 'rates' object");
        }

        // "rates": { "2026-12-10": { "EUR": 0.9268, ... }, "2026-12-11": { ... } }
        Map<String, NavigableMap<LocalDate, Double>> rates = new HashMap<>();
        for (Map.Entry<String, JsonNode> day : days.properties()) {
            Optional<LocalDate> date = parseDate(day.getKey());
            if (date.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, JsonNode> rate : day.getValue().properties()) {
                Optional<Double> perUsd = Json.number(rate.getValue()).filter(v -> v > 0);
                if (perUsd.isPresent()) {
                    addRate(rates, rate.getKey(), date.get(), perUsd.get());
                }
            }
        }
        rates.keySet().retainAll(symbols); // only what we asked for
        return rates;
    }

    /**
     * Fetches v2 rows from {@code from} to {@code to} (both inclusive); same result format as
     * {@link #fetchV1(String, List)}.
     */
    private Map<String, NavigableMap<LocalDate, Double>> fetchV2(LocalDate from, LocalDate to, List<String> symbols)
            throws ProviderException {
        JsonNode root = getJson(BASE_URL + "/v2/rates?base=USD&quotes=" + joinEncoded(symbols)
                + "&from=" + from + "&to=" + to);
        JsonNode rows = rowsOf(root)
                .orElseThrow(() -> new ProviderException(ID, "Unexpected v2 response: no array of rates"));

        // [ {"date": "2026-12-11", "base": "USD", "quote": "AED", "rate": 3.6725}, ... ]
        Map<String, NavigableMap<LocalDate, Double>> rates = new HashMap<>();
        for (JsonNode row : rows) {
            Optional<String> quote = Json.text(row, "quote");
            Optional<Double> perUsd = Json.number(row, "rate").filter(v -> v > 0);
            Optional<LocalDate> date = Json.text(row, "date").flatMap(FrankfurterProvider::parseDate);
            boolean perDollar = Json.text(row, "base").map(base -> base.equalsIgnoreCase(Asset.USD)).orElse(true);
            if (quote.isPresent() && perUsd.isPresent() && date.isPresent() && perDollar) {
                addRate(rates, quote.get(), date.get(), perUsd.get());
            }
            // Any other row is incomplete - skip it instead of failing the whole answer.
        }
        rates.keySet().retainAll(symbols); // only what we asked for
        return rates;
    }

    /** v2 rows come as a top-level array - or, to be safe, inside a "rates" or "data" field. */
    private static Optional<JsonNode> rowsOf(JsonNode root) {
        if (root.isArray()) {
            return Optional.of(root);
        }
        for (String field : List.of("rates", "data")) {
            if (root.path(field).isArray()) {
                return Optional.of(root.path(field));
            }
        }
        return Optional.empty();
    }

    private static void addRate(Map<String, NavigableMap<LocalDate, Double>> rates,
                                String symbol, LocalDate date, double perUsd) {
        rates.computeIfAbsent(symbol.toUpperCase(Locale.ROOT), key -> new TreeMap<>()).put(date, perUsd);
    }

    /**
     * Keeps every n-th point so that at most {@code maxPoints} remain. The newest point is always
     * kept, because the chart must end at the current rate.
     */
    private static List<PricePoint> thin(List<PricePoint> points, int maxPoints) {
        if (points.size() <= maxPoints) {
            return points;
        }
        int step = (int) Math.ceil(points.size() / (double) (maxPoints - 1)); // one slot stays free for the newest
        List<PricePoint> thinned = new ArrayList<>();
        for (int i = 0; i < points.size(); i += step) {
            thinned.add(points.get(i));
        }
        if (!thinned.getLast().equals(points.getLast())) {
            thinned.add(points.getLast());
        }
        return thinned;
    }

    /** Frankfurter's code for an asset - only for currencies, and not for the US dollar (our base). */
    private static Optional<String> symbolOf(Asset asset) {
        if (asset.category() != AssetCategory.FIAT || asset.isUsd()) {
            return Optional.empty();
        }
        return asset.sourceSymbol(ID).map(symbol -> symbol.trim().toUpperCase(Locale.ROOT));
    }

    /** Joins codes with commas for a query parameter, e.g. {@code EUR,GBP}. */
    private static String joinEncoded(List<String> symbols) {
        return symbols.stream().map(AbstractHttpProvider::encode).collect(Collectors.joining(","));
    }

    /** Parses "2026-12-11"; a date-time such as "2026-12-11T00:00:00Z" is cut to its date. */
    private static Optional<LocalDate> parseDate(String text) {
        String day = text.length() > 10 ? text.substring(0, 10) : text;
        try {
            return Optional.of(LocalDate.parse(day));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** The first failure, with the later ones attached as "suppressed" so that no detail gets lost. */
    private static ProviderException firstOf(List<ProviderException> failures) {
        ProviderException first = failures.getFirst();
        failures.stream().skip(1).forEach(first::addSuppressed);
        return first;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
