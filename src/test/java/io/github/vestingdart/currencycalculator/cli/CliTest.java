package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.ProviderChains;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The command line calculator with simulated prices. The clock stands at 2026-12-12 00:00 UTC, the
 * moment the demo prices equal the anchors in {@code catalog/demo-prices.json}: 1 EUR = 1.078643 USD,
 * 1 troy ounce of gold = 3,729.418737 USD. The daily change is 0 at that moment.
 */
class CliTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final Instant ANCHOR = Instant.parse("2026-12-12T00:00:00Z");
    private static final String SOURCE_LINE = "  Source: Demo data \\(simulated\\), as of (2026-12-12|00:00)";

    private final MutableClock clock = new MutableClock(ANCHOR);
    private final List<MarketDataService> markets = new ArrayList<>();
    private final MarketDataService market = market(ProviderChains.only(DemoProvider.ID));
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private final Terminal term = new Terminal(new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8), false, false);

    private MarketDataService market(ProviderChains chains) {
        MarketDataService created = new MarketDataService(CATALOG, List.of(new DemoProvider(clock)), chains,
                RefreshSettings.defaults(), clock);
        markets.add(created);
        return created;
    }

    @AfterEach
    void closeMarkets() {
        markets.forEach(MarketDataService::close);
    }

    private Cli cli(String home) {
        return new Cli(market, term, CATALOG.require(home), ZoneOffset.UTC);
    }

    /** A calculator whose data sources all fail. */
    private Cli offline() {
        return new Cli(market(new ProviderChains(Map.of(), Map.of())), term, CATALOG.require("EUR"), ZoneOffset.UTC);
    }

    private List<String> lines() {
        return out.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private String errors() {
        return err.toString(StandardCharsets.UTF_8);
    }

    /**
     * The output lines without the prompts in front. In a terminal, the Enter key of the user ends
     * the prompt line; scripted input is not echoed, so an answer starts right after the "> ".
     */
    private List<String> answers() {
        return lines().stream().map(line -> line.replaceFirst("^(> )+", "")).toList();
    }

    private static List<String> words(String line) {
        return List.of(line.split(" "));
    }

    // ---------------------------------------------------------------- convert

    @Test
    void convertShowsTheResultBothRatesAndTheSource() {
        int exit = cli("EUR").convert(words("100 EUR to USD"));

        assertThat(exit).isEqualTo(Cli.OK);
        assertThat(lines()).containsSubsequence(
                "",
                "  100 EUR = 107.86 USD",
                "",
                "  1 EUR = 1.0786 USD  |  1 USD = 0.9271 EUR");
        assertThat(lines()).anySatisfy(line -> assertThat(line).matches(SOURCE_LINE));
        assertThat(errors()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1 oz gold in EUR   | 1 oz XAU = 3,457.51 EUR",
            "250 g XAG CHF      | 250 g XAG = 303.33 CHF",
            "1 kg XAU in oz XAG | 1 kg XAU = 2,740.90 oz XAG",
            "100 pound to EUR   | 100 GBP = 119.83 EUR",
            "1 pound coffee EUR | 1 lb COFFEE = 3.44 EUR",
            "1000 EUR in BTC    | 1,000 EUR = 0.02248 BTC",
            "1,5 EUR            | 1.5 EUR = 1.62 USD"})
    void convertsMetalsCommoditiesAndCrypto(String typed, String result) {
        assertThat(cli("EUR").convert(words(typed))).isEqualTo(Cli.OK);

        assertThat(lines()).contains("  " + result);
    }

    @Test
    void convertNamesTheUnitInBothRates() {
        cli("EUR").convert(words("1 oz gold in EUR"));

        assertThat(lines()).contains("  1 oz XAU = 3,457.51 EUR  |  1 EUR = 0.0002892 oz XAU");
    }

    @Test
    void convertExplainsWhatIsWrong() {
        assertThat(cli("EUR").convert(words("100 FOO"))).isEqualTo(Cli.USAGE);
        assertThat(errors()).startsWith("Error: Unknown asset 'FOO'.");
        assertThat(lines()).isEmpty();
    }

    @Test
    void convertFailsWhenNoSourceHasAPrice() {
        assertThat(offline().convert(words("100 EUR to USD"))).isEqualTo(Cli.FAILED);
        assertThat(errors()).startsWith("Error: No price available for EUR right now");
    }

    // ---------------------------------------------------------------- rate

    @Test
    void rateShowsThePriceItsChangeAndThePricePerGram() {
        assertThat(cli("EUR").rate(words("XAU EUR"))).isEqualTo(Cli.OK);

        assertThat(lines()).containsSubsequence(
                "  XAU/EUR  3,457.51 EUR   +0.00%  vs. previous close",
                "  Gold in Euro, per troy oz",
                "  Previous close 3,457.51 EUR",
                "  1 g = 111.16 EUR  |  1 kg = 111,161.52 EUR",
                "  1 EUR = 0.0002892 XAU");
        assertThat(lines()).anySatisfy(line -> assertThat(line).matches(SOURCE_LINE));
    }

    @Test
    void rateAcceptsAPairWithASlashAndFillerWords() {
        cli("EUR").rate(words("XAU/EUR"));
        cli("EUR").rate(words("gold to euro"));

        assertThat(lines()).filteredOn(line -> line.startsWith("  XAU/EUR  3,457.51 EUR")).hasSize(2);
    }

    @Test
    void rateUsesTheHomeCurrencyOrTheIndexCurrency() {
        cli("CHF").rate(words("gold"));
        cli("CHF").rate(words("DAX"));
        cli("EUR").rate(words("EUR")); // the home currency itself: in dollars

        assertThat(lines()).contains(
                "  XAU/CHF  3,217.23 CHF   +0.00%  vs. previous close",
                "  DAX/EUR  24,480.00 EUR   +0.00%  vs. previous close",
                "  DAX 40 in Euro",
                "  1 EUR = 0.00004085 DAX",
                "  EUR/USD  1.0786 USD   +0.00%  vs. previous close");
    }

    @Test
    void rateExplainsHowToUseIt() {
        assertThat(cli("EUR").rate(List.of())).isEqualTo(Cli.USAGE);
        assertThat(cli("EUR").rate(words("XAU EUR USD"))).isEqualTo(Cli.USAGE);
        assertThat(cli("EUR").rate(words("FOO"))).isEqualTo(Cli.USAGE);

        assertThat(errors()).contains(
                "Error: Usage: rate BASE [QUOTE], e.g. \"rate XAU EUR\", \"rate EUR/USD\" or \"rate bitcoin\".",
                "Error: Unknown asset 'FOO'.");
        assertThat(offline().rate(words("XAU"))).isEqualTo(Cli.FAILED);
    }

    // ---------------------------------------------------------------- list

    @Test
    void listShowsTheCategoryInTheHomeCurrency() {
        assertThat(cli("EUR").list(List.of("metals"), Optional.empty())).isEqualTo(Cli.OK);

        assertThat(lines()).contains("Metals  in EUR").doesNotContain("Currencies  in EUR");
        assertThat(row("XAU")).matches("  XAU +Gold +3,457\\.51 /troy oz +\\+0\\.00%  Demo data \\(simulated\\)");
        assertThat(row("XAG")).contains("40.56 /troy oz");
        assertThat(row("XCU")).contains("4.7282 /lb");
    }

    @Test
    void listShowsStockIndicesInPointsOfTheirOwnCurrency() {
        cli("CHF").list(List.of("indices"), Optional.empty());

        assertThat(lines()).contains("Stock indices  in points");
        assertThat(row("DAX")).contains("24,480.00 EUR");
        assertThat(row("N225")).contains("50,120.00 JPY");
        assertThat(row("SPX")).contains("6,890.00 USD");
    }

    @Test
    void listInAnotherCurrencyLeavesThatCurrencyOut() {
        cli("EUR").list(List.of("currencies"), Optional.of("CHF"));

        assertThat(lines()).contains("Currencies  in CHF");
        assertThat(row("EUR")).contains("0.9305");
        assertThat(row("USD")).contains("0.8627");
        assertThat(lines()).noneMatch(line -> line.startsWith("  CHF "));
    }

    @Test
    void listRejectsUnknownCategoriesAndCurrencies() {
        assertThat(cli("EUR").list(List.of("gems"), Optional.empty())).isEqualTo(Cli.USAGE);
        assertThat(cli("EUR").list(List.of(), Optional.of("FOO"))).isEqualTo(Cli.USAGE);

        assertThat(errors()).contains(
                "Error: Unknown category 'gems'. Use currencies, metals, energy, agriculture, indices or crypto.",
                "Error: Unknown asset 'FOO'.");
    }

    @Test
    void listFailsWhenNoPriceCouldBeLoaded() {
        assertThat(offline().list(List.of("metals"), Optional.empty())).isEqualTo(Cli.FAILED);

        assertThat(row("XAU")).endsWith("unavailable");
        assertThat(errors()).contains("Error: No prices could be loaded. Run the 'doctor' command to check the data sources.");
    }

    @ParameterizedTest
    @CsvSource({
            "currencies, FIAT", "Währungen, FIAT", "fx, FIAT",
            "metals, METAL", "precious, METAL",
            "oil, ENERGY",
            "grains, AGRICULTURE",
            "indices, INDEX", "aktien, INDEX",
            "krypto, CRYPTO"})
    void knowsCategoriesByManyNames(String typed, AssetCategory category) {
        assertThat(Cli.category(typed)).isEqualTo(category);
    }

    @Test
    void anUnknownCategoryIsAnError() {
        assertThatThrownBy(() -> Cli.category("gems")).isInstanceOf(IllegalArgumentException.class);
    }

    /** The output line of one asset in a list. */
    private String row(String code) {
        return lines().stream()
                .filter(line -> line.startsWith("  " + code + " "))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No row for " + code + " in " + lines()));
    }

    // ---------------------------------------------------------------- interactive

    @Test
    void interactiveModeAnswersLineByLine() throws IOException {
        String input = String.join("\n",
                "help",
                "100 EUR to USD",
                "",
                "rate XAU EUR",
                "home CHF",
                "100 EUR",
                "home gold",
                "home",
                "search silver",
                "foo",
                "convert 100 EUR to USD",
                "list metals in USD",
                "quit",
                "100 EUR to JPY") + "\n";

        int exit = cli("EUR").interactive(new BufferedReader(new StringReader(input)), "Currency Calculator");

        assertThat(exit).isEqualTo(Cli.OK);
        assertThat(lines().getFirst()).isEqualTo("Currency Calculator");
        assertThat(answers()).contains(
                "  Type 'help' for all commands and 'quit' to exit. Home currency: EUR",
                "  Units for metals and commodities: g, kg, oz (troy ounce), lb, t",
                "  XAU/EUR  3,457.51 EUR   +0.00%  vs. previous close",
                "  Home currency is now CHF (Swiss Franc).",
                "  100 EUR = 93.05 CHF",
                "  Home currency: CHF  (change it with: home CHF)",
                "  XAG     Silver  metals, also: SILVER, SILBER",
                "Metals  in USD");
        assertThat(lines()).anySatisfy(line -> assertThat(line).contains("rate <base> [quote]"));
        // "convert ..." works as on the command line, so the conversion is shown twice
        assertThat(lines()).filteredOn(line -> line.endsWith("100 EUR = 107.86 USD")).hasSize(2);
        // mistakes are reported, and the loop goes on; gold cannot be the home currency
        assertThat(errors())
                .startsWith("Error: XAU (Gold) is not a currency. Prices are shown in a currency, e.g. home CHF.")
                .contains("Error: Unknown asset 'foo'.");
        // nothing after "quit" is read
        assertThat(lines()).noneMatch(line -> line.contains("JPY ="));
    }

    @Test
    void interactiveModeEndsWithTheInput() throws IOException {
        int exit = cli("EUR").interactive(new BufferedReader(new StringReader("100 EUR to USD\n")), "Banner");

        assertThat(exit).isEqualTo(Cli.OK);
        assertThat(lines()).anySatisfy(line -> assertThat(line).endsWith("100 EUR = 107.86 USD"));
        assertThat(out.toString(StandardCharsets.UTF_8)).endsWith("> " + System.lineSeparator());
    }

    // ---------------------------------------------------------------- pieces

    @Test
    void theSparklineFollowsTheCurve() {
        List<PricePoint> rising = IntStream.range(0, 8).mapToObj(i -> new PricePoint(i, 100 + i)).toList();
        List<PricePoint> flat = IntStream.range(0, 4).mapToObj(i -> new PricePoint(i, 5)).toList();
        List<PricePoint> long100 = IntStream.range(0, 100).mapToObj(i -> new PricePoint(i, i % 7)).toList();

        assertThat(Cli.sparkline(rising, 48)).isEqualTo("▁▂▃▄▅▆▇█");
        assertThat(Cli.sparkline(flat, 48)).isEqualTo("▅▅▅▅");
        assertThat(Cli.sparkline(long100, 48)).hasSize(48); // averaged into one bar per column
        assertThat(Cli.sparkline(List.of(new PricePoint(0, 1)), 48)).isEmpty();
    }

    @Test
    void freshnessInWords() {
        assertThat(Cli.freshnessLabel(Freshness.LIVE)).isEqualTo("live");
        assertThat(Cli.freshnessLabel(Freshness.DELAYED)).isEqualTo("delayed");
        assertThat(Cli.freshnessLabel(Freshness.DAILY)).isEqualTo("daily reference rate");
        assertThat(Cli.freshnessLabel(Freshness.SIMULATED)).isEqualTo("simulated (demo mode)");
    }
}
