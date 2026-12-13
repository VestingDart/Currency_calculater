package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.catalog.AssetCatalog;
import io.github.vestingdart.currencycalculator.model.Asset;
import io.github.vestingdart.currencycalculator.model.Freshness;
import io.github.vestingdart.currencycalculator.model.HistoryRange;
import io.github.vestingdart.currencycalculator.model.PricePoint;
import io.github.vestingdart.currencycalculator.model.PriceSeries;
import io.github.vestingdart.currencycalculator.model.ProviderQuote;
import io.github.vestingdart.currencycalculator.model.Quote;
import io.github.vestingdart.currencycalculator.provider.yahoo.YahooFinanceProvider;
import io.github.vestingdart.currencycalculator.testutil.FakeHttpFetcher;
import io.github.vestingdart.currencycalculator.testutil.Fixtures;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.vestingdart.currencycalculator.market.FakeProvider.OBSERVED;
import static io.github.vestingdart.currencycalculator.market.TestMarket.BTC;
import static io.github.vestingdart.currencycalculator.market.TestMarket.DAX;
import static io.github.vestingdart.currencycalculator.market.TestMarket.EUR;
import static io.github.vestingdart.currencycalculator.market.TestMarket.GBP;
import static io.github.vestingdart.currencycalculator.market.TestMarket.NOON;
import static io.github.vestingdart.currencycalculator.market.TestMarket.USD;
import static io.github.vestingdart.currencycalculator.market.TestMarket.XAU;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * The MarketDataService with in-memory {@link FakeProvider}s: fallback chains, currency conversion,
 * change notifications, background scheduling, provider health and price history.
 *
 * <p>Nothing here waits for real time: the tests move a {@link MutableClock} and call
 * {@code refresh}, {@code refreshRound()} and {@code dueAssets()} themselves. The catalog is the
 * small one of {@link TestMarket}: USD, EUR, GBP, XAU, DAX (quoted in EUR) and BTC.
 */
class MarketDataServiceTest {

    private static final Duration ONE_MINUTE = Duration.ofMinutes(1);
    private static final Instant MIDNIGHT = Instant.parse("2026-12-12T00:00:00Z");

    private final MutableClock clock = MutableClock.atNoon();
    private final List<MarketDataService> services = new ArrayList<>();

    @AfterEach
    void closeServices() {
        services.forEach(MarketDataService::close);
    }

    // ---------------------------------------------------------------- helpers

    /** A service with the default settings whose chains list the providers in the given order. */
    private MarketDataService service(FakeProvider... providers) {
        return service(RefreshSettings.defaults(), providers);
    }

    private MarketDataService service(RefreshSettings settings, FakeProvider... providers) {
        String[] chain = Arrays.stream(providers).map(FakeProvider::id).toArray(String[]::new);
        return closeLater(new MarketDataService(TestMarket.catalog(), List.of(providers), TestMarket.chains(chain),
                settings, clock));
    }

    private MarketDataService closeLater(MarketDataService service) {
        services.add(service);
        return service;
    }

    private static Quote stored(MarketDataService market, String code) {
        return market.quote(code).orElseThrow(() -> new AssertionError("No quote for " + code));
    }

