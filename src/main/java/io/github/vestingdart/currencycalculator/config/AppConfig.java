package io.github.vestingdart.currencycalculator.config;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * Settings of one run of the application, collected from command line options and environment
 * variables (see {@code App} and {@code README.md} for the list of options).
 *
 * @param host              network interface for the dashboard server ({@code 127.0.0.1} = local only)
 * @param port              port of the dashboard server
 * @param portExplicit      {@code true} if the user chose the port, so we must not silently pick another
 * @param demo              use simulated prices instead of real market data
 * @param openBrowser       open the dashboard in the default browser after start-up
 * @param hotRefresh        refresh interval for prices shown on screen
 * @param disabledProviders provider ids that must not be used, e.g. {@code ["yahoo"]}
 * @param coingeckoApiKey   optional CoinGecko demo API key (more requests per minute)
 * @param verbose           log debug output
 * @param color             use ANSI colours on the console
 */
public record AppConfig(
        String host,
        int port,
        boolean portExplicit,
        boolean demo,
        boolean openBrowser,
        Duration hotRefresh,
        List<String> disabledProviders,
        String coingeckoApiKey,
        boolean verbose,
        boolean color) {

    public static final int DEFAULT_PORT = 8080;

    public AppConfig {
        Objects.requireNonNull(host, "host");
        disabledProviders = List.copyOf(disabledProviders);
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 0 and 65535");
        }
    }

    /** Defaults, partly taken from environment variables. */
    public static AppConfig defaults() {
        String key = System.getenv("COINGECKO_API_KEY");
        OptionalInt port = parsePort(System.getenv("PORT"));
        boolean color = System.getenv("NO_COLOR") == null && isTerminal() && supportsAnsi();
        return new AppConfig("127.0.0.1", port.orElse(DEFAULT_PORT), port.isPresent(), false, true,
                Duration.ofSeconds(20), List.of(), key == null || key.isBlank() ? null : key.trim(), false, color);
    }

    /**
     * The port from the {@code PORT} environment variable; empty if it is not set or not a valid
     * port, so that a typo there falls back to the default instead of stopping the application.
     */
    static OptionalInt parsePort(String text) {
        if (text == null || text.isBlank()) {
            return OptionalInt.empty();
        }
        try {
            int port = Integer.parseInt(text.trim());
            return port >= 0 && port <= 65535 ? OptionalInt.of(port) : OptionalInt.empty();
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    /** {@code true} if standard output is an interactive terminal (not a pipe or a file). */
    private static boolean isTerminal() {
        java.io.Console console = System.console();
        if (console == null) {
            return false;
        }
        try {
            // Java 22+ returns a console even for redirected output; isTerminal() tells the difference.
            return (Boolean) java.io.Console.class.getMethod("isTerminal").invoke(console);
        } catch (ReflectiveOperationException e) {
            return true; // Java 21: a console exists only for a terminal
        }
    }

    private static boolean supportsAnsi() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("win")) {
            return true;
        }
        // Classic cmd.exe shows escape codes as garbage; Windows Terminal, VS Code and IntelliJ are fine.
        return System.getenv("WT_SESSION") != null || System.getenv("TERM_PROGRAM") != null
                || System.getenv("TERM") != null || System.getenv("IDEA_INITIAL_DIRECTORY") != null;
    }

    public AppConfig withHost(String value) {
        return new AppConfig(value, port, portExplicit, demo, openBrowser, hotRefresh, disabledProviders, coingeckoApiKey, verbose, color);
    }

    public AppConfig withPort(int value) {
        return new AppConfig(host, value, true, demo, openBrowser, hotRefresh, disabledProviders, coingeckoApiKey, verbose, color);
    }

    public AppConfig withDemo(boolean value) {
        return new AppConfig(host, port, portExplicit, value, openBrowser, hotRefresh, disabledProviders, coingeckoApiKey, verbose, color);
    }

    public AppConfig withOpenBrowser(boolean value) {
        return new AppConfig(host, port, portExplicit, demo, value, hotRefresh, disabledProviders, coingeckoApiKey, verbose, color);
    }

    public AppConfig withHotRefresh(Duration value) {
        return new AppConfig(host, port, portExplicit, demo, openBrowser, value, disabledProviders, coingeckoApiKey, verbose, color);
    }

    public AppConfig withDisabledProviders(List<String> value) {
        return new AppConfig(host, port, portExplicit, demo, openBrowser, hotRefresh, value, coingeckoApiKey, verbose, color);
    }

    public AppConfig withCoingeckoApiKey(String value) {
        return new AppConfig(host, port, portExplicit, demo, openBrowser, hotRefresh, disabledProviders, value, verbose, color);
    }

    public AppConfig withVerbose(boolean value) {
        return new AppConfig(host, port, portExplicit, demo, openBrowser, hotRefresh, disabledProviders, coingeckoApiKey, value, color);
    }

    public AppConfig withColor(boolean value) {
        return new AppConfig(host, port, portExplicit, demo, openBrowser, hotRefresh, disabledProviders, coingeckoApiKey, verbose, value);
    }
}
