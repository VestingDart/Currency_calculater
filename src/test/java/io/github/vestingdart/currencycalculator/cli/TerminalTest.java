package io.github.vestingdart.currencycalculator.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TerminalTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private Terminal terminal(boolean color, boolean unicode) {
        return new Terminal(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), color, unicode);
    }

    @Test
    void withoutColoursTheTextStaysPlain() {
        Terminal term = terminal(false, false);

        assertThat(term.bold("x") + term.dim("y") + term.red("z")).isEqualTo("xyz");
        assertThat(term.sep()).isEqualTo("  |  ");
        assertThat(term.prompt()).isEqualTo("> ");
        assertThat(term.change(0.4512)).isEqualTo("+0.45%");
        assertThat(term.change(-1.2)).isEqualTo("-1.20%");
        assertThat(term.change(null)).isEqualTo("n/a");
        assertThat(term.change(Double.NaN)).isEqualTo("n/a");
    }

    @Test
    void coloursAndSymbolsWhenTheConsoleHasThem() {
        Terminal term = terminal(true, true);

        assertThat(term.bold("x")).isEqualTo("\u001b[1mx\u001b[0m");
        assertThat(term.sep()).isEqualTo("  ·  ");
        assertThat(term.change(0.5)).isEqualTo("\u001b[32m▲ +0.50%\u001b[0m");
        assertThat(term.change(-0.5)).isEqualTo("\u001b[31m▼ -0.50%\u001b[0m");
        assertThat(term.change(0.0)).isEqualTo("\u001b[2m• +0.00%\u001b[0m");
    }

    @Test
    void errorsGoToStandardError() {
        terminal(false, false).error("Something broke");
        terminal(true, false).error("Again");

        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(err.toString(StandardCharsets.UTF_8))
                .isEqualTo("Error: Something broke" + System.lineSeparator()
                        + "\u001b[31mError: \u001b[0mAgain" + System.lineSeparator());
    }

    @Test
    void padsByTheVisibleWidth() {
        String red = terminal(true, false).red("abc");

        assertThat(Terminal.visibleLength(red)).isEqualTo(3);
        assertThat(Terminal.padRight(red, 5)).isEqualTo(red + "  ");
        assertThat(Terminal.padLeft("abc", 5)).isEqualTo("  abc");
        assertThat(Terminal.padLeft("abcdef", 3)).isEqualTo("abcdef"); // never cut
    }
}
