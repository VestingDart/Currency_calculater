package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.util.Amounts;

import java.io.PrintStream;
import java.nio.charset.Charset;

/** Console output with optional ANSI colours (off for pipes, {@code NO_COLOR} and {@code --no-color}). */
public final class Terminal {

    private static final String RESET = "\u001b[0m";

    private final PrintStream out;
    private final PrintStream err;
    private final boolean color;
    private final boolean unicode;

    public Terminal(PrintStream out, PrintStream err, boolean color) {
        this(out, err, color, canShowSymbols());
    }

    public Terminal(PrintStream out, PrintStream err, boolean color, boolean unicode) {
        this.out = out;
        this.err = err;
        this.color = color;
        this.unicode = unicode;
    }

    /** {@code true} if the console's character set has the symbols we use (· ▲ ▼ › and the chart bars). */
    static boolean canShowSymbols() {
        String encoding = System.getProperty("stdout.encoding");
        try {
            Charset charset = encoding != null ? Charset.forName(encoding) : Charset.defaultCharset();
            return charset.newEncoder().canEncode("·•▲▼›▁▂▃▄▅▆▇█");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public boolean color() {
        return color;
    }

    /** Whether symbols like {@code ▲} and chart bars can be printed. */
    public boolean unicode() {
        return unicode;
    }

    /** Separator between items on one line. */
    public String sep() {
        return unicode ? "  ·  " : "  |  ";
    }

    /** Prompt of the interactive mode. */
    public String prompt() {
        return cyan(unicode ? "› " : "> ");
    }

    public PrintStream out() {
        return out;
    }

    public void println(String line) {
        out.println(line);
    }

    public void println() {
        out.println();
    }

    /** Prints an error message to standard error. */
    public void error(String message) {
        err.println(color ? red("Error: ") + message : "Error: " + message);
    }

    /** Prints a hint to standard error. */
    public void hint(String message) {
        err.println(dim(message));
    }

    public String bold(String text) {
        return style("1", text);
    }

    public String dim(String text) {
        return style("2", text);
    }

    public String red(String text) {
        return style("31", text);
    }

    public String green(String text) {
        return style("32", text);
    }

    public String yellow(String text) {
        return style("33", text);
    }

    public String cyan(String text) {
        return style("36", text);
    }

    /** A change in percent, coloured and with an arrow when colours are on: {@code ▲ +0.45%}. */
    public String change(Double percent) {
        if (percent == null || !Double.isFinite(percent)) {
            return dim("n/a");
        }
        String text = Amounts.percent(percent);
        if (!color || !unicode) {
            return percent > 0 ? green(text) : percent < 0 ? red(text) : text;
        }
        if (percent > 0) {
            return green("▲ " + text);
        }
        if (percent < 0) {
            return red("▼ " + text);
        }
        return dim("• " + text);
    }

    private String style(String code, String text) {
        return color ? "\u001b[" + code + "m" + text + RESET : text;
    }

    /** Length of a string as shown on screen, without ANSI escape codes. */
    static int visibleLength(String text) {
        return text.replaceAll("\u001b\\[[0-9;]*m", "").length();
    }

    /** Pads to a visible width (left aligned). */
    static String padRight(String text, int width) {
        int padding = width - visibleLength(text);
        return padding > 0 ? text + " ".repeat(padding) : text;
    }

    /** Pads to a visible width (right aligned). */
    static String padLeft(String text, int width) {
        int padding = width - visibleLength(text);
        return padding > 0 ? " ".repeat(padding) + text : text;
    }
}
