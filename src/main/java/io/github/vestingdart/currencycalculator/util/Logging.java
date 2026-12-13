package io.github.vestingdart.currencycalculator.util;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.ConsoleHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Configures {@code java.util.logging} (used behind {@link System.Logger}) for readable one-line
 * console output: {@code 21:58:03 WARN  Yahoo Finance failed, using fallback sources: ...}.
 */
public final class Logging {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    // java.util.logging keeps only weak references to loggers: hold them, or their levels get lost.
    private static final Logger APP = Logger.getLogger("io.github.vestingdart");
    private static final Logger HTTP_SERVER = Logger.getLogger("com.sun.net.httpserver");
    private static final Logger HTTP_CLIENT = Logger.getLogger("jdk.internal.httpclient");

    private Logging() {
    }

    /**
     * Sets up console logging.
     *
     * @param appLevel lowest level shown for this application's messages, e.g. {@link Level#INFO}
     *                 for the server, {@link Level#SEVERE} for one-shot commands whose output
     *                 should not be cluttered, {@link Level#FINE} with {@code --verbose}
     */
    public static void setup(Level appLevel) {
        Logger root = Logger.getLogger("");
        for (Handler handler : root.getHandlers()) {
            root.removeHandler(handler);
        }
        ConsoleHandler console = new ConsoleHandler();
        console.setLevel(Level.ALL);
        console.setFormatter(new OneLineFormatter());
        root.addHandler(console);
        root.setLevel(Level.INFO);
        APP.setLevel(appLevel);
        // The JDK's HTTP server and client are chatty on FINE; keep them quiet.
        HTTP_SERVER.setLevel(Level.WARNING);
        HTTP_CLIENT.setLevel(Level.WARNING);
    }

    private static final class OneLineFormatter extends Formatter {
        @Override
        public String format(LogRecord record) {
            String level = switch (record.getLevel().getName()) {
                case "SEVERE" -> "ERROR";
                case "WARNING" -> "WARN ";
                case "INFO" -> "INFO ";
                default -> "DEBUG";
            };
            StringBuilder line = new StringBuilder()
                    .append(LocalTime.now().format(TIME)).append(' ')
                    .append(level).append(' ')
                    .append(formatMessage(record))
                    .append(System.lineSeparator());
            if (record.getThrown() != null) {
                line.append("      ").append(record.getThrown()).append(System.lineSeparator());
            }
            return line.toString();
        }
    }
}
