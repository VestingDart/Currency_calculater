package io.github.vestingdart.currencycalculator.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The parsed command line: a command, its positional arguments and the options.
 *
 * <p>Options may appear anywhere ({@code convert 100 EUR USD --demo} and
 * {@code --demo convert 100 EUR USD} are the same) and take their value either as the next
 * argument or after an equals sign ({@code --port 9000} or {@code --port=9000}).
 * A first argument that is a number is a shortcut for {@code convert}: {@code 100 EUR USD}.
 */
public record CommandLine(String command, List<String> args, Map<String, String> options) {

    /** All commands, in the order the help text lists them. */
    public static final List<String> COMMANDS = List.of("serve", "convert", "rate", "list", "interactive", "doctor", "help", "version");

    /** Options that take a value. */
    static final Set<String> VALUE_OPTIONS = Set.of("--port", "--host", "--refresh", "--disable", "--coingecko-key", "--in",
            "--web-dir");

    /** Options that are switches. */
    static final Set<String> FLAG_OPTIONS = Set.of("--demo", "--no-browser", "--verbose", "--no-color", "--help", "--version");

    private static final Map<String, String> SHORT_OPTIONS = Map.of(
            "-h", "--help",
            "-p", "--port",
            "-d", "--demo");

    private static final Map<String, String> COMMAND_ALIASES = Map.of(
            "start", "serve",
            "dashboard", "serve",
            "c", "convert",
            "conv", "convert",
            "r", "rate",
            "ls", "list",
            "i", "interactive",
            "repl", "interactive",
            "check", "doctor");

    public CommandLine {
        args = List.copyOf(args);
        options = Map.copyOf(options);
    }

    /** Parses {@code main}'s arguments. */
    public static CommandLine parse(String[] argv) throws UsageException {
        Map<String, String> options = new LinkedHashMap<>();
        List<String> positional = new ArrayList<>();
        boolean optionsEnded = false;
        for (int i = 0; i < argv.length; i++) {
            String arg = argv[i];
            if (optionsEnded || !arg.startsWith("-") || arg.length() == 1 || looksLikeNumber(arg)) {
                positional.add(arg);
                continue;
            }
            if (arg.equals("--")) {
                optionsEnded = true;
                continue;
            }
            String name = arg;
            String value = null;
            int equals = arg.indexOf('=');
            if (arg.startsWith("--") && equals > 0) {
                name = arg.substring(0, equals);
                value = arg.substring(equals + 1);
            }
            name = SHORT_OPTIONS.getOrDefault(name, name);
            if (VALUE_OPTIONS.contains(name)) {
                if (value == null) {
                    if (i + 1 >= argv.length) {
                        throw new UsageException("Option " + name + " needs a value");
                    }
                    value = argv[++i];
                }
                options.put(name, value);
            } else if (FLAG_OPTIONS.contains(name)) {
                if (value != null) {
                    throw new UsageException("Option " + name + " does not take a value");
                }
                options.put(name, "true");
            } else {
                throw new UsageException("Unknown option '" + arg + "'. Run with --help to see all options.");
            }
        }

        String command = "serve";
        if (!positional.isEmpty()) {
            String first = positional.getFirst().toLowerCase(java.util.Locale.ROOT);
            String resolved = COMMAND_ALIASES.getOrDefault(first, first);
            if (COMMANDS.contains(resolved)) {
                command = resolved;
                positional.removeFirst();
            } else if (looksLikeNumber(positional.getFirst())) {
                command = "convert";
            } else {
                throw new UsageException("Unknown command '" + positional.getFirst() + "'. Commands: "
                        + String.join(", ", COMMANDS) + ".");
            }
        }
        if (options.containsKey("--help")) {
            command = "help";
        } else if (options.containsKey("--version")) {
            command = "version";
        }
        return new CommandLine(command, positional, options);
    }

    private static boolean looksLikeNumber(String arg) {
        return !arg.isEmpty() && (Character.isDigit(arg.charAt(0))
                || arg.length() > 1 && (arg.charAt(0) == '.' || arg.charAt(0) == '-') && Character.isDigit(arg.charAt(1)));
    }

    public boolean flag(String name) {
        return options.containsKey(name);
    }

    public Optional<String> option(String name) {
        return Optional.ofNullable(options.get(name));
    }

    /** Thrown for invalid command lines; the message is shown to the user together with a usage hint. */
    public static final class UsageException extends Exception {
        public UsageException(String message) {
            super(message);
        }
    }
}
