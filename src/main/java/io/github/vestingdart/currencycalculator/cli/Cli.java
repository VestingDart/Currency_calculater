package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.market.CrossRates;
import io.github.vestingdart.currencycalculator.market.DataUnavailableException;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.PairHistory;
import io.github.vestingdart.currencycalculator.market.PairQuote;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.Quote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.util.Amounts;

import java.io.BufferedReader;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The command line calculator: {@code convert}, {@code rate}, {@code list} and the interactive
 * mode. This is the grown-up version of the original program, which asked for an amount in
 * euros and multiplied it with a fixed rate of 1.09.
 */
public final class Cli {

    /** Exit code for success. */
    public static final int OK = 0;
    /** Exit code when market data could not be loaded. */
    public static final int FAILED = 1;
    /** Exit code for invalid input. */
    public static final int USAGE = 2;

    private static final Duration MAX_AGE = Duration.ofSeconds(60);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String SPARK = "▁▂▃▄▅▆▇█";

    private final MarketDataService market;
    private final Terminal term;
    private final ZoneId zone;
    private Asset home;

    public Cli(MarketDataService market, Terminal term, Asset home, ZoneId zone) {
        this.market = market;
        this.term = term;
        this.home = home;
        this.zone = zone;
    }

    private AssetCatalog catalog() {
        return market.catalog();
    }

    // ------------------------------------------------------------------------------------------
    // convert
    // ------------------------------------------------------------------------------------------

    /** {@code convert 100 EUR to USD}. */
    public int convert(List<String> args) {
        ConversionQuery query;
        try {
            query = ConversionQuery.parse(args, catalog(), home);
        } catch (IllegalArgumentException e) {
            term.error(e.getMessage());
            return USAGE;
        }
        PairQuote pair;
        try {
            pair = market.pair(query.from(), query.to(), MAX_AGE);
        } catch (DataUnavailableException e) {
            term.error(e.getMessage());
            return FAILED;
        }
        double unitRate = CrossRates.unitRate(query.from(), query.fromUnit(), query.to(), query.toUnit(), pair);
        double result = query.amount() * unitRate;

        boolean money = query.toUnit() == null && query.to().category() == AssetCategory.FIAT;
        String formatted = money ? Amounts.money(result) : Amounts.format(result);
        term.println();
        term.println("  " + query.describeFrom() + " = " + term.bold(formatted + " " + query.describeTo()));
        term.println();
        String fromLabel = (query.fromUnit() != null ? query.fromUnit().id() + " " : "") + query.from().code();
        term.println(term.dim("  1 " + fromLabel + " = " + Amounts.format(unitRate) + " " + query.describeTo()
                + term.sep() + "1 " + query.describeTo() + " = " + Amounts.format(1 / unitRate) + " " + fromLabel));
        term.println(term.dim("  " + sourceLine(pair)));
        term.println();
        return OK;
    }

    // ------------------------------------------------------------------------------------------
    // rate
    // ------------------------------------------------------------------------------------------

    /** {@code rate XAU EUR}, {@code rate XAU/EUR} or {@code rate gold} (in the home currency). */
    public int rate(List<String> args) {
        List<String> words = new ArrayList<>();
        for (String arg : args) {
            for (String part : arg.split("[/\\s]+")) {
                if (!part.isBlank() && !Set.of("to", "in", "vs", "gegen").contains(part.toLowerCase(Locale.ROOT))) {
                    words.add(part);
                }
            }
        }
        if (words.isEmpty() || words.size() > 2) {
            term.error("Usage: rate BASE [QUOTE], e.g. \"rate XAU EUR\", \"rate EUR/USD\" or \"rate bitcoin\".");
            return USAGE;
        }
        Asset base;
        Asset quote;
        try {
            base = find(words.getFirst());
            quote = words.size() == 2 ? find(words.get(1)) : defaultQuote(base);
        } catch (IllegalArgumentException e) {
            term.error(e.getMessage());
            return USAGE;
        }
        PairQuote pair;
        try {
            pair = market.pair(base, quote, MAX_AGE);
        } catch (DataUnavailableException e) {
            term.error(e.getMessage());
            return FAILED;
        }

        term.println();
        term.println("  " + term.bold(base.code() + "/" + quote.code()) + "  "
                + term.bold(Amounts.format(pair.rate())) + " " + quote.code() + "   "
                + term.change(pair.changePercent()) + term.dim(pair.changePercent() != null ? "  vs. previous close" : ""));
        String perUnit = base.hasMass() ? ", per " + unitLabel(base) : "";
        term.println(term.dim("  " + base.name() + " in " + quote.name() + perUnit));
        if (pair.previous() != null) {
            term.println(term.dim("  Previous close " + Amounts.format(pair.previous()) + " " + quote.code()));
        }
        if (base.hasMass()) {
            double perGram = CrossRates.unitRate(base, MassUnit.G, quote, null, pair);
            double perKilo = CrossRates.unitRate(base, MassUnit.KG, quote, null, pair);
            term.println(term.dim("  1 g = " + Amounts.format(perGram) + " " + quote.code()
                    + term.sep() + "1 kg = " + Amounts.format(perKilo) + " " + quote.code()));
        }
        term.println(term.dim("  1 " + quote.code() + " = " + Amounts.format(1 / pair.rate()) + " " + base.code()));
        sparkline(base, quote).ifPresent(line -> term.println("  " + line + term.dim("  last 24 hours")));
        term.println(term.dim("  " + sourceLine(pair)));
        term.println();
        return OK;
    }

