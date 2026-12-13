package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.model.Quote;

import java.time.Instant;

/**
 * The maths of "anything against anything".
 *
 * <p>Every {@link Quote} knows the US-dollar price of one unit of its asset. The price of asset
 * {@code A} in asset {@code B} is therefore simply {@code usd(A) / usd(B)}:
 *
 * <pre>
 *   1 XAU = 3742.50 USD,  1 EUR = 1.0786 USD
 *   ⇒ 1 XAU = 3742.50 / 1.0786 = 3469.78 EUR
 * </pre>
 *
 * This is called a <em>cross rate</em> (triangulation via the dollar), and it is exactly how
 * banks compute rates for currency pairs that are rarely traded directly.
 */
public final class CrossRates {

    private CrossRates() {
    }

    /** Price of one {@code base} in {@code quote}, from the two USD quotes. */
    public static PairQuote pair(Quote base, Quote quote) {
        double rate = base.usd() / quote.usd();
        Double previous = null;
        if (base.previousUsd() != null && quote.previousUsd() != null && quote.previousUsd() > 0) {
            previous = base.previousUsd() / quote.previousUsd();
        }
        Instant time = base.time().isBefore(quote.time()) ? base.time() : quote.time();
        return new PairQuote(base.asset(), quote.asset(), rate, previous, time,
                Freshness.worst(base.freshness(), quote.freshness()), base.source(), quote.source());
    }

    /**
     * Converts an amount of {@code from} into {@code to}.
     *
     * @param amount   amount of {@code from}, in {@code fromUnit} if given, else in the asset's own unit
     * @param fromUnit optional mass unit for the input; only allowed if {@code from} has a mass
     * @param toUnit   optional mass unit for the result; only allowed if {@code to} has a mass
     * @return the amount of {@code to}
     * @throws IllegalArgumentException if a mass unit is used for an asset that is not a mass
     */
    public static double convert(double amount, Asset from, MassUnit fromUnit, Asset to, MassUnit toUnit,
                                 PairQuote pair) {
        return amount * unitRate(from, fromUnit, to, toUnit, pair);
    }

    /**
     * The price of one {@code fromUnit} of {@code from}, expressed in {@code toUnit} of {@code to}.
     * Example: 1 g of gold in EUR = (price of 1 troy oz in EUR) × (1 g / 31.1034768 g).
     */
    public static double unitRate(Asset from, MassUnit fromUnit, Asset to, MassUnit toUnit, PairQuote pair) {
        return pair.rate() * unitsPerMassUnit(from, fromUnit) / unitsPerMassUnit(to, toUnit);
    }

    /** How many native units of {@code asset} one {@code unit} is (1 kg of gold = 32.15 troy oz). */
    static double unitsPerMassUnit(Asset asset, MassUnit unit) {
        if (unit == null) {
            return 1.0;
        }
        if (!asset.hasMass()) {
            throw new IllegalArgumentException(asset.code() + " is not a physical quantity - the unit '"
                    + unit.id() + "' cannot be used with it");
        }
        return unit.grams() / asset.gramsPerUnit();
    }
}
