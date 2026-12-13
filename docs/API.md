# HTTP API

The dashboard is a plain web page that talks to the Java backend through this small JSON API.
You can use the API from your own scripts, too - e.g. `curl "http://localhost:8080/api/convert?amount=100&from=EUR&to=USD"`.

Conventions:

* All responses are JSON (UTF-8). Times are **epoch milliseconds** (UTC).
* Asset codes are case-insensitive and also accept aliases (`gold` → `XAU`, `bitcoin` → `BTC`).
* Every price is internally a **USD price**. The price of `A` in `B` is `usd(A) / usd(B)`.
* Errors use HTTP 4xx/5xx with a body like `{"error": "Unknown asset 'FOO'. ..."}`.

---

## `GET /api/meta`

Static information: assets, categories, data providers, mass units. Load it once on start-up.

```json
{
  "app": { "name": "Currency Calculator", "version": "1.0.0", "mode": "live" },
  "categories": [
    { "id": "FIAT", "label": "Currencies" },
    { "id": "METAL", "label": "Metals" },
    { "id": "ENERGY", "label": "Energy" },
    { "id": "AGRICULTURE", "label": "Agriculture" },
    { "id": "INDEX", "label": "Stock indices" },
    { "id": "CRYPTO", "label": "Crypto" }
  ],
  "assets": [
    { "code": "EUR", "name": "Euro", "names": {}, "category": "FIAT", "unit": null, "gramsPerUnit": null,
      "symbol": "€", "icon": "flag:eu", "aliases": ["EURO"], "priceCurrency": "USD",
      "sources": ["yahoo", "coinbase", "frankfurter", "currencyapi"] },
    { "code": "XAU", "name": "Gold", "names": { "de": "Gold" }, "category": "METAL", "unit": "troy oz",
      "gramsPerUnit": 31.1034768, "symbol": null, "icon": "metal:au", "aliases": ["GOLD"], "priceCurrency": "USD",
      "sources": ["yahoo", "goldapi", "coinbase", "currencyapi"] },
    { "code": "DAX", "name": "DAX 40", "names": {}, "category": "INDEX", "unit": "pt", "gramsPerUnit": null,
      "symbol": null, "icon": "flag:de", "aliases": [], "priceCurrency": "EUR", "sources": ["yahoo"] }
  ],
  "providers": [
    { "id": "yahoo", "name": "Yahoo Finance", "website": "https://finance.yahoo.com" }
  ],
  "massUnits": [
    { "id": "oz", "label": "troy oz", "grams": 31.1034768 },
    { "id": "g",  "label": "g",       "grams": 1 },
    { "id": "kg", "label": "kg",      "grams": 1000 },
    { "id": "lb", "label": "lb",      "grams": 453.59237 },
    { "id": "t",  "label": "t",       "grams": 1000000 }
  ],
  "defaults": { "base": "XAU", "quote": "EUR", "home": "EUR", "range": "1M",
                "watchlist": ["EUR/USD", "XAU/EUR", "BTC/EUR", "XAG/EUR", "BRENT/USD", "USD/JPY"] }
}
```

* `mode` is `"live"` or `"demo"`. In demo mode **all prices are simulated** - the dashboard shows a banner.
* `icon` is `flag:<iso-country>` (flag-icons), `crypto:<symbol>`, `metal:<au|ag|pt|pd|cu>`,
  `energy:<oil|gas|fuel>` or `agri:<wheat|corn|soy|coffee|cocoa|sugar>`.
* `gramsPerUnit` is set for assets that are a mass (metals, coffee, cocoa, sugar). Such amounts can be entered in any of the `massUnits`.
* `priceCurrency` is the currency an asset is normally quoted in: the exchange's currency for stock
  indices (DAX in EUR, Nikkei 225 in JPY), `USD` for everything else. Use it as the default quote
  of an index - its points converted into another currency are correct but unfamiliar.
* `sources` lists the providers asked for the asset's price, best first: its fallback chain without the
  providers that do not know it. In demo mode it is `["demo"]`. USD has none: every price is measured in it.
* `defaults.home` is the currency of the server computer's region (EUR in Germany, CHF in
  Switzerland, ...; `--in` overrides it). `defaults.quote` and the watchlist pairs use it.

## `GET /api/quotes`

Current USD price of every asset.