    /** Stock indices in their own currency (DAX in EUR), everything else in the home currency. */
    private Asset defaultQuote(Asset base) {
        if (base.priceCurrency() != null) {
            return find(base.priceCurrency());
        }
        return base.equals(home) ? catalog().usd() : home;
    }

    private String unitLabel(Asset asset) {
        return MassUnit.parse(asset.unit()).map(MassUnit::label).orElse(asset.unit());
    }

    /** A one-line chart of the last day, only on terminals that can show it. */
    private Optional<String> sparkline(Asset base, Asset quote) {
        if (!term.color() || !term.unicode()) {
            return Optional.empty();
        }
        try {
            PairHistory history = market.history(base, quote, HistoryRange.D1);
            return Optional.of(sparkline(history.points(), 48));
        } catch (RuntimeException e) {
            return Optional.empty(); // a chart is nice to have; no data is not an error here
        }
    }

    static String sparkline(List<PricePoint> points, int width) {
        if (points.size() < 2) {
            return "";
        }
        int buckets = Math.min(width, points.size());
        double[] values = new double[buckets];
        for (int b = 0; b < buckets; b++) {
            int from = b * points.size() / buckets;
            int to = Math.max(from + 1, (b + 1) * points.size() / buckets);
            double sum = 0;
            for (int i = from; i < to; i++) {
                sum += points.get(i).value();
            }
            values[b] = sum / (to - from);
        }
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double v : values) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        StringBuilder line = new StringBuilder();
        for (double v : values) {
            int level = max > min ? (int) Math.round((v - min) / (max - min) * (SPARK.length() - 1)) : SPARK.length() / 2;
            line.append(SPARK.charAt(level));
        }
        return line.toString();
    }

    // ------------------------------------------------------------------------------------------
    // list
    // ------------------------------------------------------------------------------------------

    /** {@code list [category] [--in CODE]}: current prices of everything, grouped by category. */
    public int list(List<String> args, Optional<String> in) {
        Asset target;
        List<AssetCategory> categories;
        try {
            target = in.map(this::find).orElse(home);
            categories = categories(args);
        } catch (IllegalArgumentException e) {
            term.error(e.getMessage());
            return USAGE;
        }

        Map<AssetCategory, List<Asset>> byCategory = catalog().byCategory();
        boolean anything = false;
        if (!target.isUsd()) {
            market.refresh(List.of(target));
        }
        for (AssetCategory category : categories) {
            List<Asset> assets = byCategory.getOrDefault(category, List.of()).stream()
                    .filter(asset -> !asset.equals(target))
                    .toList();
            if (assets.isEmpty()) {
                continue;
            }
            term.println();
            // Index points are always in the index's own currency (the DAX in euros) - converting
            // them would produce numbers nobody knows.
            boolean ownCurrency = category == AssetCategory.INDEX;
            term.println(term.bold(category.label()) + term.dim(ownCurrency ? "  in points" : "  in " + target.code()));
            List<Asset> toLoad = new ArrayList<>(assets.stream().filter(a -> !a.isUsd()).toList());
            if (ownCurrency) {
                assets.stream().map(a -> find(a.defaultQuoteCurrency())).filter(a -> !a.isUsd()).distinct()
                        .forEach(toLoad::add);
            }
            market.refresh(toLoad);
            for (Asset asset : assets) {
                Asset rowTarget = ownCurrency ? find(asset.defaultQuoteCurrency()) : target;
                Optional<Quote> targetQuote = market.quote(rowTarget.code());
                Optional<Quote> quote = market.quote(asset.code());
                String code = Terminal.padRight(asset.code(), 8);
                String name = Terminal.padRight(shorten(asset.name(), 26), 27);
                if (quote.isEmpty() || targetQuote.isEmpty()) {
                    term.println("  " + code + name + term.dim(Terminal.padLeft("unavailable", 16)));
                    continue;
                }
                anything = true;
                PairQuote pair = CrossRates.pair(quote.get(), targetQuote.get());
                String unit = isCommodity(asset) ? term.dim(" /" + asset.unit())
                        : ownCurrency ? term.dim(" " + rowTarget.code()) : "";
                term.println("  " + code + name
                        + Terminal.padLeft(Amounts.format(pair.rate()), 16) + Terminal.padRight(unit, 8)
                        + Terminal.padLeft(term.change(pair.changePercent()), 12) + "  "
                        + term.dim(sourceOf(quote.get(), targetQuote.get())));
            }
        }
        term.println();
        if (!anything) {
            term.error("No prices could be loaded. Run the 'doctor' command to check the data sources.");
            return FAILED;
        }
        return OK;
    }

    /** Where a row's price comes from; for USD (the pricing base) that is the target's source. */
    private String sourceOf(Quote quote, Quote target) {
        Quote relevant = Asset.USD.equals(quote.asset()) ? target : quote;
        if (Asset.USD.equals(relevant.asset())) {
            return "";
        }
        return providerName(relevant.source()) + freshnessSuffix(relevant.freshness());
    }

    private static boolean isCommodity(Asset asset) {
        return asset.category() == AssetCategory.METAL || asset.category() == AssetCategory.ENERGY
                || asset.category() == AssetCategory.AGRICULTURE;
    }

    private List<AssetCategory> categories(List<String> args) {
        if (args.isEmpty()) {
            return List.of(AssetCategory.values());
        }
        List<AssetCategory> result = new ArrayList<>();
        for (String arg : args) {
            result.add(category(arg));
        }
        return result;
    }

    static AssetCategory category(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        return switch (t) {
            case "fiat", "currency", "currencies", "fx", "forex", "waehrungen", "währungen" -> AssetCategory.FIAT;
            case "metal", "metals", "metalle", "precious" -> AssetCategory.METAL;
            case "energy", "energie", "oil", "commodities" -> AssetCategory.ENERGY;
            case "agriculture", "agri", "agrar", "food", "softs", "grains" -> AssetCategory.AGRICULTURE;
            case "index", "indices", "indexes", "indizes", "stocks", "aktien" -> AssetCategory.INDEX;
            case "crypto", "cryptos", "krypto", "coins" -> AssetCategory.CRYPTO;
            default -> throw new IllegalArgumentException("Unknown category '" + text
                    + "'. Use currencies, metals, energy, agriculture, indices or crypto.");
        };
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 3) + "...";
    }

    // ------------------------------------------------------------------------------------------
    // interactive
    // ------------------------------------------------------------------------------------------

    /** A small read-eval-print loop, like the original Scanner program but for everything. */
    public int interactive(BufferedReader in, String banner) throws IOException {
        term.println(banner);
        term.println(term.dim("  Examples:  " + String.join(term.sep(),
                "100 EUR to USD", "1 oz gold in EUR", "250g silver CHF", "rate BTC", "list metals")));
        term.println(term.dim("  Type 'help' for all commands and 'quit' to exit. Home currency: " + home.code()));
        while (true) {
            term.out().print(term.prompt());
            term.out().flush();
            String line = in.readLine();
            if (line == null) {
                term.println();
                return OK;
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            List<String> words = List.of(line.split("\\s+"));
            String command = words.getFirst().toLowerCase(Locale.ROOT);
            List<String> rest = words.subList(1, words.size());
            switch (command) {
                case "quit", "exit", "q", "bye", "tschüss", "ende" -> {
                    return OK;
                }
                case "help", "?", "hilfe" -> printInteractiveHelp();
                case "convert", "c", "conv" -> convert(rest); // as on the command line
                case "rate", "r", "kurs" -> rate(rest);
                case "list", "ls", "liste" -> listInteractive(rest);
                case "home" -> setHome(rest);
                case "search", "find", "suche" -> search(rest);
                default -> convert(words);
            }
        }
    }

    private void listInteractive(List<String> rest) {
        List<String> categories = new ArrayList<>();
        Optional<String> in = Optional.empty();
        for (int i = 0; i < rest.size(); i++) {
            String word = rest.get(i);
            if ((word.equalsIgnoreCase("in") || word.equalsIgnoreCase("--in")) && i + 1 < rest.size()) {
                in = Optional.of(rest.get(++i));
            } else {
                categories.add(word);
            }
        }
        list(categories, in);
    }

    private void setHome(List<String> rest) {
        if (rest.size() != 1) {
            term.println("  Home currency: " + home.code() + term.dim("  (change it with: home CHF)"));
            return;
        }
        try {
            Asset asset = find(rest.getFirst());
            if (asset.category() != AssetCategory.FIAT) {
                term.error(asset.code() + " (" + asset.name() + ") is not a currency. Prices are shown in a currency,"
                        + " e.g. home CHF.");
                return;
            }
            home = asset;
            term.println("  Home currency is now " + term.bold(home.code()) + " (" + home.name() + ").");
        } catch (IllegalArgumentException e) {
            term.error(e.getMessage());
        }
    }

    private void search(List<String> rest) {
        String needle = String.join(" ", rest).trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (Asset asset : catalog().all()) {
            boolean matches = needle.isEmpty()
                    || asset.code().toLowerCase(Locale.ROOT).contains(needle)
                    || asset.name().toLowerCase(Locale.ROOT).contains(needle)
                    || asset.names().values().stream().anyMatch(n -> n.toLowerCase(Locale.ROOT).contains(needle))
                    || asset.aliases().stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains(needle));
            if (matches) {
                term.println("  " + Terminal.padRight(asset.code(), 8) + asset.name()
                        + term.dim("  " + asset.category().label().toLowerCase(Locale.ROOT)
                        + (asset.aliases().isEmpty() ? "" : ", also: " + String.join(", ", asset.aliases()))));
                shown++;
            }
        }
        if (shown == 0) {
            term.println("  Nothing found for '" + needle + "'.");
        }
    }

    private void printInteractiveHelp() {
        term.println("""
                  <amount> [unit] <from> [to] [unit] <to>   convert, e.g. 100 EUR to USD, 2.5 kg silver in CHF
                  <asset>                                   price of one unit in your home currency, e.g. gold
                  rate <base> [quote]                       price, daily change and 24h chart, e.g. rate XAU EUR
                  list [category] [in <code>]               all prices, e.g. list metals in CHF
                  search <text>                             find codes, e.g. search dollar
                  home <code>                               change the home currency
                  quit                                      leave
                Units for metals and commodities: g, kg, oz (troy ounce), lb, t
                Categories: currencies, metals, energy, agriculture, indices, crypto""".indent(2).stripTrailing());
    }

    // ------------------------------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------------------------------

    private Asset find(String text) {
        return catalog().find(text).orElseThrow(() -> new IllegalArgumentException(Suggestions.unknownAsset(catalog(), text)));
    }

    private String sourceLine(PairQuote pair) {
        Set<String> names = new LinkedHashSet<>();
        for (String source : List.of(pair.baseSource(), pair.quoteSource())) {
            if (!"fixed".equals(source)) {
                names.add(providerName(source));
            }
        }
        String sources = names.isEmpty() ? "fixed" : String.join(" + ", names);
        String freshness = pair.freshness() == Freshness.SIMULATED ? "" : freshnessLabel(pair.freshness()) + ", ";
        return "Source: " + sources + ", " + freshness + timeLabel(pair.time(), pair.freshness());
    }

    private String providerName(String id) {
        return market.providers().stream()
                .filter(p -> p.id().equals(id))
                .map(MarketDataProvider::displayName)
                .findFirst()
                .orElse(id);
    }

    static String freshnessLabel(Freshness freshness) {
        return switch (freshness) {
            case LIVE -> "live";
            case DELAYED -> "delayed";
            case DAILY -> "daily reference rate";
            case SIMULATED -> "simulated (demo mode)";
        };
    }

    private static String freshnessSuffix(Freshness freshness) {
        return switch (freshness) {
            case LIVE -> "";
            case DELAYED -> ", delayed";
            case DAILY -> ", daily";
            case SIMULATED -> "";
        };
    }

    private String timeLabel(Instant time, Freshness freshness) {
        ZonedDateTime local = time.atZone(zone);
        LocalDate today = LocalDate.ofInstant(market.clock().instant(), zone); // the market's clock, as in tests
        if (freshness == Freshness.DAILY || !local.toLocalDate().equals(today)) {
            return "as of " + local.toLocalDate();
        }
        return "as of " + local.format(TIME);
    }
}
