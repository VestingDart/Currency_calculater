# Architecture

This document explains how the Currency Calculator gets its prices and how the parts fit together.
For the HTTP interface see [API.md](API.md).

## Overview

```text
            ┌──────────────────────── browser ────────────────────────┐
            │  index.html + JavaScript modules (web/js)               │
            │  pair picker · hero price · chart · converter ·         │
            │  watchlist · markets table · data source status         │
            └───────────▲───────────────────────────▲─────────────────┘
                        │ REST (JSON)               │ live stream (Server-Sent Events)
            ┌───────────┴───────────────────────────┴─────────────────┐
            │ DashboardServer (JDK HttpServer, one virtual thread per  │
            │ request): ApiHandler · SseHub · StaticFileHandler        │
            └───────────────────────────▲─────────────────────────────┘
   command line (cli/) ─────────────────┤
            ┌───────────────────────────┴─────────────────────────────┐
            │ MarketDataService                                        │
            │  quote store (USD) · fallback chains · provider health   │
            │  background refresh · history cache · cross rates        │
            └───────────────────────────▲─────────────────────────────┘
                                        │ MarketDataProvider (SPI)
   Yahoo Finance · Frankfurter · Gold API · CoinGecko · Coinbase · Currency API · Demo
```

There is no framework: the server is the JDK's `com.sun.net.httpserver`, outgoing requests use
`java.net.http.HttpClient`, and concurrency uses virtual threads (Java 21). The only library is
Jackson for JSON.

## Assets

`src/main/resources/catalog/assets.json` lists every asset: its code (`EUR`, `XAU`, `BRENT`,
`DAX`, `BTC`), names, category, unit, mass in grams (for metals and agricultural goods), icon,
aliases for the command line and its symbol at each data source, for example

```json
{ "code": "XAU", "name": "Gold", "category": "METAL", "unit": "troy oz", "gramsPerUnit": 31.1034768,
  "sources": { "yahoo": "GC=F", "goldapi": "XAU", "coinbase": "XAU", "currencyapi": "xau" } }
```

Adding an asset usually means adding one line here; no code changes are needed if an existing data
source knows it.

## Prices in US dollars

Every price is stored as "how many US dollars is one unit of this asset worth" (`Quote.usd`).
A pair is then simply a division:

```text
XAU/EUR = usd(XAU) / usd(EUR)        e.g. 3,729.40 / 1.0786 = 3,457.63 euros per troy ounce
```

This is why any asset can be combined with any other, and why only one price per asset has to be
fetched. Prices that a source delivers in another currency (the DAX in euros, the Nikkei 225 in yen)
are converted to dollars with the current exchange rate; their previous close is converted with
the exchange rate's previous close, so the daily change stays correct.

Mass units are applied on top: 1 g of gold = price per troy ounce × 1 / 31.1034768.

## Data sources and fallback

Each source implements `MarketDataProvider`:

```java
Map<String, ProviderQuote> fetchQuotes(List<Asset> assets) throws ProviderException;
PriceSeries fetchHistory(Asset asset, HistoryRange range) throws ProviderException;
```

`ProviderChains` lists, per category, which sources to ask in which order (see the README).
`MarketDataService.refresh` groups the assets by their preferred source, so sources with batch
requests get one call for many assets, and runs the groups in parallel. Assets that a source could
not price move on to the next source of their chain. A lower-ranked source never replaces a recent
price from a better one: a daily ECB rate does not overwrite a live Yahoo price just because one
Yahoo request failed.

Every source shares `AbstractHttpProvider`:

- a token-bucket **rate limiter** per source (e.g. 2 requests per second for Yahoo, 5 per minute
  for CoinGecko without a key);
- on HTTP 429 a **back-off** that honours `Retry-After` (30 seconds, doubling up to 15 minutes);
- clear `ProviderException`s with the HTTP status, which also say whose fault a failure is
  (`isProviderFault()`): the source's own (network error, 5xx, 429, a refusal with 401 or 403, an
  answer that cannot be read) or only this request's (400 or 404 for an unknown symbol, no data
  for a range).

`ProviderHealth` adds a **circuit breaker**: after three faults of a source in a row it is paused
for 30 seconds, doubling up to 10 minutes, and then tried again. A symbol the source does not know
does not count, so one exotic asset cannot pause a source for all the others. Its state (ok,
degraded, down, cooldown, idle) is shown in the dashboard's status panel and by the `doctor`
command; when every source is down or paused, the dashboard header says "Sources offline".

## Keeping prices fresh without hammering free APIs

A single scheduler thread checks every 3 seconds which prices are due (`RefreshSettings`):

- **hot** assets - those the dashboard currently shows - every 20 seconds (`--refresh`);
- all other assets every 5 minutes, so the markets table stays complete;
- **nothing** when no dashboard has been connected for 5 minutes (idle mode);
- at most 12 assets per round, so results stream in progressively.

The dashboard tells the server which assets are on screen (`POST /api/hot`). Requests from the
command line fetch what they need on demand.

## Live updates

The browser opens one `EventSource` on `/api/stream`. `SseHub` sends a snapshot of all prices on
connect, then `quotes` events with only the prices that changed, and a `status` event about the
data sources at most every 10 seconds. A comment line every 15 seconds keeps proxies from closing
the connection. Each client has its own bounded queue and virtual thread, so a slow browser cannot
block the others. If the stream breaks, the dashboard reconnects automatically and, after repeated
failures, falls back to polling `/api/quotes`.

## Serving the dashboard

`StaticFileHandler` serves the files under `web/` from the jar. It reads each one once, keeps it in
memory with an ETag and, for text files, a gzip copy that has an ETag of its own. The page comes
with a Content-Security-Policy: scripts, styles, data and fonts only from this server, images also
as `data:` URLs. The one inline style allowed, by its hash, is the one the chart library adds for
its TradingView logo; a test checks the hash against the bundled library. With `--web-dir` the
files are read from disk on every request, and neither folders nor symbolic links that lead out of
the folder are served.

## History and charts

`history(base, quote, range)` loads the USD history of both assets (cached per asset and range,
from 1 minute for one-day charts to 6 hours for the full history) and divides them with an
**as-of join**: for every timestamp of either series it takes the latest known value of the other,
never a future one. If one side only has daily values (ECB rates), both sides are aligned per day.
Daily, weekly and monthly bars are dated by their trading day - midnight UTC of the date in the
exchange's time zone, as Yahoo starts a London-traded currency's day at 23:00 UTC in summer - so a
Friday rate always meets a Friday price, and the dashboard shows these dates in UTC.
Long series are reduced to at most 1500 points, keeping each bucket's minimum and maximum so that
spikes do not disappear. The chart ends at the current live price when it comes from the same
sources.

## Demo mode

`DemoProvider` simulates every asset with a sum of sine waves whose periods range from 10 minutes
to 8 years and whose amplitudes match each category's typical volatility. The simulation is
deterministic (same time, same price) and anchored to real prices of 12 December 2026
(`catalog/demo-prices.json`), so charts, daily changes and conversions behave realistically
without any network access.

## Testing

- Each data source is tested against response files in `src/test/resources/fixtures/`
  (`FakeHttpFetcher` replaces the network), including errors, rate limiting and odd answers.
- `MutableClock` makes time-dependent logic (caches, back-off, scheduling) testable without waiting.
- The HTTP API is tested end to end against a server on a random port with the demo provider.
