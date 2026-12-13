package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.util.Amounts;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A conversion the user typed, such as {@code 100 EUR to USD}, {@code 1 oz gold in EUR},
 * {@code 250g XAG CHF} or {@code 1 kg XAU in oz XAG}.
 *
 * <p>Grammar: {@code [amount] [unit] FROM [to|in|into|=|->|nach] [unit] [TO]}. The amount defaults
 * to 1 and the target to the home currency (or USD if the source already is the home currency).
 *
 * @param amount   how much of {@code from}
 * @param fromUnit mass unit of the amount, or {@code null} for the asset's own unit
 * @param from     the asset to convert
 * @param toUnit   mass unit of the result, or {@code null} for the asset's own unit
 * @param to       the target asset
 */
public record ConversionQuery(double amount, MassUnit fromUnit, Asset from, MassUnit toUnit, Asset to) {

    private static final Set<String> SEPARATORS = Set.of("to", "in", "into", "=", "->", "=>", "nach", "zu", "as");
    /** {@code 100eur}, {@code 250g}, {@code 1,5kg}: an amount glued to a word. */
    private static final Pattern GLUED = Pattern.compile("([0-9][0-9.,']*)(\\p{L}+|[$€£¥₿])");

    /**
     * Parses a conversion.
     *
     * @param tokens the words the user typed
     * @param home   default target asset
     * @throws IllegalArgumentException with a message for the user if the input makes no sense
     */
    public static ConversionQuery parse(List<String> tokens, AssetCatalog catalog, Asset home) {
        List<String> words = split(tokens);
        if (words.isEmpty()) {
            throw new IllegalArgumentException("Tell me what to convert, e.g. \"100 EUR to USD\" or \"1 oz gold in EUR\".");
        }
        int i = 0;
        double amount = 1;
        OptionalDouble parsed = Amounts.parse(words.getFirst());
        if (parsed.isPresent()) {
            amount = parsed.getAsDouble();
            i++;
        } else if (Character.isDigit(words.getFirst().charAt(0))) {
            throw new IllegalArgumentException("'" + words.getFirst() + "' is not a valid amount.");
        } else if (isNegativeNumber(words.getFirst())) {
            throw new IllegalArgumentException("The amount cannot be negative: '" + words.getFirst() + "'.");
        }

        MassUnit fromUnit = null;
        if (isUnit(words, i, catalog)) {
            fromUnit = MassUnit.parse(words.get(i)).get();
            i++;
        }
        if (i >= words.size()) {
            throw new IllegalArgumentException("What should I convert? Add an asset, e.g. \"" + Amounts.plain(amount) + " EUR to USD\".");
        }
        Asset from = asset(catalog, words.get(i++));

        if (i < words.size() && SEPARATORS.contains(words.get(i).toLowerCase(Locale.ROOT))) {
            i++;
            if (i >= words.size()) {
                throw new IllegalArgumentException("Convert " + from.code() + " into what? E.g. \"... to EUR\".");
            }
        }

        MassUnit toUnit = null;
        if (isUnit(words, i, catalog)) {
            toUnit = MassUnit.parse(words.get(i)).get();
            i++;
        }
        Asset to;
        if (i < words.size()) {
            to = asset(catalog, words.get(i++));
        } else {
            to = from.code().equals(home.code()) ? catalog.usd() : home;
        }
        if (i < words.size()) {
            throw new IllegalArgumentException("I did not understand '" + String.join(" ", words.subList(i, words.size()))
                    + "'. Try something like \"100 EUR to USD\".");
        }
        checkUnit(fromUnit, from);
        checkUnit(toUnit, to);
        return new ConversionQuery(amount, fromUnit, from, toUnit, to);
    }

    /** {@code true} for {@code -5}, {@code -0.5} or {@code −5} (with a real minus sign). */
    private static boolean isNegativeNumber(String word) {
        return word.length() > 1 && (word.charAt(0) == '-' || word.charAt(0) == '\u2212')
                && (Character.isDigit(word.charAt(1)) || word.charAt(1) == '.' || word.charAt(1) == ',');
    }

    /**
     * {@code true} if the word at {@code index} is a mass unit in front of an asset. Some words are
     * both: "pound" is the unit lb and the British pound. They are only read as a unit in front of
     * something sold by weight ("1 pound coffee"), otherwise as the asset ("100 pound to EUR").
     */
    private static boolean isUnit(List<String> words, int index, AssetCatalog catalog) {
        if (index + 1 >= words.size() || MassUnit.parse(words.get(index)).isEmpty()) {
            return false; // a unit needs an asset after it
        }
        boolean alsoAnAsset = catalog.find(words.get(index)).isPresent();
        return !alsoAnAsset || catalog.find(words.get(index + 1)).filter(Asset::hasMass).isPresent();
    }

    private static void checkUnit(MassUnit unit, Asset asset) {
        if (unit != null && !asset.hasMass()) {
            throw new IllegalArgumentException(asset.code() + " (" + asset.name() + ") is not sold by weight, so '"
                    + unit.id() + "' cannot be used with it.");
        }
    }

    private static Asset asset(AssetCatalog catalog, String word) {
        if (catalog.find(word).isEmpty() && MassUnit.parse(word).isPresent()) {
            throw new IllegalArgumentException("'" + word + "' is a unit - name the asset after it, e.g. \"100 EUR to "
                    + word + " XAU\".");
        }
        return catalog.find(word).orElseThrow(() -> new IllegalArgumentException(Suggestions.unknownAsset(catalog, word)));
    }

    /** Splits glued amounts ({@code 100eur}) and drops empty words. */
    static List<String> split(List<String> tokens) {
        List<String> words = new ArrayList<>();
        for (String token : tokens) {
            for (String word : token.trim().split("\\s+")) {
                if (word.isEmpty()) {
                    continue;
                }
                Matcher glued = GLUED.matcher(word);
                if (glued.matches() && Amounts.parse(glued.group(1)).isPresent()) {
                    words.add(glued.group(1));
                    words.add(glued.group(2));
                } else {
                    words.add(word);
                }
            }
        }
        return words;
    }

    /** {@code 100 EUR}, {@code 250 g XAG}. */
    public String describeFrom() {
        return Amounts.plain(amount) + " " + (fromUnit != null ? fromUnit.id() + " " : "") + from.code();
    }

    /** Label of the target unit, e.g. {@code USD} or {@code g XAG}. */
    public String describeTo() {
        return (toUnit != null ? toUnit.id() + " " : "") + to.code();
    }
}