```json
{
  "time": 1765580000000,
  "quotes": {
    "USD": { "usd": 1.0, "prev": 1.0, "changePct": 0.0, "time": 1765580000000, "source": "fixed",
             "freshness": "LIVE", "updated": 1765580000000, "spark": [] },
    "EUR": { "usd": 1.0786, "prev": 1.0802, "changePct": -0.148, "time": 1765579800000, "source": "yahoo",
             "freshness": "LIVE", "updated": 1765579990000, "spark": [1.0801, 1.0799, 1.0790, 1.0786] }
  },
  "missing": ["NGN"]
}
```

* `usd` - price of one unit of the asset in USD. `prev` - previous close in USD, or `null` if unknown.
* `changePct` - change against `prev` in percent, or `null`.
* `freshness` - `LIVE` (real-time-ish), `DELAYED` (exchange delay, ~10-20 min), `DAILY` (daily reference rate), `SIMULATED` (demo).
* `spark` - up to ~100 intraday USD values (oldest first) for small sparklines, rounded to 6
  significant digits; may be empty. `usd` and `prev` are not rounded.
* `missing` - assets that currently have no price from any source.

## `GET /api/rate?base=XAU&quote=EUR`

```json
{ "base": "XAU", "quote": "EUR", "rate": 3451.23, "previous": 3440.02, "changePct": 0.326,
  "time": 1765579800000, "freshness": "DELAYED", "sources": ["yahoo", "yahoo"] }
```

`rate` = how many `quote` you get for 1 `base`. `freshness` is the worse of both legs.

## `GET /api/convert?amount=2.5&from=XAU&to=EUR&fromUnit=g`

`fromUnit` / `toUnit` are optional mass units (`oz`, `g`, `kg`, `lb`, `t`) for assets with `gramsPerUnit`.

```json
{ "amount": 2.5, "from": "XAU", "fromUnit": "g", "to": "EUR", "toUnit": null,
  "result": 277.41, "rate": 110.96, "time": 1765579800000, "freshness": "DELAYED" }
```

`rate` is the price of **one** `fromUnit` of `from` in `toUnit` of `to`.

## `GET /api/history?base=XAU&quote=EUR&range=1M`

`range` is one of `1D`, `1W`, `1M`, `3M`, `1Y`, `5Y`, `MAX`.

```json
{ "base": "XAU", "quote": "EUR", "range": "1M", "intraday": true,
  "points": [[1762990000000, 3401.2], [1762993600000, 3403.9]],
  "sources": ["yahoo", "yahoo"],
  "first": 3401.2, "last": 3451.23, "high": 3470.0, "low": 3390.5, "changePct": 1.47 }
```

* `points` - `[timeMs, value]` pairs, oldest first.
* HTTP 503 with `{"error": ...}` if no source has a history for one of the assets.

## `GET /api/stream?hot=XAU,EUR` (Server-Sent Events)

Live updates. The browser's `EventSource` reconnects automatically.

| event      | data                                                                 |
|------------|----------------------------------------------------------------------|
| `snapshot` | same as `GET /api/quotes` - sent once right after connecting          |
| `quotes`   | `{ "time": ..., "quotes": { ...only assets whose price changed... } }` |
| `status`   | same as `GET /api/status` - sent on connect, then after refresh rounds that fetched something, at most every 10 s |

A comment line (`: ping`) is sent every 15 seconds to keep the connection open.
`hot` (optional) lists assets the page currently shows; they are refreshed more often.

## `POST /api/hot`

Body: `{"assets": ["XAU", "EUR", "BTC"]}` → `204 No Content`.
Marks assets as "hot" (refreshed every ~20 s instead of every few minutes) for the next 10 minutes.
The dashboard calls this whenever the selected pair or the watchlist changes.

## `GET /api/status`

```json
{
  "mode": "live", "version": "1.0.0", "started": 1765570000000, "now": 1765580000000,
  "refresh": { "hotSeconds": 20, "coldSeconds": 300 },
  "providers": [
    { "id": "yahoo", "name": "Yahoo Finance", "website": "https://finance.yahoo.com",
      "state": "ok", "lastSuccess": 1765579990000, "lastError": null, "lastErrorAt": null,
      "successCount": 120, "errorCount": 2, "cooldownUntil": null }
  ],
  "assets": { "total": 73, "priced": 72, "missing": ["NGN"] }
}
```

`state` is one of `ok`, `degraded` (recent errors but also successes), `down` (only errors recently),
`cooldown` (paused after HTTP 429) or `idle` (not used yet).