    private static MarketDataService.ProviderStatus status(MarketDataService market, String providerId) {
        return market.providerStatus().stream()
                .filter(status -> status.id().equals(providerId))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> codes(List<Asset> assets) {
        return assets.stream().map(Asset::code).toList();
    }

    /** A point at a full hour (UTC) of 2026-12-12, e.g. {@code hour(9, 2100)}. */
    private static PricePoint hour(int hour, double value) {
        return new PricePoint(MIDNIGHT.plus(Duration.ofHours(hour)).toEpochMilli(), value);
    }

    /** A provider with a dollar price for every asset of the test catalog. */
    private static FakeProvider pricingEverything(String id) {
        return new FakeProvider(id).price("EUR", 1.10).price("GBP", 1.27).price("XAU", 3300)
                .price("DAX", 22_000).price("BTC", 90_000);
    }

    /** The euro at 1.10 USD (previous close 1.08) and the DAX at 20 000 EUR (previous close 19 800 EUR). */
    private static FakeProvider euroAndDax(String id) {
        return new FakeProvider(id)
                .price(new ProviderQuote("EUR", 1.10, 1.08, "USD", OBSERVED, id, Freshness.LIVE))
                .price(new ProviderQuote("DAX", 20_000, 19_800.0, "EUR", OBSERVED, id, Freshness.DELAYED));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(5, SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the test");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- fetching and fallback

    @Test
    void pricesComeFromTheFirstProviderOfTheChainInOneBatch() {
        FakeProvider first = new FakeProvider("first").price("EUR", 1.10).price("GBP", 1.27);
        FakeProvider second = new FakeProvider("second").price("EUR", 1.09);
        MarketDataService market = service(first, second);

        Map<String, Quote> result = market.refresh(List.of(EUR, GBP));

        assertThat(result).containsOnlyKeys("EUR", "GBP");
        Quote euro = stored(market, "EUR");
        assertThat(euro.usd()).isEqualTo(1.10);
        assertThat(euro.source()).isEqualTo("first");
        assertThat(euro.time()).isEqualTo(OBSERVED);
        assertThat(euro.updatedAt()).isEqualTo(NOON);
        assertThat(first.quoteRequests()).containsExactly(List.of("EUR", "GBP")); // one request for both
        assertThat(second.quoteRequests()).isEmpty();
        assertThat(market.providerStatus()).extracting(MarketDataService.ProviderStatus::id)
                .containsExactly("first", "second");
        assertThat(status(market, "first").state()).isEqualTo(ProviderHealth.State.OK);
        assertThat(status(market, "second").state()).isEqualTo(ProviderHealth.State.IDLE);
    }

    @Test
    void theSourcesOfAnAssetAreItsChainWithoutTheProvidersThatDoNotKnowIt() {
        FakeProvider first = new FakeProvider("first").notSupporting("BTC");
        FakeProvider second = new FakeProvider("second");
        FakeProvider third = new FakeProvider("third");
        // registered in another order than the chain asks them
        MarketDataService market = closeLater(new MarketDataService(TestMarket.catalog(), List.of(third, second, first),
                TestMarket.chains("first", "second", "third", "unknown"), RefreshSettings.defaults(), clock));

        assertThat(market.quoteSources(market.catalog().require("EUR"))).containsExactly("first", "second", "third");
        assertThat(market.quoteSources(market.catalog().require("BTC"))).containsExactly("second", "third");
    }

    @Test
    void whenTheFirstProviderFailsTheNextOneIsAsked() {
        FakeProvider broken = new FakeProvider("broken").price("EUR", 1.10).failing("HTTP 500");
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09);
        MarketDataService market = service(broken, backup);

        market.refresh(List.of(EUR));

        assertThat(stored(market, "EUR").source()).isEqualTo("backup");
        assertThat(stored(market, "EUR").usd()).isEqualTo(1.09);
        assertThat(broken.quoteRequests()).containsExactly(List.of("EUR"));
        assertThat(backup.quoteRequests()).containsExactly(List.of("EUR"));
        // The dashboard shows what went wrong.
        assertThat(status(market, "broken").state()).isEqualTo(ProviderHealth.State.DOWN);
        assertThat(status(market, "broken").counters().lastError()).contains("HTTP 500");
        assertThat(status(market, "backup").state()).isEqualTo(ProviderHealth.State.OK);
    }

    @Test
    void anUnexpectedExceptionIsHandledLikeAFailure() {
        FakeProvider buggy = new FakeProvider("buggy").price("EUR", 1.10).crashing();
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09);
        MarketDataService market = service(buggy, backup);

        market.refresh(List.of(EUR));

        assertThat(stored(market, "EUR").source()).isEqualTo("backup");
        assertThat(status(market, "buggy").counters().lastError())
                .startsWith("Unexpected error")
                .contains("bug in buggy");
    }

    @Test
    void assetsThatAProviderCouldNotPriceMoveOnAlone() {
        FakeProvider first = new FakeProvider("first").price("EUR", 1.10); // has no pound price
        FakeProvider second = new FakeProvider("second").price("EUR", 1.09).price("GBP", 1.27);
        MarketDataService market = service(first, second);

        Map<String, Quote> result = market.refresh(List.of(EUR, GBP));

        assertThat(result).containsOnlyKeys("EUR", "GBP");
        assertThat(result.get("EUR").source()).isEqualTo("first");
        assertThat(result.get("GBP").source()).isEqualTo("second");
        assertThat(second.quoteRequests()).containsExactly(List.of("GBP")); // only what is still missing
        assertThat(status(market, "first").state()).isEqualTo(ProviderHealth.State.OK);
    }

    @Test
    void providersThatDoNotSupportAnAssetAreNotAskedForIt() {
        FakeProvider first = new FakeProvider("first").price("EUR", 1.10).notSupporting("BTC");
        FakeProvider second = new FakeProvider("second").price("BTC", 90_000);
        MarketDataService market = service(first, second);

        market.refresh(List.of(EUR, BTC));

        assertThat(first.quoteRequests()).containsExactly(List.of("EUR"));
        assertThat(second.quoteRequests()).containsExactly(List.of("BTC"));
        assertThat(stored(market, "BTC").source()).isEqualTo("second");
    }

    @Test
    void whenEveryProviderFailsThereIsNoPrice() {
        FakeProvider first = new FakeProvider("first").failing("timeout");
        FakeProvider second = new FakeProvider("second").failing("HTTP 503");
        MarketDataService market = service(first, second);

        assertThat(market.refresh(List.of(EUR))).isEmpty();
        assertThat(market.missing()).contains("EUR");
        assertThatThrownBy(() -> market.freshQuote(EUR, ONE_MINUTE))
                .isInstanceOf(DataUnavailableException.class)
                .hasMessageContaining("EUR");
        assertThatThrownBy(() -> market.pair(XAU, EUR, ONE_MINUTE))
                .isInstanceOf(DataUnavailableException.class);
        // Every attempt asked each provider once - no endless retrying.
        assertThat(first.quoteRequests()).containsExactly(List.of("EUR"), List.of("EUR"), List.of("XAU", "EUR"));
        assertThat(second.quoteRequests()).hasSize(3);
    }

    @Test
    void freshQuoteOnlyFetchesWhenTheStoredQuoteIsTooOld() {
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10);
        MarketDataService market = service(provider);

        assertThat(market.freshQuote(EUR, ONE_MINUTE).usd()).isEqualTo(1.10);
        clock.advance(ONE_MINUTE);
        market.freshQuote(EUR, ONE_MINUTE); // exactly one minute old is still fresh enough
        assertThat(provider.quoteRequests()).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        provider.price("EUR", 1.11, OBSERVED.plusSeconds(61));
        assertThat(market.freshQuote(EUR, ONE_MINUTE).usd()).isEqualTo(1.11);
        assertThat(provider.quoteRequests()).hasSize(2);
    }

    @Test
    void freshQuoteFallsBackToTheLastKnownPriceWhenFetchingFails() {
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10);
        MarketDataService market = service(provider);
        market.refresh(List.of(EUR));
        provider.failing("timeout");
        clock.advance(Duration.ofMinutes(5));

        Quote euro = market.freshQuote(EUR, ONE_MINUTE);

