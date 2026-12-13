package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import io.github.vestingdart.currencycalculator.model.Quote;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** "Anything in anything": cross rates via the dollar, and amounts in grams, kilograms or tonnes. */
class CrossRatesTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final Instant NOON = Instant.parse("2026-12-12T12:00:00Z");
    private static final double GRAMS_PER_TROY_OUNCE = 31.1034768;

    private static final Asset USD = CATALOG.require("USD");
    private static final Asset EUR = CATALOG.require("EUR");
    private static final Asset BTC = CATALOG.require("BTC");
    private static final Asset GOLD = CATALOG.require("XAU");
    private static final Asset SILVER = CATALOG.require("XAG");
    private static final Asset COPPER = CATALOG.require("XCU");
    private static final Asset BRENT = CATALOG.require("BRENT");

    /** A live USD quote observed at noon, as the MarketDataService stores it. */
    private static Quote quote(String asset, double usd, Double previousUsd) {
        return quote(asset, usd, previousUsd, NOON, "yahoo", Freshness.LIVE);
    }

    private static Quote quote(String asset, double usd, Double previousUsd, Instant time, String source,
                               Freshness freshness) {
        return new Quote(asset, usd, previousUsd, time, source, freshness, NOON, List.of());
    }

    // ---------------------------------------------------------------- pair()

    @Test
    void thePriceOfAInBIsTheDollarPriceOfADividedByTheDollarPriceOfB() {
        // 1 XAU = 3742.50 USD and 1 EUR = 1.0786 USD  =>  1 XAU = 3742.50 / 1.0786 = 3469.78 EUR
        PairQuote goldInEuro = CrossRates.pair(quote("XAU", 3742.50, null), quote("EUR", 1.0786, null));

        assertThat(goldInEuro.base()).isEqualTo("XAU");
        assertThat(goldInEuro.quote()).isEqualTo("EUR");
        assertThat(goldInEuro.rate()).isCloseTo(3469.78, within(0.01));
    }

    @Test
    void againstTheDollarTheRateIsTheDollarPriceItself() {
        Quote gold = quote("XAU", 3742.50, 3700.0);
        Quote dollar = Quote.usd(NOON);

        assertThat(CrossRates.pair(gold, dollar).rate()).isEqualTo(3742.50);
        assertThat(CrossRates.pair(gold, dollar).previous()).isEqualTo(3700.0);
        assertThat(CrossRates.pair(dollar, gold).rate()).isCloseTo(1 / 3742.50, within(1e-15));
    }

    @Test
    void thePreviousRateIsOnlyKnownIfBothLegsHaveAPreviousClose() {
        Quote goldWithClose = quote("XAU", 3000, 2900.0);
        Quote goldWithoutClose = quote("XAU", 3000, null);
        Quote euroWithClose = quote("EUR", 1.10, 1.08);
        Quote euroWithoutClose = quote("EUR", 1.10, null);
        Quote euroWithBrokenClose = quote("EUR", 1.10, 0.0);

        assertThat(CrossRates.pair(goldWithClose, euroWithClose).previous()).isCloseTo(2900 / 1.08, within(1e-9));
        assertThat(CrossRates.pair(goldWithoutClose, euroWithClose).previous()).isNull();
        assertThat(CrossRates.pair(goldWithClose, euroWithoutClose).previous()).isNull();
        assertThat(CrossRates.pair(goldWithClose, euroWithBrokenClose).previous()).isNull(); // no division by zero
        assertThat(CrossRates.pair(goldWithClose, euroWithoutClose).changePercent()).isNull();
    }

    @Test
    void aPairIsAsOldAsItsOlderLegAndAsFreshAsItsWorseLeg() {
        Instant anHourAgo = NOON.minusSeconds(3600);
        Quote liveGold = quote("XAU", 3000, null, NOON, "yahoo", Freshness.LIVE);
        Quote dailyEuro = quote("EUR", 1.10, null, anHourAgo, "frankfurter", Freshness.DAILY);

        PairQuote goldInEuro = CrossRates.pair(liveGold, dailyEuro);
        PairQuote euroInGold = CrossRates.pair(dailyEuro, liveGold);

        assertThat(goldInEuro.time()).isEqualTo(anHourAgo);
        assertThat(euroInGold.time()).isEqualTo(anHourAgo);
        assertThat(goldInEuro.freshness()).isEqualTo(Freshness.DAILY);
        assertThat(euroInGold.freshness()).isEqualTo(Freshness.DAILY);
    }

    @Test
    void aPairRemembersTheSourceOfEachLeg() {
        PairQuote goldInEuro = CrossRates.pair(
                quote("XAU", 3000, null, NOON, "goldapi", Freshness.LIVE),
                quote("EUR", 1.10, null, NOON, "coinbase", Freshness.LIVE));

        assertThat(goldInEuro.baseSource()).isEqualTo("goldapi");
        assertThat(goldInEuro.quoteSource()).isEqualTo("coinbase");
    }

    @Test
    void changePercentAndTheInversePair() {
        // now:      3300 USD / 1.10 USD = 3000 EUR per ounce
        // previous: 3000 USD / 1.25 USD = 2400 EUR per ounce  =>  +25 %
        PairQuote goldInEuro = CrossRates.pair(
                quote("XAU", 3300, 3000.0, NOON, "yahoo", Freshness.LIVE),
                quote("EUR", 1.10, 1.25, NOON, "frankfurter", Freshness.DAILY));

        assertThat(goldInEuro.rate()).isCloseTo(3000, within(1e-9));
        assertThat(goldInEuro.previous()).isCloseTo(2400, within(1e-9));
        assertThat(goldInEuro.changePercent()).isCloseTo(25.0, within(1e-9));

        PairQuote euroInGold = goldInEuro.inverse();

        assertThat(euroInGold.base()).isEqualTo("EUR");
        assertThat(euroInGold.quote()).isEqualTo("XAU");
        assertThat(euroInGold.rate()).isCloseTo(1 / 3000.0, within(1e-15));
        assertThat(euroInGold.changePercent()).isCloseTo(-20.0, within(1e-9)); // 1/3000 vs 1/2400
        assertThat(euroInGold.baseSource()).isEqualTo("frankfurter");
        assertThat(euroInGold.quoteSource()).isEqualTo("yahoo");
        assertThat(euroInGold.time()).isEqualTo(goldInEuro.time());
        assertThat(euroInGold.freshness()).isEqualTo(Freshness.DAILY);
    }

    // ---------------------------------------------------------------- convert() and unitRate()

    @Test
    void withoutUnitsAnAmountIsSimplyMultipliedByTheRate() {
        PairQuote goldInEuro = CrossRates.pair(quote("XAU", 3300, null), quote("EUR", 1.10, null)); // 3000 EUR

        assertThat(CrossRates.convert(2.5, GOLD, null, EUR, null, goldInEuro)).isCloseTo(7500, within(1e-9));
        assertThat(CrossRates.unitRate(GOLD, null, EUR, null, goldInEuro)).isEqualTo(goldInEuro.rate());
    }

    @Test
    void oneGramOfGoldCostsTheOuncePriceDividedBy31Point1() {
        // 1 troy ounce = 31.1034768 g, so at 3110.34768 USD per ounce one gram costs exactly 100 USD.
        PairQuote goldInDollars = CrossRates.pair(quote("XAU", 3110.34768, null), Quote.usd(NOON));

        assertThat(CrossRates.unitRate(GOLD, MassUnit.G, USD, null, goldInDollars)).isCloseTo(100, within(1e-9));
        assertThat(CrossRates.convert(10, GOLD, MassUnit.G, USD, null, goldInDollars)).isCloseTo(1000, within(1e-9));
    }

    @Test
    void aKilogramOfGoldInOuncesOfSilver() {
        // 1 oz gold = 3000 USD and 1 oz silver = 30 USD  =>  1 oz gold = 100 oz silver
        PairQuote goldInSilver = CrossRates.pair(quote("XAU", 3000, null), quote("XAG", 30, null));
        double ouncesPerKilogram = 1000 / GRAMS_PER_TROY_OUNCE; // about 32.15

        assertThat(CrossRates.convert(1, GOLD, MassUnit.KG, SILVER, MassUnit.OZ, goldInSilver))
                .isCloseTo(100 * ouncesPerKilogram, within(1e-9));
        // The same unit on both sides cancels out: 1 kg of gold is worth 100 kg of silver.
        assertThat(CrossRates.unitRate(GOLD, MassUnit.KG, SILVER, MassUnit.KG, goldInSilver))
                .isCloseTo(100, within(1e-9));
    }

    @Test
    void anAmountOfMoneyInGramsOfGold() {
        // 1000 EUR = 1100 USD buy 1100 / 3300 = 1/3 troy ounce of gold, which is 10.37 g.
        PairQuote euroInGold = CrossRates.pair(quote("EUR", 1.10, null), quote("XAU", 3300, null));

        assertThat(CrossRates.convert(1000, EUR, null, GOLD, MassUnit.G, euroInGold))
                .isCloseTo(GRAMS_PER_TROY_OUNCE / 3, within(1e-9));
    }

    @Test
    void anAssetPricedPerPoundCanBeConvertedInTonnes() {
        // Copper is quoted per pound: 1 t = 1 000 000 g / 453.59237 g = 2204.62 lb
        PairQuote copperInDollars = CrossRates.pair(quote("XCU", 4.5, null), Quote.usd(NOON));

        assertThat(CrossRates.convert(1, COPPER, MassUnit.T, USD, null, copperInDollars))
                .isCloseTo(4.5 * 1_000_000 / 453.59237, within(1e-6));
    }

    @Test
    void massUnitsAreRejectedForAssetsThatAreNotAMass() {
        PairQuote euroInBitcoin = CrossRates.pair(quote("EUR", 1.10, null), quote("BTC", 90_000, null));
        PairQuote goldInEuro = CrossRates.pair(quote("XAU", 3300, null), quote("EUR", 1.10, null));
        PairQuote brentInDollars = CrossRates.pair(quote("BRENT", 80, null), Quote.usd(NOON));

        assertThatThrownBy(() -> CrossRates.convert(1, EUR, MassUnit.G, BTC, null, euroInBitcoin))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EUR is not a physical quantity")
                .hasMessageContaining("'g'");
        // ... also on the target side
        assertThatThrownBy(() -> CrossRates.convert(1, GOLD, MassUnit.OZ, EUR, MassUnit.KG, goldInEuro))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EUR")
                .hasMessageContaining("'kg'");
        // A barrel of oil is a volume: there is no mass to convert from.
        assertThatThrownBy(() -> CrossRates.unitRate(BRENT, MassUnit.KG, USD, null, brentInDollars))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BRENT");
    }
}
