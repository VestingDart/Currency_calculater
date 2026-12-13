package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.cli.CommandLine.UsageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

class CommandLineTest {

    private static CommandLine parse(String... args) throws UsageException {
        return CommandLine.parse(args);
    }

    @Test
    void withoutArgumentsTheDashboardStarts() throws UsageException {
        CommandLine commandLine = parse();

        assertThat(commandLine.command()).isEqualTo("serve");
        assertThat(commandLine.args()).isEmpty();
        assertThat(commandLine.options()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "serve, serve", "start, serve", "dashboard, serve",
            "convert, convert", "c, convert", "conv, convert", "CONVERT, convert",
            "rate, rate", "r, rate",
            "list, list", "ls, list",
            "interactive, interactive", "i, interactive", "repl, interactive",
            "doctor, doctor", "check, doctor",
            "help, help", "version, version"})
    void knowsEveryCommandAndItsShortNames(String typed, String command) throws UsageException {
        assertThat(parse(typed).command()).isEqualTo(command);
    }

    @Test
    void theArgumentsFollowTheCommand() throws UsageException {
        CommandLine commandLine = parse("convert", "100", "EUR", "to", "USD");

        assertThat(commandLine.command()).isEqualTo("convert");
        assertThat(commandLine.args()).containsExactly("100", "EUR", "to", "USD");
    }

    @Test
    void aNumberFirstMeansConvert() throws UsageException {
        assertThat(parse("100", "EUR", "USD").command()).isEqualTo("convert");
        assertThat(parse("100", "EUR", "USD").args()).containsExactly("100", "EUR", "USD");
        assertThat(parse(".5", "XAU").command()).isEqualTo("convert");
        assertThat(parse("-5", "EUR").args()).containsExactly("-5", "EUR"); // a number, not an option
    }

    @Test
    void optionsMayStandAnywhere() throws UsageException {
        CommandLine before = parse("--demo", "--in", "CHF", "convert", "100", "EUR");
        CommandLine after = parse("convert", "100", "EUR", "--demo", "--in", "CHF");

        assertThat(before).isEqualTo(after);
        assertThat(after.command()).isEqualTo("convert");
        assertThat(after.args()).containsExactly("100", "EUR");
        assertThat(after.options()).containsOnly(entry("--demo", "true"), entry("--in", "CHF"));
    }

    @Test
    void valuesFollowTheOptionOrAnEqualsSign() throws UsageException {
        assertThat(parse("--port", "9000").option("--port")).hasValue("9000");
        assertThat(parse("--port=9000").option("--port")).hasValue("9000");
        assertThat(parse("-p", "9000").option("--port")).hasValue("9000");
        assertThat(parse("--web-dir=src/main/resources/web").option("--web-dir")).hasValue("src/main/resources/web");
        assertThat(parse("--disable=yahoo,coinbase").option("--disable")).hasValue("yahoo,coinbase");
        assertThat(parse("--port", "9000").option("--host")).isEmpty();
    }

    @Test
    void flagsAreSwitches() throws UsageException {
        CommandLine commandLine = parse("-d", "--no-browser", "--verbose", "--no-color");

        assertThat(commandLine.flag("--demo")).isTrue();
        assertThat(commandLine.flag("--no-browser")).isTrue();
        assertThat(commandLine.flag("--verbose")).isTrue();
        assertThat(commandLine.flag("--no-color")).isTrue();
        assertThat(commandLine.flag("--help")).isFalse();
    }

    @Test
    void helpAndVersionWinOverTheCommand() throws UsageException {
        assertThat(parse("convert", "100", "EUR", "--help").command()).isEqualTo("help");
        assertThat(parse("-h").command()).isEqualTo("help");
        assertThat(parse("rate", "--version").command()).isEqualTo("version");
        assertThat(parse("--version", "--help").command()).isEqualTo("help");
    }

    @Test
    void aDoubleDashEndsTheOptions() throws UsageException {
        CommandLine commandLine = parse("convert", "--", "--demo");

        assertThat(commandLine.args()).containsExactly("--demo");
        assertThat(commandLine.flag("--demo")).isFalse();
    }

    @Test
    void reportsMistakesInWords() {
        assertThatThrownBy(() -> parse("--port"))
                .isInstanceOf(UsageException.class).hasMessage("Option --port needs a value");
        assertThatThrownBy(() -> parse("--demo=yes"))
                .isInstanceOf(UsageException.class).hasMessage("Option --demo does not take a value");
        assertThatThrownBy(() -> parse("--colour"))
                .isInstanceOf(UsageException.class)
                .hasMessage("Unknown option '--colour'. Run with --help to see all options.");
        assertThatThrownBy(() -> parse("-x"))
                .isInstanceOf(UsageException.class)
                .hasMessage("Unknown option '-x'. Run with --help to see all options.");
        assertThatThrownBy(() -> parse("convrt", "100", "EUR"))
                .isInstanceOf(UsageException.class)
                .hasMessage("Unknown command 'convrt'. Commands: serve, convert, rate, list, interactive, doctor, help, version.");
    }

    @Test
    void anOptionIsEitherASwitchOrTakesAValue() {
        assertThat(CommandLine.VALUE_OPTIONS).doesNotContainAnyElementsOf(CommandLine.FLAG_OPTIONS);
    }
}
