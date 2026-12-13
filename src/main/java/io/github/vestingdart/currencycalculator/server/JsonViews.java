package io.github.vestingdart.currencycalculator.server;

import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.PairHistory;
import io.github.vestingdart.currencycalculator.market.PairQuote;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.Quote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns domain objects into the JSON structures documented in {@code docs/API.md}.
 *
 * <p>Plain {@link LinkedHashMap}s are used on purpose: the field names of the public API stay
 * visible in one place and do not change when a Java record is refactored.
 */
final class JsonViews {

    /** The asset a fresh dashboard shows first: gold, priced in the home currency. */
    static final String DEFAULT_BASE = "XAU";

    /** Pairs shown in the watchlist of a fresh dashboard, for a given home currency. */
    static List<String> defaultWatchlist(String home) {
        String fx = home.equals("EUR") || home.equals("USD") ? "EUR/USD" : "USD/" + home;
        String yen = home.equals("JPY") ? "EUR/JPY" : "USD/JPY";
        return Stream.of(fx, "XAU/" + home, "BTC/" + home, "XAG/" + home, "BRENT/USD", yen)
                .filter(pair -> !pair.equals(home + "/" + home)) // an asset in itself is always 1
                .toList();
    }

    /** The default quote: the home currency, unless that is the default base itself. */
    static String defaultQuote(String home) {
        return home.equals(DEFAULT_BASE) ? Asset.USD : home;
    }

    private JsonViews() {
    }

    static Map<String, Object> meta(MarketDataService market, String version, String mode, String home) {
        Set<String> providerIds = market.providers().stream().map(MarketDataProvider::id).collect(Collectors.toSet());

        Map<String, Object> app = new LinkedHashMap<>();
        app.put("name", "Currency Calculator");
        app.put("version", version);
        app.put("mode", mode);

        List<Map<String, Object>> categories = new ArrayList<>();
        for (AssetCategory category : AssetCategory.values()) {
            categories.add(map("id", category.name(), "label", category.label()));
        }

        List<Map<String, Object>> assets = new ArrayList<>();
        for (Asset asset : market.catalog().all()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("code", asset.code());
            view.put("name", asset.name());
            view.put("names", asset.names());
            view.put("category", asset.category().name());
            view.put("unit", asset.unit());
            view.put("gramsPerUnit", asset.gramsPerUnit());
            view.put("symbol", asset.symbol());
            view.put("icon", asset.icon());
            view.put("aliases", asset.aliases());
            view.put("priceCurrency", asset.defaultQuoteCurrency());
            view.put("sources", asset.sources().keySet().stream().filter(providerIds::contains).toList());
            assets.add(view);
        }

        List<Map<String, Object>> providers = new ArrayList<>();
        for (MarketDataProvider provider : market.providers()) {
            providers.add(map("id", provider.id(), "name", provider.displayName(), "website", provider.website()));
        }

        List<Map<String, Object>> massUnits = new ArrayList<>();
        for (MassUnit unit : MassUnit.values()) {
            massUnits.add(map("id", unit.id(), "label", unit.label(), "grams", unit.grams()));
        }

        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("base", DEFAULT_BASE);
        defaults.put("quote", defaultQuote(home));
        defaults.put("home", home);
        defaults.put("range", "1M");
        defaults.put("watchlist", defaultWatchlist(home));

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("app", app);
        meta.put("categories", categories);
        meta.put("assets", assets);
        meta.put("providers", providers);
        meta.put("massUnits", massUnits);
        meta.put("defaults", defaults);
        return meta;
    }

