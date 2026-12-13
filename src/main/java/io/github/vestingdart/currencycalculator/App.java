package io.github.vestingdart.currencycalculator;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.cli.Cli;
import io.github.vestingdart.currencycalculator.cli.CommandLine;
import io.github.vestingdart.currencycalculator.cli.CommandLine.UsageException;
import io.github.vestingdart.currencycalculator.cli.Doctor;
import io.github.vestingdart.currencycalculator.cli.Terminal;
import io.github.vestingdart.currencycalculator.config.AppConfig;
import io.github.vestingdart.currencycalculator.config.AppInfo;
import io.github.vestingdart.currencycalculator.config.HomeCurrency;
import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.server.DashboardServer;
import io.github.vestingdart.currencycalculator.util.Browser;
import io.github.vestingdart.currencycalculator.util.Logging;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.BindException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * Entry point: {@code java -jar currency-calculator.jar [command] [options]}.
 *
 * <p>Without a command it starts the web dashboard; {@code convert}, {@code rate}, {@code list},
 * {@code interactive} and {@code doctor} work on the command line. Run with {@code --help} for
 * details.
 */
public final class App {

    private final PrintStream out;
    private final PrintStream err;

    App(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    public static void main(String[] args) {
        // Use the proxy configured in Windows/macOS/GNOME settings, as browsers do (companies, schools).
        if (System.getProperty("java.net.useSystemProxies") == null) {
            System.setProperty("java.net.useSystemProxies", "true");
        }
        int exitCode = new App(System.out, System.err).run(args);
        System.exit(exitCode);
    }

    /**
     * Whether a mistake on the command line is shown in colour: the options could not be read, but
     * a {@code --no-color} among them is still respected.
     */
    static boolean colorsBeforeOptions(String[] args, boolean colorsByDefault) {
        return colorsByDefault && !Arrays.asList(args).contains("--no-color");
    }

    int run(String[] args) {
        AppConfig config = AppConfig.defaults();
        CommandLine commandLine;
        try {
            commandLine = CommandLine.parse(args);
            config = configure(config, commandLine);
        } catch (UsageException e) {
            Terminal term = new Terminal(out, err, colorsBeforeOptions(args, config.color()));
            term.error(e.getMessage());
            term.hint("Run with --help to see how to use it.");
            return Cli.USAGE;
        }
        Terminal term = new Terminal(out, err, config.color());

        switch (commandLine.command()) {
            case "help" -> {
                out.println(help());
                return Cli.OK;
            }
            case "version" -> {
                out.println(AppInfo.NAME + " " + AppInfo.version());
                out.println("Java " + Runtime.version() + ", " + System.getProperty("os.name"));
                return Cli.OK;
            }
            default -> {
                // continue below
            }
        }

        boolean serve = commandLine.command().equals("serve");
        Logging.setup(config.verbose() ? Level.FINE : serve ? Level.INFO : Level.SEVERE);
        AssetCatalog catalog = AssetCatalog.loadDefault();
        Asset home = HomeCurrency.detect(catalog);
        if (commandLine.option("--in").isPresent()) {
            String code = commandLine.option("--in").get();
            // Only a currency can be the home currency: "--in XAU" would make gold the default
            // quote, and the dashboard would start with the pair XAU/XAU.
            Optional<Asset> currency = catalog.find(code).filter(asset -> asset.category() == AssetCategory.FIAT);
            if (currency.isEmpty()) {
                term.error("Unknown currency '" + code + "' in --in. Run 'list currencies' to see all codes.");
                return Cli.USAGE;
            }
            home = currency.get();
        }

        MarketDataService market;
        try {
            market = MarketSetup.create(config, catalog, Clock.systemUTC());
        } catch (UsageException e) {
            term.error(e.getMessage());
            return Cli.USAGE;
        }

        if (serve) {
            Path webDir = null;
            if (commandLine.option("--web-dir").isPresent()) {
                webDir = Path.of(commandLine.option("--web-dir").get());
                if (!Files.isRegularFile(webDir.resolve("index.html"))) {
                    term.error("--web-dir " + webDir + " has no index.html");
                    market.close();
                    return Cli.USAGE;
                }
            }
            return serve(config, market, home, term, webDir);
        }
        try (market) {
            Cli cli = new Cli(market, term, home, ZoneId.systemDefault());
            List<String> args0 = commandLine.args();
            return switch (commandLine.command()) {
                case "convert" -> cli.convert(args0);
                case "rate" -> cli.rate(args0);
                case "list" -> cli.list(args0, commandLine.option("--in"));
                case "interactive" -> cli.interactive(stdin(), banner(config, "interactive mode"));
                case "doctor" -> doctor(config, market, term);
                default -> throw new IllegalStateException("Unhandled command " + commandLine.command());
            };
        } catch (IOException e) {
            term.error(e.getMessage());
            return Cli.FAILED;
        }
    }

    private int doctor(AppConfig config, MarketDataService market, Terminal term) {
        if (config.demo()) {
            term.println("Demo mode uses simulated prices and needs no data sources. Run 'doctor' without --demo.");
            return Cli.OK;
        }
        List<MarketDataProvider> providers = List.copyOf(market.providers());
        return new Doctor(market.catalog(), term).run(providers);
    }

    private int serve(AppConfig config, MarketDataService market, Asset home, Terminal term, Path webDir) {
        DashboardServer server;
        try {
            server = DashboardServer.start(market, new DashboardServer.Settings(config.host(), config.port(),
                    config.portExplicit() ? 1 : 20, AppInfo.version(), config.demo() ? "demo" : "live", home.code(),
                    webDir));
        } catch (BindException e) {
            term.error(e.getMessage());
            market.close();
            return Cli.FAILED;
        } catch (IOException e) {
            term.error("Could not start the web server: " + e.getMessage());
            market.close();
            return Cli.FAILED;
        }
        market.touch(); // start loading prices right away, so the first page view is fast
        market.start();

        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            market.close();
            stopped.countDown();
        }, "shutdown"));

        out.println();
        out.println("  " + term.bold(AppInfo.NAME + " " + AppInfo.version()));
        out.println();
        out.println("  Dashboard   " + term.cyan(server.url().toString()));
        out.println("  Prices      " + (config.demo()
                ? term.yellow("demo mode - simulated prices, no internet needed")
                : "live market data from " + market.providers().stream()
                .map(MarketDataProvider::displayName).collect(Collectors.joining(", "))));
        out.println("  Currency    " + home.code() + term.dim("  (change with --in)"));
        if (webDir != null) {
            out.println("  Web files   " + webDir.toAbsolutePath() + term.dim("  (development mode)"));
        }
        if (!config.host().equals("127.0.0.1") && !config.host().equals("localhost")) {
            out.println("  " + term.yellow("Warning:") + " listening on " + config.host()
                    + " - other computers in your network can open the dashboard.");
        }
        out.println("  Stop        Ctrl+C");
        out.println();

        if (config.openBrowser() && !Browser.open(server.url())) {
            out.println(term.dim("  Open " + server.url() + " in your browser."));
        }
        try {
            stopped.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return Cli.OK;
    }

    private static BufferedReader stdin() {
        Charset charset = System.console() != null ? System.console().charset() : Charset.defaultCharset();
        return new BufferedReader(new InputStreamReader(System.in, charset));
    }

    private static String banner(AppConfig config, String what) {
        return AppInfo.NAME + " " + AppInfo.version() + " - " + what
                + (config.demo() ? " (demo mode, simulated prices)" : " (live market data)");
    }

    // ------------------------------------------------------------------------------------------
    // options
    // ------------------------------------------------------------------------------------------

    static AppConfig configure(AppConfig defaults, CommandLine cl) throws UsageException {
        AppConfig config = defaults;
        if (cl.flag("--demo")) {
            config = config.withDemo(true);
        }
        if (cl.flag("--no-browser")) {
            config = config.withOpenBrowser(false);
        }
        if (cl.flag("--verbose")) {
            config = config.withVerbose(true);
        }
        if (cl.flag("--no-color")) {
            config = config.withColor(false);
        }
        if (cl.option("--host").isPresent()) {
            String host = cl.option("--host").get().trim();
            if (host.isEmpty()) {
                throw new UsageException("--host needs an address, e.g. 127.0.0.1 or 0.0.0.0");
            }
            config = config.withHost(host);
        }
        if (cl.option("--port").isPresent()) {
            config = config.withPort(integer("--port", cl.option("--port").get(), 0, 65535));
        }
        if (cl.option("--refresh").isPresent()) {
            int min = config.demo() ? 1 : 5;
            int seconds = integer("--refresh", cl.option("--refresh").get(), min, 3600);
            config = config.withHotRefresh(Duration.ofSeconds(seconds));
        }
        if (cl.option("--disable").isPresent()) {
            List<String> ids = Arrays.stream(cl.option("--disable").get().split(","))
                    .map(id -> id.trim().toLowerCase(Locale.ROOT))
                    .filter(id -> !id.isEmpty())
                    .distinct()
                    .toList();
            config = config.withDisabledProviders(ids);
        }
        if (cl.option("--coingecko-key").isPresent()) {
            String key = cl.option("--coingecko-key").get().trim();
            config = config.withCoingeckoApiKey(key.isEmpty() ? null : key);
        }
        return config;
    }

    private static int integer(String option, String text, int min, int max) throws UsageException {
        try {
            int value = Integer.parseInt(text.trim());
            if (value < min || value > max) {
                throw new UsageException(option + " must be between " + min + " and " + max);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new UsageException(option + " needs a whole number, not '" + text + "'");
        }
    }

    static String help() {
        return """
                %s %s - live exchange rates, precious metals, commodities, stock indices and crypto

                Usage: java -jar currency-calculator.jar [command] [options]

                Commands:
                  serve                   Start the web dashboard (default)
                  convert <query>         Convert an amount, for example
                                            convert 100 EUR to USD
                                            convert 1 oz gold in EUR
                                            convert 250 g XAG CHF
                                          ("100 EUR USD" without "convert" works too)
                  rate <base> [quote]     Price with daily change, e.g. rate XAU EUR or rate EUR/USD
                  list [category]         All prices; categories: currencies, metals, energy,
                                          agriculture, indices, crypto
                  interactive             Calculator prompt: type "100 EUR to USD", "rate BTC", ...
                  doctor                  Check which data sources work from your network
                  help, version

                Options:
                  --demo                  Simulated prices - works offline
                  --port <n>              Dashboard port (default 8080, or the next free one)
                  --host <address>        Network interface (default 127.0.0.1 = this computer only)
                  --no-browser            Do not open the dashboard in a browser
                  --refresh <seconds>     How often prices on screen are refreshed (default 20)
                  --in <code>             Your currency for conversions and lists
                                          (default: your region's currency, else EUR)
                  --disable <ids>         Skip data sources, e.g. --disable yahoo,coinbase
                                          (%s)
                  --coingecko-key <key>   Optional CoinGecko demo API key (or COINGECKO_API_KEY)
                  --web-dir <folder>      Serve the dashboard files from a folder (for development)
                  --no-color              No colours (or set NO_COLOR)
                  --verbose               Show debug messages

                Units for metals and commodities: g, kg, oz (troy ounce), lb, t
                """.formatted(AppInfo.NAME, AppInfo.version(), String.join(", ", MarketSetup.liveProviderIds())).stripTrailing();
    }
}
