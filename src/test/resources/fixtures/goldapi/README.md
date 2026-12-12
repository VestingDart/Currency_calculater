# gold-api.com test fixtures

**These files are hand-built, not recorded.** They follow the response format of
`GET https://api.gold-api.com/price/{symbol}` as far as it is known:

```json
{"currency":"USD","currencySymbol":"$","exchangeRate":1,"name":"Gold","price":3741.85,"symbol":"XAU","updatedAt":"2026-12-12T11:59:41Z","updatedAtReadable":"a few seconds ago"}
```

This format could **not be verified** against the live API (the host was not reachable while the
provider was written, and the tests never use the network). That is why `GoldApiProvider` parses
it tolerantly. The prices are example values, not real market data.

| File                          | Variant                                           |
|-------------------------------|---------------------------------------------------|
| `price-xau.json`              | the format above (gold)                           |
| `price-xag-string.json`       | `price` sent as a numeric string (silver)         |
| `price-xpt-no-updated-at.json`| no `updatedAt` (platinum)                         |
| `price-xpd-no-price.json`     | no `price` at all (palladium) - must be skipped   |