        assertThat(euro.usd()).isEqualTo(1.10);
        assertThat(euro.updatedAt()).isEqualTo(NOON);    // the old quote ...
        assertThat(provider.quoteRequests()).hasSize(2); // ... after one more try
    }

    @Test
    void theDollarIsAlwaysKnownAndNeverFetched() {
        FakeProvider provider = new FakeProvider("p");
        MarketDataService market = service(provider);

        assertThat(market.refresh(List.of(USD))).isEmpty();
        Quote dollar = market.freshQuote(USD, ONE_MINUTE);

        assertThat(dollar.usd()).isEqualTo(1.0);
        assertThat(dollar.source()).isEqualTo("fixed");
        assertThat(market.snapshot()).containsOnlyKeys("USD");
        assertThat(market.missing()).containsExactly("EUR", "GBP", "XAU", "DAX", "BTC");
        assertThat(provider.quoteRequests()).isEmpty();
    }

    @Test
    void theSnapshotListsAllKnownPricesInCatalogOrder() {
        FakeProvider provider = new FakeProvider("p").price("BTC", 90_000).price("EUR", 1.10);
        MarketDataService market = service(provider);

        market.refresh(List.of(BTC, EUR));

        assertThat(market.snapshot().keySet()).containsExactly("USD", "EUR", "BTC");
        assertThat(market.missing()).containsExactly("GBP", "XAU", "DAX");
    }

    @Test
    void pairFetchesOnlyTheLegsThatAreTooOld() {
        FakeProvider provider = new FakeProvider("p").price("XAU", 3300).price("EUR", 1.10);
        MarketDataService market = service(provider);
        market.refresh(List.of(EUR));
        clock.advance(Duration.ofSeconds(30));

        PairQuote goldInEuro = market.pair(XAU, EUR, ONE_MINUTE);

        assertThat(goldInEuro.rate()).isCloseTo(3000, within(1e-9));
        assertThat(provider.quoteRequests()).containsExactly(List.of("EUR"), List.of("XAU"));
    }

    // ---------------------------------------------------------------- prices in other currencies

    @Test
    void anIndexQuotedInEurosIsConvertedWithTheEuroQuote() {
        FakeProvider provider = euroAndDax("p");
        MarketDataService market = service(provider);

        market.refresh(List.of(DAX, EUR)); // the euro comes in the same batch

        Quote dax = stored(market, "DAX");
        assertThat(dax.usd()).isCloseTo(22_000, within(1e-9));         // 20 000 EUR × 1.10
        assertThat(dax.previousUsd()).isCloseTo(21_384, within(1e-9)); // 19 800 EUR × 1.08, the euro's previous close
        assertThat(dax.freshness()).isEqualTo(Freshness.DELAYED);
        assertThat(dax.time()).isEqualTo(OBSERVED);
        assertThat(dax.source()).isEqualTo("p");
        assertThat(provider.quoteRequests()).containsExactly(List.of("DAX", "EUR"));
    }

    @Test
    void aStoredEuroQuoteIsUsed() {
        FakeProvider provider = euroAndDax("p");
        MarketDataService market = service(provider);
        market.refresh(List.of(EUR));

        market.refresh(List.of(DAX));

        assertThat(stored(market, "DAX").usd()).isCloseTo(22_000, within(1e-9));
        assertThat(provider.quoteRequests()).containsExactly(List.of("EUR"), List.of("DAX")); // no extra request
    }

    @Test
    void anUnknownEuroQuoteIsFetchedOnTheFly() {
        FakeProvider provider = euroAndDax("p");
        MarketDataService market = service(provider);
        RecordingListener listener = new RecordingListener();
        market.addListener(listener);

        market.refresh(List.of(DAX));

        assertThat(stored(market, "DAX").usd()).isCloseTo(22_000, within(1e-9));
        assertThat(stored(market, "EUR").usd()).isEqualTo(1.10); // kept as well
        assertThat(provider.quoteRequests()).containsExactly(List.of("DAX"), List.of("EUR"));
        assertThat(listener.codes()).containsExactly(Set.of("EUR"), Set.of("DAX"));
    }

    @Test
    void withoutAPreviousCloseOfTheEuroTheCurrentRateConvertsThePreviousClose() {
        FakeProvider provider = euroAndDax("p").price("EUR", 1.10); // now without a previous close
        MarketDataService market = service(provider);

        market.refresh(List.of(DAX, EUR));

        assertThat(stored(market, "DAX").previousUsd()).isCloseTo(21_780, within(1e-9)); // 19 800 × 1.10
    }

    @Test
    void aMissingCurrencyIsAskedForOnlyOncePerRefresh() {
        // the DAX and (here) gold are both quoted in euros, but there is no euro price
        FakeProvider provider = euroAndDax("p").notSupporting("EUR")
                .price(new ProviderQuote("XAU", 3_400, null, "EUR", FakeProvider.OBSERVED, "p", Freshness.DELAYED));
        FakeProvider backup = pricingEverything("backup").failing("down");
        MarketDataService market = service(provider, backup);

        assertThat(market.refresh(List.of(DAX, XAU))).isEmpty();

        assertThat(backup.quoteRequests()).containsExactly(List.of("EUR")); // not once for each asset
    }

    @Test
    void anAssetWhoseCurrencyHasNoPriceIsDropped() {
        FakeProvider provider = euroAndDax("p").notSupporting("EUR");
        MarketDataService market = service(provider);

        assertThat(market.refresh(List.of(DAX))).isEmpty();
        assertThat(market.quote("DAX")).isEmpty();
    }

    @Test
    void sparklinesAreConvertedToDollarsAndThinnedOut() {
        List<PricePoint> inEuros = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            inEuros.add(new PricePoint(OBSERVED.minusSeconds(60L * (300 - i)).toEpochMilli(), 20_000 + i));
        }
        FakeProvider provider = euroAndDax("p")
                .price(new ProviderQuote("DAX", 20_300, 19_800.0, "EUR", OBSERVED, "p", Freshness.DELAYED, inEuros));
        MarketDataService market = service(provider);

        market.refresh(List.of(DAX, EUR));

        List<PricePoint> sparkline = stored(market, "DAX").intradayUsd();
        assertThat(sparkline).hasSizeLessThanOrEqualTo(120);
        assertThat(sparkline.getFirst()).isEqualTo(new PricePoint(inEuros.getFirst().time(), 20_000 * 1.10));
        assertThat(sparkline.getLast()).isEqualTo(new PricePoint(inEuros.getLast().time(), 20_299 * 1.10));
    }

    // ---------------------------------------------------------------- better sources win

    @Test
    void aRecentQuoteFromABetterProviderIsNotReplacedByAWorseOne() {
        FakeProvider live = new FakeProvider("live").price("EUR", 1.10);
        FakeProvider daily = new FakeProvider("daily").price("EUR", 1.05);
        MarketDataService market = service(live, daily); // a quote is stale after 15 minutes
        market.refresh(List.of(EUR));
        live.failing("timeout");

        clock.advance(Duration.ofMinutes(14));
        assertThat(market.refresh(List.of(EUR))).isEmpty();
        assertThat(stored(market, "EUR").source()).isEqualTo("live"); // a 14-minute-old live price is kept
        assertThat(daily.quoteRequests()).isEmpty();

        clock.advance(Duration.ofMinutes(1));
        market.refresh(List.of(EUR));
        assertThat(stored(market, "EUR").source()).isEqualTo("daily"); // after 15 minutes the fallback is better
        assertThat(live.quoteRequests()).hasSize(3); // the better provider is always asked first
    }

    @Test
    void theBetterProviderTakesOverAsSoonAsItWorksAgain() {
        FakeProvider live = new FakeProvider("live").price("EUR", 1.10).failing("timeout");
        FakeProvider daily = new FakeProvider("daily").price("EUR", 1.05);
        MarketDataService market = service(live, daily);
        market.refresh(List.of(EUR));
        assertThat(stored(market, "EUR").source()).isEqualTo("daily");

        live.working();
        market.refresh(List.of(EUR));

        assertThat(stored(market, "EUR").source()).isEqualTo("live");
        assertThat(daily.quoteRequests()).hasSize(1);
    }

    @Test
    void anOlderPriceFromTheSameProviderDoesNotOverwriteANewerOne() {
        // Two refreshes of the same asset (a background round and a dashboard request) can finish
        // in any order: the one that started first may deliver the older price last.
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10, OBSERVED);
        MarketDataService market = service(provider);
        market.refresh(List.of(EUR));
        RecordingListener listener = new RecordingListener();
        market.addListener(listener);

        provider.price("EUR", 1.09, OBSERVED.minusSeconds(30));
        assertThat(market.refresh(List.of(EUR))).isEmpty();

        assertThat(stored(market, "EUR").usd()).isEqualTo(1.10);
        assertThat(stored(market, "EUR").time()).isEqualTo(OBSERVED);
        assertThat(listener.updates()).isEmpty();
    }

    @Test
    void aLateFallbackDoesNotOverwriteABetterQuoteThatWasStoredMeanwhile() throws Exception {
        CountDownLatch backupAsked = new CountDownLatch(1);
        CountDownLatch backupMayAnswer = new CountDownLatch(1);
        FakeProvider best = new FakeProvider("best").price("EUR", 1.10).failing("timeout");
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09).beforeEachFetch(() -> {
            backupAsked.countDown();
            awaitQuietly(backupMayAnswer);
        });
        MarketDataService market = service(best, backup);

        // A background round: the best provider fails, so the round asks the backup, which is slow ...
        CompletableFuture<Map<String, Quote>> slowRound =
                CompletableFuture.supplyAsync(() -> market.refresh(List.of(EUR)));
        assertThat(backupAsked.await(5, SECONDS)).isTrue();
        // ... meanwhile the dashboard asks again, and now the best provider answers.
        best.working();
        market.refresh(List.of(EUR));
        backupMayAnswer.countDown();

        assertThat(slowRound.get(5, SECONDS)).isEmpty(); // the late fallback was not stored
        assertThat(stored(market, "EUR").source()).isEqualTo("best");
        assertThat(stored(market, "EUR").usd()).isEqualTo(1.10);
    }

    // ---------------------------------------------------------------- listeners

    @Test
    void listenersHearOnlyAboutPricesThatChanged() {
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10).price("GBP", 1.27);
        MarketDataService market = service(provider);
        RecordingListener listener = new RecordingListener();
        market.addListener(listener);

        market.refresh(List.of(EUR, GBP));
        market.refresh(List.of(EUR, GBP));                     // same prices, same times: nothing new
        provider.price("GBP", 1.28);
        market.refresh(List.of(EUR, GBP));                     // only the pound moved
        provider.price("EUR", 1.10, OBSERVED.plusSeconds(30));
        market.refresh(List.of(EUR, GBP));                     // the same euro price, but observed later

        assertThat(listener.codes()).containsExactly(Set.of("EUR", "GBP"), Set.of("GBP"), Set.of("EUR"));
        assertThat(listener.updates().get(1).get("GBP").usd()).isEqualTo(1.28);
    }

    @Test
    void aFailingListenerDoesNotDisturbTheOthers() {
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10);
        MarketDataService market = service(provider);
        market.addListener(changed -> {
            throw new IllegalStateException("bug in a listener");
        });
        RecordingListener listener = new RecordingListener();
        market.addListener(listener);

        market.refresh(List.of(EUR));

        assertThat(listener.codes()).containsExactly(Set.of("EUR"));
        assertThat(stored(market, "EUR").usd()).isEqualTo(1.10);
    }

    @Test
    void aRemovedListenerHearsNothing() {
        FakeProvider provider = new FakeProvider("p").price("EUR", 1.10);
        MarketDataService market = service(provider);
        RecordingListener listener = new RecordingListener();
        market.addListener(listener);
        market.removeListener(listener);

        market.refresh(List.of(EUR));

        assertThat(listener.updates()).isEmpty();
    }

    // ---------------------------------------------------------------- background refresh

    @Test
    void nothingIsFetchedWhileNobodyUsesTheApp() {
        FakeProvider provider = pricingEverything("p");
        MarketDataService market = service(provider);

        market.refreshRound();
        clock.advance(Duration.ofHours(1));
        market.refreshRound();

        assertThat(market.dueAssets()).isEmpty();
        assertThat(provider.quoteRequests()).isEmpty();
    }

    @Test
    void aRoundFetchesAtMostMaxPerRoundAssetsCurrenciesFirst() {
        RefreshSettings threePerRound = new RefreshSettings(Duration.ofSeconds(20), Duration.ofMinutes(5),
                Duration.ofSeconds(3), 3, Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(15));
        FakeProvider provider = pricingEverything("p");
        MarketDataService market = service(threePerRound, provider);
        RecordingListener dashboard = new RecordingListener();
        market.addListener(dashboard); // an open dashboard keeps the background refresh going

        assertThat(codes(market.dueAssets())).containsExactly("EUR", "GBP", "XAU");
        market.refreshRound();
        market.refreshRound(); // the rest
        market.refreshRound(); // nothing left to do

        assertThat(provider.quoteRequests()).containsExactly(List.of("EUR", "GBP", "XAU"), List.of("DAX", "BTC"));
        assertThat(dashboard.roundsFinished()).isEqualTo(2); // only rounds that had something to do
    }

    @Test
    void hotAssetsAreRefreshedOftenAndAllOthersRarely() {
        FakeProvider provider = pricingEverything("p");
        MarketDataService market = service(provider); // hot: every 20 s, all others: every 5 minutes
        market.addListener(new RecordingListener());
        market.refreshRound();        // everything, once
        market.markHot(List.of(XAU)); // the dashboard shows gold

        clock.advance(Duration.ofSeconds(19));
        assertThat(market.dueAssets()).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        assertThat(codes(market.dueAssets())).containsExactly("XAU");
        market.refreshRound();
        assertThat(provider.quoteRequests().getLast()).containsExactly("XAU");

        clock.set(NOON.plus(Duration.ofMinutes(5)));
        assertThat(codes(market.dueAssets())).containsExactly("XAU", "EUR", "GBP", "DAX", "BTC"); // hot first
    }

    @Test
    void withoutUsersOnlyHotAssetsAreRefreshedUntilTheyCoolDown() {
        FakeProvider provider = pricingEverything("p");
        MarketDataService market = service(provider); // idle after 5 minutes, hot for 10 minutes
        market.markHot(List.of(XAU));                 // this counts as using the app, too
        market.refreshRound();
        assertThat(provider.quoteRequests()).containsExactly(List.of("XAU", "EUR", "GBP", "DAX", "BTC"));

        clock.advance(Duration.ofMinutes(5)); // nobody did anything for 5 minutes
        assertThat(codes(market.dueAssets())).containsExactly("XAU");

        clock.advance(Duration.ofMinutes(5)); // and gold is no longer on screen
        assertThat(market.dueAssets()).isEmpty();

        market.touch(); // somebody is back
        assertThat(codes(market.dueAssets())).containsExactly("EUR", "GBP", "XAU", "DAX", "BTC");
    }

    @Test
    void aRoundEndsWithRefreshFinishedEvenIfEveryProviderFailed() {
        FakeProvider provider = new FakeProvider("p").failing("timeout");
        MarketDataService market = service(provider);
        RecordingListener dashboard = new RecordingListener();
        market.addListener(dashboard);

        market.refreshRound();

        assertThat(dashboard.updates()).isEmpty();
        assertThat(dashboard.roundsFinished()).isEqualTo(1); // the dashboard learns that the round is over
    }

    @Test
    void startRunsTheRoundsInTheBackground() throws InterruptedException {
        FakeProvider provider = pricingEverything("p");
        MarketDataService market = service(provider);
        CountDownLatch roundFinished = new CountDownLatch(1);
        market.addListener(new MarketListener() {
            @Override
            public void quotesUpdated(Map<String, Quote> changed) {
            }

            @Override
            public void refreshFinished() {
                roundFinished.countDown();
            }
        });

        market.start();
        market.start(); // starting twice does no harm

        assertThat(roundFinished.await(5, SECONDS)).isTrue();
        assertThat(market.missing()).isEmpty();
    }

    // ---------------------------------------------------------------- provider health

    @Test
    void aProviderThatFailedThreeTimesInARowIsSkippedForAWhile() {
        FakeProvider flaky = new FakeProvider("flaky").price("EUR", 1.10).failing("HTTP 502");
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09);
        MarketDataService market = service(flaky, backup);

        for (int i = 0; i < 3; i++) {
            market.refresh(List.of(EUR));
        }
        assertThat(flaky.quoteRequests()).hasSize(3);

        market.refresh(List.of(EUR)); // the circuit is open: a pause of 30 s
        assertThat(flaky.quoteRequests()).hasSize(3);
        assertThat(backup.quoteRequests()).hasSize(4);
        assertThat(status(market, "flaky").state()).isEqualTo(ProviderHealth.State.DOWN);

        clock.advance(Duration.ofSeconds(30)); // the next chance
        flaky.working();
        market.refresh(List.of(EUR));
        assertThat(flaky.quoteRequests()).hasSize(4);
        assertThat(stored(market, "EUR").source()).isEqualTo("flaky");
        assertThat(status(market, "flaky").state()).isEqualTo(ProviderHealth.State.DEGRADED);
    }

    @Test
    void aProviderThatAskedUsToBackOffIsSkipped() {
        Instant pauseEnds = NOON.plus(ONE_MINUTE);
        FakeProvider limited = new FakeProvider("limited").price("EUR", 1.10).coolingDownUntil(pauseEnds);
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09);
        MarketDataService market = service(limited, backup);

        market.refresh(List.of(EUR));

        assertThat(limited.quoteRequests()).isEmpty();
        assertThat(stored(market, "EUR").source()).isEqualTo("backup");
        assertThat(status(market, "limited").state()).isEqualTo(ProviderHealth.State.COOLDOWN);
        assertThat(status(market, "limited").cooldownUntil()).isEqualTo(pauseEnds);
    }

    @Test
    void aProviderThatHasNoDataForAnAssetIsNotPaused() {
        // "No data for this symbol" is no fault of the provider - it is simply asked again next time.
        FakeProvider picky = new FakeProvider("picky")
                .history("XAU", true, List.of(hour(8, 3300), hour(9, 3310)))
                .answeringNoData("No data for this asset");
        FakeProvider backup = new FakeProvider("backup").price("EUR", 1.09);
        MarketDataService market = service(picky, backup);

        for (int i = 0; i < 4; i++) {
            market.refresh(List.of(EUR));
            assertThatThrownBy(() -> market.history(XAU, USD, HistoryRange.M1))
                    .isInstanceOf(DataUnavailableException.class)
                    .hasMessageContaining("No data for this asset");
        }

        assertThat(picky.quoteRequests()).hasSize(4);
        assertThat(picky.historyRequests()).hasSize(4);
        assertThat(stored(market, "EUR").source()).isEqualTo("backup");
        assertThat(status(market, "picky").counters().errorCount()).isZero();
    }

    @Test
    void anUnknownSymbolDoesNotPauseTheProviderForAllOtherAssets() {
        // The real Yahoo provider: it answers 404 for the Euro Stoxx 50, but it knows gold.
        AssetCatalog catalog = AssetCatalog.loadDefault();
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/%5ESTOXX50E?", 404, Fixtures.read("yahoo/chart-not-found.json"))
                .on("/GC%3DF?", Fixtures.read("yahoo/chart-gc-f-1d-15m.json"));
        MarketDataService market = closeLater(new MarketDataService(catalog,
                List.of(new YahooFinanceProvider(http, clock)), TestMarket.chains("yahoo"),
                RefreshSettings.defaults(), clock));

        for (int i = 0; i < 3; i++) {
            assertThat(market.refresh(List.of(catalog.require("SX5E")))).isEmpty();
        }
        Map<String, Quote> gold = market.refresh(List.of(catalog.require("XAU")));

        assertThat(gold).containsOnlyKeys("XAU");
        assertThat(status(market, "yahoo").state()).isEqualTo(ProviderHealth.State.OK);
    }

    @Test
    void aMissingHistoryDoesNotPauseTheProviderForAllOtherCharts() {
        AssetCatalog catalog = AssetCatalog.loadDefault();
        FakeHttpFetcher http = new FakeHttpFetcher()
                .onStatus("/%5ESTOXX50E?", 404, Fixtures.read("yahoo/chart-not-found.json"))
                .on("/GC%3DF?", Fixtures.read("yahoo/chart-gc-f-1mo-60m.json"));
        MarketDataService market = closeLater(new MarketDataService(catalog,
                List.of(new YahooFinanceProvider(http, clock)), TestMarket.chains("yahoo"),
                RefreshSettings.defaults(), clock));
        Asset dollar = catalog.require("USD");

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> market.history(catalog.require("SX5E"), dollar, HistoryRange.M1))
                    .isInstanceOf(DataUnavailableException.class);
        }
        PairHistory gold = market.history(catalog.require("XAU"), dollar, HistoryRange.M1);

        assertThat(gold.sources()).containsExactly("yahoo", "fixed");
        assertThat(status(market, "yahoo").state()).isEqualTo(ProviderHealth.State.OK);
    }

    @Test
    void aMissingCurrencyHistoryIsNotCountedAgainstTheProviderOfTheIndex() {
        // The DAX history is in euros, but there is no euro history to convert it with.
        FakeProvider provider = new FakeProvider("p")
                .history(new PriceSeries("DAX", "EUR", List.of(hour(8, 20_000), hour(9, 20_400)), "p", true));
        MarketDataService market = service(provider);

        assertThatThrownBy(() -> market.history(DAX, USD, HistoryRange.D1))
                .isInstanceOf(DataUnavailableException.class)
                .hasMessageContaining("DAX")
                .hasMessageContaining("EUR");
        assertThat(status(market, "p").counters().errorCount()).isZero();
        assertThat(status(market, "p").state()).isEqualTo(ProviderHealth.State.OK);
    }

    // ---------------------------------------------------------------- history

    @Test
    void theHistoryOfAPairDividesTheTwoDollarSeries() {
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(8, 2000), hour(9, 2100), hour(10, 2700)))
                .history("EUR", true, List.of(hour(8, 1.25), hour(10, 1.5)));
        MarketDataService market = service(provider);

        PairHistory goldInEuro = market.history(XAU, EUR, HistoryRange.D1);

        // At 9:00 there is no new euro rate, so the one of 8:00 is used.
        assertThat(goldInEuro.points()).containsExactly(hour(8, 1600), hour(9, 1680), hour(10, 1800));
        assertThat(goldInEuro.base()).isEqualTo("XAU");
        assertThat(goldInEuro.quote()).isEqualTo("EUR");
        assertThat(goldInEuro.range()).isEqualTo(HistoryRange.D1);
        assertThat(goldInEuro.intraday()).isTrue();
        assertThat(goldInEuro.sources()).containsExactly("p", "p");
        assertThat(goldInEuro.high()).isEqualTo(1800);
        assertThat(goldInEuro.low()).isEqualTo(1600);
        assertThat(goldInEuro.changePercent()).isCloseTo(12.5, within(1e-9));
    }

    @Test
    void aDailyLegMakesThePairHistoryDaily() {
        Instant yesterday = MIDNIGHT.minus(Duration.ofDays(1));
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(new PricePoint(yesterday.plusSeconds(3600).toEpochMilli(), 2000),
                        hour(9, 2100)))
                .history("EUR", false, List.of(new PricePoint(yesterday.toEpochMilli(), 1.25), hour(0, 1.25)));
        MarketDataService market = service(provider);

        PairHistory goldInEuro = market.history(XAU, EUR, HistoryRange.W1);

        assertThat(goldInEuro.intraday()).isFalse();
        assertThat(goldInEuro.points()).containsExactly(new PricePoint(yesterday.toEpochMilli(), 1600), hour(0, 1680));
    }

    @Test
    void againstTheDollarTheHistoryIsTheDollarSeriesItself() {
        FakeProvider provider = new FakeProvider("p").history("XAU", true, List.of(hour(8, 2000), hour(9, 2100)));
        MarketDataService market = service(provider);

        PairHistory goldInDollars = market.history(XAU, USD, HistoryRange.D1);

        assertThat(goldInDollars.points()).containsExactly(hour(8, 2000), hour(9, 2100));
        assertThat(goldInDollars.sources()).containsExactly("p", "fixed");
        assertThat(provider.historyRequests()).containsExactly("XAU 1D"); // nothing to fetch for the dollar
    }

    @Test
    void theHistoryOfTheDollarIsTheInvertedSeries() {
        FakeProvider provider = new FakeProvider("p").history("EUR", true, List.of(hour(8, 1.25), hour(9, 2.0)));
        MarketDataService market = service(provider);

        PairHistory dollarInEuro = market.history(USD, EUR, HistoryRange.D1);

        assertThat(dollarInEuro.points()).containsExactly(hour(8, 0.8), hour(9, 0.5));
        assertThat(dollarInEuro.sources()).containsExactly("fixed", "p");
    }

    @Test
    void aHistoryInAnotherCurrencyIsConvertedToDollarsFirst() {
        FakeProvider provider = new FakeProvider("p")
                .history(new PriceSeries("DAX", "EUR", List.of(hour(8, 20_000), hour(9, 20_400)), "p", true))
                .history("EUR", true, List.of(hour(8, 1.25), hour(9, 1.5)));
        MarketDataService market = service(provider);

        assertThat(market.history(DAX, USD, HistoryRange.D1).points())
                .containsExactly(hour(8, 25_000), hour(9, 30_600));
        assertThat(market.history(DAX, EUR, HistoryRange.D1).points()) // and back in euros
                .containsExactly(hour(8, 20_000), hour(9, 20_400));
        assertThat(provider.historyRequests()).containsExactly("DAX 1D", "EUR 1D"); // the rest came from the cache
    }

    @Test
    void theChartEndsWithTheLivePriceIfItComesFromTheSameSources() {
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)))
                .history("EUR", true, List.of(hour(10, 1.25), hour(11, 1.25)))
                .price("XAU", 2250).price("EUR", 1.25); // observed at 11:59
        MarketDataService market = service(provider);
        market.refresh(List.of(XAU, EUR));

        PairHistory goldInEuro = market.history(XAU, EUR, HistoryRange.D1);

        assertThat(goldInEuro.points())
                .containsExactly(hour(10, 1600), hour(11, 1680), new PricePoint(OBSERVED.toEpochMilli(), 1800));
    }

    @Test
    void theLivePriceIsNotAddedIfItComesFromAnotherSource() {
        FakeProvider charts = new FakeProvider("charts")
                .history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)))
                .history("EUR", true, List.of(hour(10, 1.25), hour(11, 1.25)))
                .price("XAU", 2250)
                .notSupporting("EUR");
        FakeProvider quotes = new FakeProvider("quotes").price("EUR", 1.25);
        MarketDataService market = service(charts, quotes);
        market.refresh(List.of(XAU, EUR)); // the live euro price comes from "quotes"

        PairHistory goldInEuro = market.history(XAU, EUR, HistoryRange.D1);

        assertThat(goldInEuro.points()).containsExactly(hour(10, 1600), hour(11, 1680));
    }

    @Test
    void theLivePriceIsNotAddedIfItIsNotNewerThanTheChart() {
        PricePoint lastBar = new PricePoint(OBSERVED.plusSeconds(30).toEpochMilli(), 2100); // after the quote
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(11, 2000), lastBar))
                .history("EUR", true, List.of(hour(11, 1.25)))
                .price("XAU", 2250).price("EUR", 1.25); // observed at 11:59
        MarketDataService market = service(provider);
        market.refresh(List.of(XAU, EUR));

        PairHistory goldInEuro = market.history(XAU, EUR, HistoryRange.D1);

        assertThat(goldInEuro.points()).containsExactly(hour(11, 1600), new PricePoint(lastBar.time(), 1680));
    }

    @Test
    void theLivePointOfADollarPairCarriesTheTimeThePriceWasObserved() {
        // The dollar's own quote is made on the spot with the current time. That must not turn an
        // older gold price into a price of "now" - e.g. Friday's close into a price of Saturday noon.
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)))
                .price("XAU", 2250); // observed at 11:59
        MarketDataService market = service(provider);
        market.refresh(List.of(XAU));
        clock.advance(Duration.ofDays(1));

        assertThat(market.history(XAU, USD, HistoryRange.D1).points().getLast())
                .isEqualTo(new PricePoint(OBSERVED.toEpochMilli(), 2250));
        assertThat(market.history(USD, XAU, HistoryRange.D1).points().getLast())
                .isEqualTo(new PricePoint(OBSERVED.toEpochMilli(), 1 / 2250.0));
    }

    @Test
    void aDollarPairGetsNoLivePointThatIsOlderThanTheChart() {
        PricePoint lastBar = new PricePoint(OBSERVED.plusSeconds(30).toEpochMilli(), 2100); // after the quote
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(11, 2000), lastBar))
                .price("XAU", 2250); // observed at 11:59
        MarketDataService market = service(provider);
        market.refresh(List.of(XAU));

        assertThat(market.history(XAU, USD, HistoryRange.D1).points()).containsExactly(hour(11, 2000), lastBar);
    }

    @Test
    void aHistoryNeedsAtLeastTwoPoints() {
        FakeProvider provider = new FakeProvider("p").history("XAU", true, List.of(hour(11, 2000)));
        MarketDataService market = service(provider);

        assertThatThrownBy(() -> market.history(XAU, USD, HistoryRange.D1))
                .isInstanceOf(DataUnavailableException.class)
                .hasMessageContaining("Not enough history for XAU/USD");
    }

    @Test
    void theHistoryOfAnAssetInItselfIsRejected() {
        MarketDataService market = service(new FakeProvider("p"));

        assertThatThrownBy(() -> market.history(EUR, EUR, HistoryRange.D1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHistoryComesFromTheFirstProviderThatHasOne() {
        FakeProvider broken = new FakeProvider("broken")
                .history("XAU", true, List.of(hour(10, 1), hour(11, 1)))
                .failing("HTTP 500");
        FakeProvider empty = new FakeProvider("empty").history("XAU", true, List.of());
        FakeProvider good = new FakeProvider("good").history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)));
        MarketDataService market = service(broken, empty, good);

        PairHistory goldInDollars = market.history(XAU, USD, HistoryRange.D1);

        assertThat(goldInDollars.sources()).containsExactly("good", "fixed");
        assertThat(goldInDollars.points()).containsExactly(hour(10, 2000), hour(11, 2100));
        assertThat(broken.historyRequests()).containsExactly("XAU 1D");
        assertThat(empty.historyRequests()).containsExactly("XAU 1D");
        assertThat(status(market, "broken").counters().errorCount()).isEqualTo(1);
    }

    @Test
    void whenNoProviderHasAHistoryAllReasonsAreReported() {
        FakeProvider broken = new FakeProvider("broken")
                .history("XAU", true, List.of(hour(10, 1), hour(11, 1)))
                .failing("HTTP 500");
        FakeProvider empty = new FakeProvider("empty").history("XAU", true, List.of());
        MarketDataService market = service(broken, empty);

        assertThatThrownBy(() -> market.history(XAU, USD, HistoryRange.D1))
                .isInstanceOf(DataUnavailableException.class)
                .hasMessageContaining("No price history available for XAU (1D)")
                .hasMessageContaining("HTTP 500")
                .hasMessageContaining("Fake empty: empty");
    }

    @Test
    void historiesAreCachedAsLongAsTheirRangeAllows() {
        FakeProvider provider = new FakeProvider("p").history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)));
        MarketDataService market = service(provider);

        market.history(XAU, USD, HistoryRange.D1);
        clock.advance(Duration.ofSeconds(59));
        market.history(XAU, USD, HistoryRange.D1); // a 1-day chart is cached for one minute
        assertThat(provider.historyRequests()).containsExactly("XAU 1D");

        clock.advance(Duration.ofSeconds(1));
        market.history(XAU, USD, HistoryRange.D1);
        market.history(XAU, USD, HistoryRange.W1); // another range is another cache entry
        assertThat(provider.historyRequests()).containsExactly("XAU 1D", "XAU 1D", "XAU 1W");
    }

    @Test
    void aFailedHistoryIsNotCached() {
        FakeProvider provider = new FakeProvider("p")
                .history("XAU", true, List.of(hour(10, 2000), hour(11, 2100)))
                .failing("timeout");
        MarketDataService market = service(provider);
        assertThatThrownBy(() -> market.history(XAU, USD, HistoryRange.D1))
                .isInstanceOf(DataUnavailableException.class);

        provider.working();

        assertThat(market.history(XAU, USD, HistoryRange.D1).points()).hasSize(2);
    }

    /** A listener that remembers everything it is told. */
    private static final class RecordingListener implements MarketListener {

        private final List<Map<String, Quote>> updates = new CopyOnWriteArrayList<>();
        private final AtomicInteger roundsFinished = new AtomicInteger();

        @Override
        public void quotesUpdated(Map<String, Quote> changed) {
            updates.add(Map.copyOf(changed));
        }

        @Override
        public void refreshFinished() {
            roundsFinished.incrementAndGet();
        }

        List<Map<String, Quote>> updates() {
            return updates;
        }

        /** The asset codes of every update, oldest first. */
        List<Set<String>> codes() {
            return updates.stream().map(Map::keySet).toList();
        }

        int roundsFinished() {
            return roundsFinished.get();
        }
    }
}
