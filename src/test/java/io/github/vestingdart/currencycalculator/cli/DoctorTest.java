package io.github.vestingdart.currencycalculator.cli;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.provider.MarketDataProvider;
import io.github.vestingdart.currencycalculator.provider.ProviderException;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The {@code doctor} command, with the demo provider and fakes instead of real web APIs. */
class DoctorTest {

    private static final AssetCatalog CATALOG = AssetCatalog.loadDefault();

    private final DemoProvider demo = new DemoProvider(new MutableClock(Instant.parse("2026-12-12T00:00:00Z")));
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final Doctor doctor = new Doctor(CATALOG, new Terminal(new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false, false));

    /** A data source that cannot be reached. */
    private static final MarketDataProvider BLOCKED = new FakeProvider("blocked") {
        @Override
        public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
            throw new ProviderException(id(), "HTTP 403 Forbidden");
        }
    };

    /** A data source that answers, but without any price. */
    private static final MarketDataProvider EMPTY = new FakeProvider("empty") {
        @Override
        public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) {
            return Map.of();
        }
    };

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void reportsWorkingSourcesWithSamplePrices() {
        int exit = doctor.run(List.of(demo));

        assertThat(exit).isEqualTo(Cli.OK);
        assertThat(output()).contains("Checking the data sources")
                .contains("Demo data (simulated)  OK  ")
                .contains("EUR 1.0786 USD, XAU 3,729.42 USD, BTC 47,979.64 USD, 1M chart: 744 points")
                .contains("All 1 data sources work.");
    }

    @Test
    void namesTheProblemOfEachFailingSource() {
        Doctor.Check blocked = doctor.check(BLOCKED);
        Doctor.Check empty = doctor.check(EMPTY);
        Doctor.Check nothingToAsk = doctor.check(new FakeProvider("picky") {
            @Override
            public boolean supportsQuotes(Asset asset) {
                return false;
            }
        });

        assertThat(blocked.ok()).isFalse();
        assertThat(blocked.details()).isEqualTo("[blocked] HTTP 403 Forbidden");
        assertThat(empty.ok()).isFalse();
        assertThat(empty.details()).isEqualTo("answered, but without prices");
        assertThat(nothingToAsk.ok()).isFalse();
        assertThat(nothingToAsk.details()).isEqualTo("supports none of the catalog's assets");
    }

    @Test
    void failsWhenNoSourceWorks() {
        int exit = doctor.run(List.of(BLOCKED, EMPTY));

        assertThat(exit).isEqualTo(Cli.FAILED);
        assertThat(output()).contains("FAIL").contains("No data source could be reached.").contains("--demo");
    }

    @Test
    void someWorkingSourcesAreEnough() {
        int exit = doctor.run(List.of(demo, BLOCKED));

        assertThat(exit).isEqualTo(Cli.OK);
        assertThat(output()).contains("1 of 2 data sources work.");
    }

    /** A provider that knows every asset; the tests override what they need. */
    private abstract static class FakeProvider implements MarketDataProvider {
        private final String id;

        FakeProvider(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String displayName() {
            return "Fake " + id;
        }

        @Override
        public String website() {
            return "https://example.org";
        }

        @Override
        public boolean supportsQuotes(Asset asset) {
            return true;
        }

        @Override
        public Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException {
            throw new ProviderException(id, "not expected in this test");
        }
    }
}
