package io.github.vestingdart.currencycalculator.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;

class LoggingTest {

    @AfterEach
    void restoreTheDefaultSetup() throws IOException {
        LogManager.getLogManager().readConfiguration(); // logging is global: leave it as found
    }

    private static Handler consoleHandler() {
        Handler[] handlers = Logger.getLogger("").getHandlers();
        assertThat(handlers).singleElement().isInstanceOf(ConsoleHandler.class);
        return handlers[0];
    }

    @Test
    void writesOneShortLinePerMessage() {
        Logging.setup(Level.INFO);
        LogRecord record = new LogRecord(Level.WARNING, "Yahoo Finance failed, using fallback sources: {0}");
        record.setParameters(new Object[] {"HTTP 429"});

        String line = consoleHandler().getFormatter().format(record);

        assertThat(line).matches("\\d\\d:\\d\\d:\\d\\d WARN  Yahoo Finance failed, using fallback sources: HTTP 429\\R");
    }

    @Test
    void namesTheLevelsLikeOtherTools() {
        Logging.setup(Level.FINE);

        assertThat(format(Level.SEVERE, "a")).contains(" ERROR a");
        assertThat(format(Level.INFO, "b")).contains(" INFO  b");
        assertThat(format(Level.FINE, "c")).contains(" DEBUG c");
    }

    @Test
    void addsTheErrorBelowTheMessage() {
        Logging.setup(Level.INFO);
        LogRecord record = new LogRecord(Level.SEVERE, "Refresh failed");
        record.setThrown(new IllegalStateException("boom"));

        assertThat(consoleHandler().getFormatter().format(record).lines()).satisfiesExactly(
                first -> assertThat(first).matches("\\d\\d:\\d\\d:\\d\\d ERROR Refresh failed"),
                second -> assertThat(second).isEqualTo("      java.lang.IllegalStateException: boom"));
    }

    @Test
    void setsTheLevelsOfTheApplicationAndTheJdk() {
        Logging.setup(Level.SEVERE);

        assertThat(Logger.getLogger("io.github.vestingdart").getLevel()).isEqualTo(Level.SEVERE);
        assertThat(Logger.getLogger("com.sun.net.httpserver").getLevel()).isEqualTo(Level.WARNING);
        assertThat(Logger.getLogger("jdk.internal.httpclient").getLevel()).isEqualTo(Level.WARNING);
        assertThat(Logger.getLogger("").getLevel()).isEqualTo(Level.INFO);
        assertThat(consoleHandler().getLevel()).isEqualTo(Level.ALL);
    }

    private static String format(Level level, String message) {
        return consoleHandler().getFormatter().format(new LogRecord(level, message));
    }
}
