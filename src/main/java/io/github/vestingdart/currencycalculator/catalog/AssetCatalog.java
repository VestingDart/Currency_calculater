package io.github.vestingdart.currencycalculator.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.AssetCategory;
import io.github.vestingdart.currencycalculator.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * All assets the application knows, loaded from {@code catalog/assets.json} on the classpath.
 *
 * <p>Lookups are case-insensitive and also accept aliases, so the command line understands
 * {@code "eur"}, {@code "EUR"}, {@code "€"} and {@code "gold"} alike.
 */
public final class AssetCatalog {

    /** Classpath location of the default catalog. */
    public static final String DEFAULT_RESOURCE = "/catalog/assets.json";

    private final List<Asset> assets;
    private final Map<String, Asset> byKey;

    public AssetCatalog(List<Asset> assets) {
        this.assets = List.copyOf(assets);
        this.byKey = buildIndex(this.assets);
        if (find(Asset.USD).isEmpty()) {
            throw new IllegalArgumentException("The asset catalog must contain the US dollar (USD)");
        }
        for (Asset asset : this.assets) {
            if (asset.priceCurrency() != null && find(asset.priceCurrency()).isEmpty()) {
                throw new IllegalArgumentException("Asset " + asset.code() + " has the unknown price currency "
                        + asset.priceCurrency());
            }
        }
    }

    /** Loads the catalog that ships with the application. */
    public static AssetCatalog loadDefault() {
        try (InputStream in = AssetCatalog.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Asset catalog " + DEFAULT_RESOURCE + " not found on the classpath");
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the asset catalog", e);
        }
    }

    /** Parses a catalog JSON document (see {@code catalog/assets.json} for the format). */
    public static AssetCatalog parse(String json) {
        JsonNode root;
        try {
            root = Json.parse(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("The asset catalog is not valid JSON: " + e.getMessage(), e);
        }
        JsonNode list = root.path("assets");
        if (!list.isArray()) {
            throw new IllegalArgumentException("The asset catalog needs an \"assets\" array");
        }
        List<Asset> assets = new ArrayList<>();
        for (JsonNode node : list) {
            assets.add(parseAsset(node));
        }
        return new AssetCatalog(assets);
    }

    private static Asset parseAsset(JsonNode node) {
        String code = Json.text(node, "code")
                .orElseThrow(() -> new IllegalArgumentException("Every asset needs a \"code\": " + node));
        String name = Json.text(node, "name")
                .orElseThrow(() -> new IllegalArgumentException("Asset " + code + " needs a \"name\""));
        String categoryText = Json.text(node, "category")
                .orElseThrow(() -> new IllegalArgumentException("Asset " + code + " needs a \"category\""));
        AssetCategory category;
        try {
            category = AssetCategory.valueOf(categoryText.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Asset " + code + " has an unknown category '" + categoryText + "'", e);
        }
        return new Asset(
                code.trim().toUpperCase(Locale.ROOT),
                name,
                stringMap(node.get("names")),
                category,
                Json.text(node, "unit").orElse(null),
                Json.number(node, "gramsPerUnit").orElse(null),
                Json.text(node, "symbol").orElse(null),
                Json.text(node, "icon").orElse(null),
                stringList(node.get("aliases")),
                stringMap(node.get("sources")),
                Json.text(node, "priceCurrency").map(c -> c.trim().toUpperCase(Locale.ROOT)).orElse(null));
    }

    private static Map<String, String> stringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            if (field.getValue().isTextual() && !field.getValue().asText().isBlank()) {
                map.put(field.getKey(), field.getValue().asText());
            }
        }
        return map;
    }

    private static List<String> stringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        node.forEach(element -> {
            if (element.isTextual() && !element.asText().isBlank()) {
                list.add(element.asText());
            }
        });
        return list;
    }

    private static Map<String, Asset> buildIndex(List<Asset> assets) {
        Map<String, Asset> index = new HashMap<>();
        // 1) codes always win ...
        for (Asset asset : assets) {
            Asset previous = index.put(normalize(asset.code()), asset);
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate asset code " + asset.code());
            }
        }
        // 2) ... then symbols and aliases, as long as they are unambiguous.
        Map<String, Asset> secondary = new HashMap<>();
        Map<String, Boolean> ambiguous = new HashMap<>();
        for (Asset asset : assets) {
            List<String> keys = new ArrayList<>(asset.aliases());
            if (asset.symbol() != null) {
                keys.add(asset.symbol());
            }
            for (String key : keys) {
                String normalized = normalize(key);
                if (normalized.isEmpty() || index.containsKey(normalized)) {
                    continue;
                }
                Asset existing = secondary.putIfAbsent(normalized, asset);
                if (existing != null && existing != asset) {
                    ambiguous.put(normalized, true); // e.g. "kr" is used by SEK, NOK, DKK and ISK
                }
            }
        }
        ambiguous.keySet().forEach(secondary::remove);
        index.putAll(secondary);
        return Map.copyOf(index);
    }

    private static String normalize(String key) {
        return key == null ? "" : key.trim().toUpperCase(Locale.ROOT);
    }

    /** All assets in catalog order. */
    public List<Asset> all() {
        return assets;
    }

    /** Finds an asset by code, alias or unambiguous symbol (case-insensitive). */
    public Optional<Asset> find(String codeOrAlias) {
        return Optional.ofNullable(byKey.get(normalize(codeOrAlias)));
    }

    /** Like {@link #find(String)} but throws a helpful exception if nothing matches. */
    public Asset require(String codeOrAlias) {
        return find(codeOrAlias).orElseThrow(() -> new UnknownAssetException(codeOrAlias));
    }

    /** The US dollar - every price is normalised to it. */
    public Asset usd() {
        return require(Asset.USD);
    }

    /** Assets grouped by category, in catalog order. */
    public Map<AssetCategory, List<Asset>> byCategory() {
        Map<AssetCategory, List<Asset>> grouped = new EnumMap<>(AssetCategory.class);
        for (Asset asset : assets) {
            grouped.computeIfAbsent(asset.category(), c -> new ArrayList<>()).add(asset);
        }
        grouped.replaceAll((category, list) -> Collections.unmodifiableList(list));
        return Collections.unmodifiableMap(grouped);
    }

    /** Number of assets. */
    public int size() {
        return assets.size();
    }

    /** Thrown when the user asks for an asset the catalog does not know. */
    public static final class UnknownAssetException extends IllegalArgumentException {
        private final String input;

        public UnknownAssetException(String input) {
            super("Unknown asset '" + input + "'. Use the 'list' command to see all supported codes.");
            this.input = input;
        }

        /** What the user typed. */
        public String input() {
            return input;
        }
    }
}
