# CoinGecko fixtures

These files are **hand-built** from the response formats documented by CoinGecko and its
official TypeScript SDK (`@coingecko/coingecko-typescript`). They were **not recorded** from the
live API, and the numbers are plausible values, not real prices.

The tests run with the clock at 2026-12-12 12:00 UTC (UNIX time 1797076800).

| File | Stands for | Notes |
|---|---|---|
| `simple-price.json` | `GET /api/v3/simple/price?ids=bitcoin,ethereum,solana,ripple&vs_currencies=usd&include_24hr_change=true&include_last_updated_at=true` | Every field is optional: `solana` has no `usd_24h_change`, `ripple` has no `last_updated_at`. `last_updated_at` is in **seconds**. |
| `market-chart-bitcoin-1d.json` | `GET /api/v3/coins/bitcoin/market_chart?vs_currency=usd&days=1` | `[epoch milliseconds, value]` pairs. Shortened to the last six 5-minute points; a real 1-day answer has about 288. |

Error answers (HTTP 429, a refused long history) are written inline in the tests, because only
their status code matters.
