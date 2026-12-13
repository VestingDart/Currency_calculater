# Yahoo Finance test fixtures

**These files are hand-built, not recorded.** The tests never use the network, so the files were
constructed from the documented response format of Yahoo's unofficial chart endpoint
`GET https://query2.finance.yahoo.com/v8/finance/chart/{symbol}?range=...&interval=...`
(as used by the `yahoo-finance2` npm library, v4.0.6, and described in 2026 community reports).
All prices and timestamps are plausible example values, not real market data.

To keep the files readable, the bar arrays (`timestamp` and `indicators.quote[0].*`) contain only
the last few bars instead of a whole day, month or year. The quote fixtures show Friday
2026-12-11, the last trading day before the test clock (Saturday 2026-12-12, 12:00 UTC) - except
Bitcoin, which trades on weekends, too.

| File                             | Stands for                                | Used to test                                    |
|----------------------------------|-------------------------------------------|-------------------------------------------------|
| `chart-gc-f-1d-15m.json`         | gold futures `GC=F`, quote request        | delayed futures quote, bars without trades      |
| `chart-eurusd-1d-15m.json`       | `EURUSD=X`, quote request                 | live FX quote that already is USD per EUR       |
| `chart-usdjpy-1d-15m.json`       | `USDJPY=X`, quote request                 | "yen per dollar" pair that must be inverted     |
| `chart-zw-f-1d-15m.json`         | wheat futures `ZW=F`, quote request       | prices in US cents (currency `"USX"`)           |
| `chart-gdaxi-1d-15m.json`        | DAX `^GDAXI`, quote request               | index in EUR, URL-encoded symbol                |
| `chart-btc-usd-1d-15m.json`      | `BTC-USD`, quote request                  | crypto, optional `regularMarketChangePercent`   |
| `chart-stoxx50e-1d-no-bars.json` | Euro Stoxx 50 `^STOXX50E`, 1 day          | a chart without bars (no `timestamp`)           |
| `chart-not-found.json`           | an unknown symbol                         | Yahoo's error answer (usually with HTTP 404)    |
| `chart-gc-f-1mo-60m.json`        | gold futures, 1 month of hourly bars      | history `1M`                                    |
| `chart-gc-f-1y-1d.json`          | gold futures, 1 year of daily bars        | history `1Y` (daily charts have `adjclose`)     |
| `chart-usdjpy-3mo-1d.json`       | `USDJPY=X`, 3 months of daily bars        | inverted history `3M`                           |