    static Map<String, Object> quote(Quote quote) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("usd", quote.usd());
        view.put("prev", quote.previousUsd());
        view.put("changePct", quote.changePercent());
        view.put("time", quote.time().toEpochMilli());
        view.put("source", quote.source());
        view.put("freshness", quote.freshness().name());
        view.put("updated", quote.updatedAt().toEpochMilli());
        view.put("spark", quote.intradayUsd().stream().map(point -> significant(point.value(), 6)).toList());
        return view;
    }

    /**
     * Rounds to a number of significant digits. Sparklines need no 17-digit precision, and the
     * shorter numbers make the live stream's first message about half as big.
     */
    static double significant(double value, int digits) {
        if (value == 0 || !Double.isFinite(value)) {
            return value;
        }
        return new BigDecimal(value).round(new MathContext(digits, RoundingMode.HALF_EVEN)).doubleValue();
    }

    static Map<String, Object> quotes(Map<String, Quote> quotes, Instant now, List<String> missing) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("time", now.toEpochMilli());
        view.put("quotes", quoteMap(quotes));
        if (missing != null) {
            view.put("missing", missing);
        }
        return view;
    }

    static Map<String, Object> quoteMap(Map<String, Quote> quotes) {
        Map<String, Object> map = new LinkedHashMap<>();
        quotes.forEach((code, quote) -> map.put(code, quote(quote)));
        return map;
    }

    static Map<String, Object> rate(PairQuote pair) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("base", pair.base());
        view.put("quote", pair.quote());
        view.put("rate", pair.rate());
        view.put("previous", pair.previous());
        view.put("changePct", pair.changePercent());
        view.put("time", pair.time().toEpochMilli());
        view.put("freshness", pair.freshness().name());
        view.put("sources", List.of(pair.baseSource(), pair.quoteSource()));
        return view;
    }

    static Map<String, Object> conversion(double amount, Asset from, MassUnit fromUnit, Asset to, MassUnit toUnit,
                                          double result, double unitRate, PairQuote pair) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("amount", amount);
        view.put("from", from.code());
        view.put("fromUnit", fromUnit == null ? null : fromUnit.id());
        view.put("to", to.code());
        view.put("toUnit", toUnit == null ? null : toUnit.id());
        view.put("result", result);
        view.put("rate", unitRate);
        view.put("time", pair.time().toEpochMilli());
        view.put("freshness", pair.freshness().name());
        view.put("sources", List.of(pair.baseSource(), pair.quoteSource()));
        return view;
    }

    static Map<String, Object> history(PairHistory history) {
        // [timeMillis, value] pairs - a long and a double, so the time is not written as 1.7E12
        List<Object[]> points = new ArrayList<>(history.points().size());
        for (PricePoint point : history.points()) {
            points.add(new Object[]{point.time(), point.value()});
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("base", history.base());
        view.put("quote", history.quote());
        view.put("range", history.range().label());
        view.put("intraday", history.intraday());
        view.put("points", points);
        view.put("sources", history.sources());
        view.put("first", history.first());
        view.put("last", history.last());
        view.put("high", history.high());
        view.put("low", history.low());
        view.put("changePct", history.changePercent());
        return view;
    }

    static Map<String, Object> status(MarketDataService market, String version, String mode) {
        Instant now = market.clock().instant();
        List<Map<String, Object>> providers = new ArrayList<>();
        for (MarketDataService.ProviderStatus status : market.providerStatus()) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", status.id());
            view.put("name", status.name());
            view.put("website", status.website());
            view.put("state", status.state().name().toLowerCase(java.util.Locale.ROOT));
            view.put("lastSuccess", millis(status.counters().lastSuccess()));
            view.put("lastError", status.counters().lastError());
            view.put("lastErrorAt", millis(status.counters().lastErrorAt()));
            view.put("successCount", status.counters().successCount());
            view.put("errorCount", status.counters().errorCount());
            view.put("cooldownUntil", millis(status.cooldownUntil()));
            providers.add(view);
        }
        List<String> missing = market.missing();
        int total = market.catalog().size();

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("mode", mode);
        view.put("version", version);
        view.put("started", market.started().toEpochMilli());
        view.put("now", now.toEpochMilli());
        view.put("refresh", map("hotSeconds", market.settings().hotInterval().toSeconds(),
                "coldSeconds", market.settings().coldInterval().toSeconds()));
        view.put("providers", providers);
        view.put("assets", map("total", total, "priced", total - missing.size(), "missing", missing));
        return view;
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
