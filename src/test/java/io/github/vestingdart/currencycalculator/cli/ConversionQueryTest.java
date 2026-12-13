package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.MassUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversionQueryTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();
    private static final Asset EUR = CATALOG.require("EUR");

    /** Parses a line as typed, with EUR as home currency. */
    private static ConversionQuery parse(String line) {
        return parse(line, EUR);
    }

    private static ConversionQuery parse(String line, Asset home) {
        return ConversionQuery.parse(List.of(line), CATALOG, home);
    }

    /** The query as one line, e.g. {@code 250 g XAG -> CHF}. */
    private static String text(ConversionQuery query) {
        return query.describeFrom() + " -> " + query.describeTo();
    }

    // ---------------------------------------------------------------- what people type

    @Test
    void amountFromAndTo() {
        ConversionQuery query = parse("100 EUR to USD");

        assertThat(query.amount()).isEqualTo(100.0);
        assertThat(query.from().code()).isEqualTo("EUR");
        assertThat(query.to().code()).isEqualTo("USD");
        assertThat(query.fromUnit()).isNull();
        assertThat(query.toUnit()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"100 EUR USD", "100 eur in usd", "100 EUR into USD", "100 EUR = USD", "100 EUR -> USD",
            "100 EUR => USD", "100 EUR nach USD", "100 EUR zu USD", "100 EUR as USD", "100eur usd", "100€ in $",
            "100 euro to dollar"})
    void understandsManyWaysToSayTheSame(String line) {
        assertThat(text(parse(line))).isEqualTo("100 EUR -> USD");
    }

    @Test
    void metalsCanBeWeighedInAnyUnit() {
        assertThat(text(parse("1 oz gold in EUR"))).isEqualTo("1 oz XAU -> EUR");
        assertThat(text(parse("250g XAG CHF"))).isEqualTo("250 g XAG -> CHF");
        assertThat(text(parse("1,5 kg silver"))).isEqualTo("1.5 kg XAG -> EUR");
        assertThat(text(parse("1 kg XAU in oz XAG"))).isEqualTo("1 kg XAU -> oz XAG");
        assertThat(parse("2 tonnes cocoa in USD").fromUnit()).isEqualTo(MassUnit.T);
    }

    @Test
    void theAmountIsOneUnlessGiven() {
        assertThat(text(parse("gold"))).isEqualTo("1 XAU -> EUR");
        assertThat(text(parse("1.000.000 JPY to EUR"))).isEqualTo("1,000,000 JPY -> EUR");
    }

    @Test
    void theTargetIsTheHomeCurrencyOrElseTheDollar() {
        Asset chf = CATALOG.require("CHF");

        assertThat(parse("100 EUR", chf).to()).isEqualTo(chf);
        assertThat(parse("100 CHF", chf).to().code()).isEqualTo("USD"); // already in the home currency
        assertThat(parse("100 EUR").to().code()).isEqualTo("USD");
    }

    // ---------------------------------------------------------------- "pound": a unit and a currency

    @Test
    void poundIsTheBritishPoundUnlessSomethingSoldByWeightFollows() {
        assertThat(text(parse("100 pound to EUR"))).isEqualTo("100 GBP -> EUR");
        assertThat(text(parse("100 pound EUR"))).isEqualTo("100 GBP -> EUR");
        assertThat(text(parse("100 pound"))).isEqualTo("100 GBP -> EUR");
        assertThat(text(parse("100 EUR in pound"))).isEqualTo("100 EUR -> GBP");
        assertThat(text(parse("1 kg gold in pound"))).isEqualTo("1 kg XAU -> GBP");

        assertThat(text(parse("1 pound coffee in EUR"))).isEqualTo("1 lb COFFEE -> EUR");
        assertThat(text(parse("2 pounds coffee"))).isEqualTo("2 lb COFFEE -> EUR");
        assertThat(text(parse("100 EUR to pound gold"))).isEqualTo("100 EUR -> lb XAU");
    }

    // ---------------------------------------------------------------- mistakes

    @Test
    void aUnitNeedsSomethingSoldByWeight() {
        assertThatThrownBy(() -> parse("100 g EUR"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EUR (Euro) is not sold by weight, so 'g' cannot be used with it.");
        assertThatThrownBy(() -> parse("1 XAU in kg USD"))
                .hasMessage("USD (US Dollar) is not sold by weight, so 'kg' cannot be used with it.");
        assertThatThrownBy(() -> parse("100 kg"))
                .hasMessageStartingWith("'kg' is a unit - name the asset after it");
    }

    @Test
    void explainsWhatIsMissingOrNotUnderstood() {
        assertThatThrownBy(() -> parse(""))
                .hasMessage("Tell me what to convert, e.g. \"100 EUR to USD\" or \"1 oz gold in EUR\".");
        assertThatThrownBy(() -> parse("100"))
                .hasMessage("What should I convert? Add an asset, e.g. \"100 EUR to USD\".");
        assertThatThrownBy(() -> parse("100 EUR to"))
                .hasMessage("Convert EUR into what? E.g. \"... to EUR\".");
        assertThatThrownBy(() -> parse("100 EUR to USD please"))
                .hasMessage("I did not understand 'please'. Try something like \"100 EUR to USD\".");
        assertThatThrownBy(() -> parse("1x5 EUR"))
                .hasMessage("'1x5' is not a valid amount.");
        assertThatThrownBy(() -> parse("-5 EUR to USD"))
                .hasMessage("The amount cannot be negative: '-5'.");
        assertThatThrownBy(() -> parse("\u22120.5 oz gold"))
                .hasMessage("The amount cannot be negative: '\u22120.5'.");
        assertThatThrownBy(() -> parse("100 silberr in EUR"))
                .hasMessage("Unknown asset 'silberr'. Did you mean XAG (Silver)?");
        assertThatThrownBy(() -> parse("100 g silberr"))
                .hasMessage("Unknown asset 'silberr'. Did you mean XAG (Silver)?");
    }

    // ---------------------------------------------------------------- pieces

    @Test
    void splitsAmountsGluedToAWord() {
        assertThat(ConversionQuery.split(List.of("100eur"))).containsExactly("100", "eur");
        assertThat(ConversionQuery.split(List.of("1,5kg", "XAU"))).containsExactly("1,5", "kg", "XAU");
        assertThat(ConversionQuery.split(List.of("100$"))).containsExactly("100", "$");
        assertThat(ConversionQuery.split(List.of("  100   EUR ", ""))).containsExactly("100", "EUR");
        assertThat(ConversionQuery.split(List.of("XAU"))).containsExactly("XAU");
    }

    @Test
    void describesBothSidesForTheOutput() {
        ConversionQuery query = parse("1234.5 EUR in g XAU");

        assertThat(query.describeFrom()).isEqualTo("1,234.5 EUR");
        assertThat(query.describeTo()).isEqualTo("g XAU");
    }
}
