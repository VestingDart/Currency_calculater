# Frankfurter fixtures

These files are **hand-built** from the documented response formats of
[Frankfurter](https://frankfurter.dev). They were **not recorded** from the live API, and the
numbers are plausible values, not real rates.

The tests run with the clock at Saturday 2026-12-12 12:00 UTC, so the latest business day
in the files is Friday 2026-12-11. All rates are "units of the currency per 1 USD".

| File | Stands for | Notes |
|---|---|---|
| `v1-series-2026-12-02.json` | `GET /v1/2026-12-02..?base=USD&symbols=EUR,GBP,JPY` | v1 time series, used for quotes (latest and previous business day). Only business days. Has no ISK on purpose, to test the v2 fallback for an ECB currency that v1 did not deliver. |
| `v1-series-eur-1m.json` | `GET /v1/2026-11-11..2026-12-12?base=USD&symbols=EUR` | v1 time series for the 1M chart of EUR: all 23 business days. |
| `v2-rates.json` | `GET /v2/rates?base=USD&quotes=...&from=...&to=...` | v2 flat array, one row per currency and day. Shortened to the last three business days. The last two rows are incomplete on purpose (no `rate`, no `quote`): the provider must skip them. |

The v1 format is long established. The v2 format is newer and only partly verified, so the
provider also accepts the rows inside a `"rates"` or `"data"` field (tested with inline JSON).
