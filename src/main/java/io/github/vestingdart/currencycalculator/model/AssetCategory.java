package io.github.vestingdart.currencycalculator.model;

/**
 * The groups an {@link Asset} can belong to. The dashboard shows one tab per category.
 */
public enum AssetCategory {
    FIAT("Currencies"),
    METAL("Metals"),
    ENERGY("Energy"),
    AGRICULTURE("Agriculture"),
    INDEX("Stock indices"),
    CRYPTO("Crypto");

    private final String label;

    AssetCategory(String label) {
        this.label = label;
    }

    /** Human-readable English label, e.g. for the command line. */
    public String label() {
        return label;
    }
}
