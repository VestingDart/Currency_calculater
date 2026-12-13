# Coinbase fixtures

These files are **hand-built** from the documented response format of the public Coinbase
endpoint `GET https://api.coinbase.com/v2/exchange-rates?currency=USD`. They were **not recorded**
from the live API, and the numbers are plausible values, not real rates.

| File | Notes |
|---|---|
| `exchange-rates-usd.json` | Shortened: the real answer lists a few hundred fiat and crypto codes. The values are **strings** meaning "units per 1 USD". |

Whether Coinbase lists the precious metals is not verified. This file contains gold (`XAU`) and
silver (`XAG`) but **not** platinum (`XPT`) and palladium (`XPD`), so the tests cover both cases:
a listed metal is priced, a missing one is skipped.

Small variants (wrong base currency, invalid JSON, unusable values) are written inline in the tests.
