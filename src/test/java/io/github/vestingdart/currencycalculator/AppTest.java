package io.github.vestingdart.currencycalculator;

import io.github.vestingdart.currencycalculator.cli.Cli;
import io.github.vestingdart.currencycalculator.cli.CommandLine;
import io.github.vestingdart.currencycalculator.cli.CommandLine.UsageException;
import io.github.vestingdart.currencycalculator.config.AppConfig;
import io.github.vestingdart.currencycalculator.config.AppInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.logging.LogManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The application as started from the command line. Only commands that need no internet run here:
 * {@code --demo} mode, help, version and mistakes. "serve" and "interactive" would wait for Ctrl+C
 * or for typed input.
 */
class AppTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @AfterEach
    void restoreLogging() throws IOException {
        LogManager.getLogManager().readConfiguration(); // run() sets up console logging for the whole JVM
    }

    private int run(String... args) {
        PrintStream stdout = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream stderr = new PrintStream(err, true, StandardCharsets.UTF_8);
        return new App(stdout, stderr).run(args);
    }

    private String output() {
        return withoutColors(out.toString(StandardCharsets.UTF_8));
    }

    private String errors() {
        return withoutColors(err.toString(StandardCharsets.UTF_8));
    }

    /** Colours are on when the tests run in a terminal; they do not matter here. */
    private static String withoutColors(String text) {
        return text.replaceAll("\u001b\\[[0-9;]*m", "");
    }

    // ---------------------------------------------------------------- help and version

    @ParameterizedTest
    @ValueSource(strings = {"--help", "-h", "help"})
    void showsTheHelp(String option) {
        assertThat(run(option)).isEqualTo(Cli.OK);

        assertThat(output())
                .startsWith(AppInfo.NAME + " " + AppInfo.version() + " - live exchange rates")
                .contains("Usage: java -jar currency-calculator.jar [command] [options]")
                .contains("--web-dir <folder>")
                .contains("(yahoo, frankfurter, goldapi, coingecko, coinbase, currencyapi)");
        assertThat(errors()).isEmpty();
    }

    @Test
    void helpWinsOverTheCommand() {
        assertThat(run("convert", "100", "EUR", "--help")).isEqualTo(Cli.OK);

        assertThat(output()).contains("Usage:");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--version", "version"})
    void showsTheVersion(String option) {
        assertThat(run(option)).isEqualTo(Cli.OK);

        assertThat(output().lines()).first().isEqualTo(AppInfo.NAME + " " + AppInfo.version());
        assertThat(output()).contains("Java " + Runtime.version());
    }

    // ---------------------------------------------------------------- mistakes

    @Test
    void aMistakeIsShownWithoutColoursIfTheOptionsSaySo() {
        assertThat(App.colorsBeforeOptions(new String[] {"--colour", "--no-color"}, true)).isFalse();
        assertThat(App.colorsBeforeOptions(new String[] {"--colour"}, true)).isTrue();
        assertThat(App.colorsBeforeOptions(new String[] {"--colour"}, false)).isFalse(); // not a terminal
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "--port                    | Option --port needs a value",
            "--port abc                | --port needs a whole number, not 'abc'",
            "-p 70000                  | --port must be between 0 and 65535",
            "--host=                   | --host needs an address, e.g. 127.0.0.1 or 0.0.0.0",
            "--refresh 1 convert 1 EUR | --refresh must be between 5 and 3600",
            "--demo --refresh 0        | --refresh must be between 1 and 3600",
            "--demo=yes                | Option --demo does not take a value",
            "--colour                  | Unknown option '--colour'. Run with --help to see all options.",
            "frobnicate                | Unknown command 'frobnicate'. Commands: serve, convert, rate, list, interactive, doctor, help, version."})
    void explainsMistakesOnTheCommandLine(String line, String message) {
        assertThat(run(line.split(" "))).isEqualTo(Cli.USAGE);

        assertThat(errors().lines()).containsExactly("Error: " + message, "Run with --help to see how to use it.");
        assertThat(output()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"XAU", "gold", "BTC", "nope"})
    void theHomeCurrencyMustBeACurrency(String code) {
        // "--in XAU" made the dashboard start with the pair XAU/XAU
        assertThat(run("--demo", "--in", code, "convert", "1", "EUR")).isEqualTo(Cli.USAGE);

        assertThat(errors()).isEqualTo("Error: Unknown currency '" + code + "' in --in. Run 'list currencies' to see all codes."
                + System.lineSeparator());
        assertThat(output()).isEmpty();
    }

    @Test
    void unknownDataSourcesAreAMistake() {
        // checked before any data source is created, so this test stays offline
        assertThat(run("--disable", "yahoo,nope", "convert", "1", "EUR")).isEqualTo(Cli.USAGE);

        assertThat(errors()).startsWith("Error: Unknown data source 'nope' in --disable. Known sources: yahoo, frankfurter,");
    }

    @Test
    void disablingAllDataSourcesIsAMistake() {
        assertThat(run("--disable", "yahoo,frankfurter,goldapi,coingecko,coinbase,currencyapi", "convert", "1", "EUR"))
                .isEqualTo(Cli.USAGE);

        assertThat(errors()).startsWith("Error: All data sources are disabled. Remove some --disable options or use --demo.");
    }

    @Test
    void theWebFolderNeedsAnIndexPage(@TempDir Path folder) {
        assertThat(run("--demo", "--no-browser", "--web-dir", folder.toString())).isEqualTo(Cli.USAGE);

        assertThat(errors()).isEqualTo("Error: --web-dir " + folder + " has no index.html" + System.lineSeparator());
    }

    // ---------------------------------------------------------------- commands in demo mode

    @Test
    void convertsWithSimulatedPrices() {
        assertThat(run("--demo", "--no-color", "convert", "100", "EUR", "to", "USD")).isEqualTo(Cli.OK);

        assertThat(output().lines()).anySatisfy(line -> assertThat(line).matches("  100 EUR = [\\d,]+\\.\\d\\d USD"));
        assertThat(output()).contains("Source: Demo data (simulated)");
        assertThat(errors()).isEmpty();
    }

    @Test
    void aNumberFirstMeansConvert() {
        assertThat(run("100", "EUR", "USD", "--demo")).isEqualTo(Cli.OK);

        assertThat(output().lines()).anySatisfy(line -> assertThat(line).matches("  100 EUR = [\\d,]+\\.\\d\\d USD"));
    }

    @Test
    void convertsIntoTheChosenHomeCurrency() {
        assertThat(run("--demo", "--in", "chf", "100", "EUR")).isEqualTo(Cli.OK);

        assertThat(output().lines()).anySatisfy(line -> assertThat(line).matches("  100 EUR = [\\d,]+\\.\\d\\d CHF"));
    }

    @Test
    void showsRatesAndLists() {
        assertThat(run("--demo", "rate", "XAU", "EUR")).isEqualTo(Cli.OK);
        assertThat(output().lines()).anySatisfy(line -> assertThat(line).startsWith("  XAU/EUR  "));

        assertThat(run("--demo", "--in", "EUR", "list", "metals")).isEqualTo(Cli.OK);
        assertThat(output().lines()).anySatisfy(line -> assertThat(line).startsWith("  XAG     Silver"));
        assertThat(errors()).isEmpty();
    }

    @Test
    void reportsUnknownAssetsWithASuggestion() {
        assertThat(run("--demo", "convert", "100", "silberr", "in", "EUR")).isEqualTo(Cli.USAGE);

        assertThat(errors()).startsWith("Error: Unknown asset 'silberr'. Did you mean XAG (Silver)?");
    }

    @Test
    void theDoctorHasNothingToCheckInDemoMode() {
        assertThat(run("--demo", "doctor")).isEqualTo(Cli.OK);

        assertThat(output()).contains("Demo mode uses simulated prices and needs no data sources.");
    }

    // ---------------------------------------------------------------- options

    @Test
    void optionsChangeTheConfiguration() throws UsageException {
        AppConfig config = App.configure(AppConfig.defaults(), CommandLine.parse(new String[] {
                "--demo", "--no-browser", "--verbose", "--no-color", "--host", " 0.0.0.0 ", "--port=9000",
                "--refresh", "30", "--disable", "Yahoo,,coinbase,yahoo", "--coingecko-key", " key "}));

        assertThat(config.demo()).isTrue();
        assertThat(config.openBrowser()).isFalse();
        assertThat(config.verbose()).isTrue();
        assertThat(config.color()).isFalse();
        assertThat(config.host()).isEqualTo("0.0.0.0");
        assertThat(config.port()).isEqualTo(9000);
        assertThat(config.portExplicit()).isTrue();
        assertThat(config.hotRefresh()).isEqualTo(Duration.ofSeconds(30));
        assertThat(config.disabledProviders()).containsExactly("yahoo", "coinbase");
        assertThat(config.coingeckoApiKey()).isEqualTo("key");
    }

    @Test
    void anEmptyApiKeyMeansNoKey() throws UsageException {
        AppConfig config = App.configure(AppConfig.defaults().withCoingeckoApiKey("from-environment"),
                CommandLine.parse(new String[] {"--coingecko-key", " "}));

        assertThat(config.coingeckoApiKey()).isNull();
    }

    @Test
    void theDemoMayRefreshEverySecond() throws UsageException {
        AppConfig demo = App.configure(AppConfig.defaults(), CommandLine.parse(new String[] {"--demo", "--refresh", "1"}));

        assertThat(demo.hotRefresh()).isEqualTo(Duration.ofSeconds(1));
        assertThatThrownBy(() -> App.configure(AppConfig.defaults(), CommandLine.parse(new String[] {"--refresh", "4"})))
                .isInstanceOf(UsageException.class)
                .hasMessage("--refresh must be between 5 and 3600"); // live data sources have rate limits
    }

    // ---------------------------------------------------------------- environment

    @Test
    void aBrokenPortVariableDoesNotStopTheApplication(@TempDir Path folder) throws IOException, InterruptedException {
        // PORT is read before the command line, so a bad value used to stop every command - even
        // --version - with a stack trace. An environment variable needs a JVM of its own.
        Path output = folder.resolve("output.txt");
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), App.class.getName(), "--version")
                .redirectErrorStream(true)
                .redirectOutput(output.toFile());
        builder.environment().put("PORT", "70000");

        Process process = builder.start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }

        String text = Files.readString(output);
        assertThat(finished).as("finished in time").isTrue();
        assertThat(process.exitValue()).as(text).isZero();
        assertThat(text).contains(AppInfo.NAME + " " + AppInfo.version()).doesNotContain("Exception");
    }
}
