package io.github.vestingdart.currencycalculator.model;

import java.util.Locale;
import java.util.Optional;

/**
 * Mass units for assets that are a physical quantity (gold, silver, coffee, ...).
 *
 * <p>Precious metals are traded per <em>troy</em> ounce (31.1034768 g), which is heavier than the
 * "normal" avoirdupois ounce (28.35 g). That is why {@link #OZ} means troy ounce here.
 */
public enum MassUnit {
    OZ("oz", "troy oz", 31.1034768),
    G("g", "g", 1.0),
    KG("kg", "kg", 1000.0),
    LB("lb", "lb", 453.59237),
    T("t", "t", 1_000_000.0);

    private final String id;
    private final String label;
    private final double grams;

    MassUnit(String id, String label, double grams) {
        this.id = id;
        this.label = label;
        this.grams = grams;
    }

    /** Short id used in URLs and on the command line, e.g. {@code "g"}. */
    public String id() {
        return id;
    }

    /** Display label, e.g. {@code "troy oz"}. */
    public String label() {
        return label;
    }

    /** Grams per one unit. */
    public double grams() {
        return grams;
    }

    /** Parses ids and common spellings: "g", "gram", "kg", "oz", "ozt", "troy oz", "lb", "t", "tonne". */
    public static Optional<MassUnit> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String normalized = text.trim().toLowerCase(Locale.ROOT).replace(".", "");
        return Optional.ofNullable(switch (normalized) {
            case "oz", "ozt", "troy oz", "troyoz", "troy-oz", "ounce", "ounces", "unze", "unzen" -> OZ;
            case "g", "gr", "gram", "grams", "gramm" -> G;
            case "kg", "kilo", "kilogram", "kilograms", "kilogramm" -> KG;
            case "lb", "lbs", "pound", "pounds", "pfund" -> LB;
            case "t", "tonne", "tonnes", "ton", "tons" -> T;
            default -> null;
        });
    }
}
