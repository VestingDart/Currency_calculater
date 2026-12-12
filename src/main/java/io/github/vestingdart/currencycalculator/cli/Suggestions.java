package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** "Did you mean ...?" hints for mistyped asset codes. */
final class Suggestions {

    private Suggestions() {
    }

    /** Message for an unknown asset, with up to three similar codes. */
    static String unknownAsset(AssetCatalog catalog, String input) {
        List<Asset> similar = similar(catalog, input, 3);
        String message = "Unknown asset '" + input + "'.";
        if (!similar.isEmpty()) {
            message += " Did you mean " + String.join(", ", similar.stream()
                    .map(a -> a.code() + " (" + a.name() + ")").toList()) + "?";
        } else {
            message += " Run 'list' to see all supported codes.";
        }
        return message;
    }

    static List<Asset> similar(AssetCatalog catalog, String input, int max) {
        String needle = input.trim().toUpperCase(Locale.ROOT);
        if (needle.length() < 2) {
            return List.of(); // everything is "similar" to a single letter
        }
        record Candidate(Asset asset, int distance) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Asset asset : catalog.all()) {
            int best = Integer.MAX_VALUE;
            for (String key : keys(asset)) {
                best = Math.min(best, distance(needle, key));
                if (key.length() >= 4 && needle.length() >= 3 && key.contains(needle)) {
                    best = Math.min(best, 1); // "DOLL" -> "US DOLLAR"
                }
            }
            int allowed = needle.length() <= 3 ? 1 : 2;
            if (best <= allowed) {
                candidates.add(new Candidate(asset, best));
            }
        }
        return candidates.stream()
                .sorted(Comparator.comparingInt(Candidate::distance))
                .limit(max)
                .map(Candidate::asset)
                .toList();
    }

    private static Set<String> keys(Asset asset) {
        Set<String> keys = new LinkedHashSet<>();
        keys.add(asset.code());
        keys.add(asset.name().toUpperCase(Locale.ROOT));
        asset.names().values().forEach(name -> keys.add(name.toUpperCase(Locale.ROOT)));
        asset.aliases().forEach(alias -> keys.add(alias.toUpperCase(Locale.ROOT)));
        return keys;
    }

    /** Levenshtein distance. */
    static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }
}
