# Currency Calculator

Live exchange rates, precious metals, commodities, stock indices and crypto - in a web dashboard
and on the command line. Compare anything with anything: euro against dollar, gold against euro,
bitcoin against gold, a kilogram of silver in Swiss francs.

![The dashboard showing gold in euros: live price, chart, converter and watchlist](docs/screenshots/dashboard-dark.png)

<p>
  <img src="docs/screenshots/dashboard-light-de.png" alt="The dashboard in the light theme, in German" width="71%">
  <img src="docs/screenshots/mobile.png" alt="The dashboard on a phone" width="26%">
</p>

<sub>The screenshots show demo mode, so the prices in them are simulated.</sub>

## Features

- **Dashboard in the browser:** pick any pair, see the live price with its daily change, an
  interactive chart (1 day to all of history), a converter, a watchlist and a table of all markets.
  Updates stream in live. Light and dark theme (follows your system until you pick one),
  English and German.
- **73 assets:** 42 currencies, gold, silver, platinum, palladium and copper, oil, gas and fuels,
  wheat, corn, soybeans, coffee, cocoa and sugar, 7 stock indices and 8 cryptocurrencies.
- **Weights for physical goods:** 250 g of silver, 1 kg of gold in troy ounces of silver, 2 lb of coffee.
- **Live market data without API keys,** from several free sources with automatic fallback:
  if one source fails or is rate-limited, the next one takes over.
- **Command line** for quick answers: `convert 100 EUR to USD`, `rate XAU EUR`, `list metals`,
  an interactive calculator and a `doctor` that checks which data sources your network can reach.
- **Demo mode** with simulated prices that works offline.
- One JAR file, Java 21 or newer, no installation.

## Quick start

You need Java 21 or newer (`java -version`). Maven does not need to be installed - the project
comes with the Maven Wrapper.

```bash
./mvnw package                 # Windows: mvnw.cmd package
java -jar target/currency-calculator.jar
```

The dashboard opens at <http://localhost:8080>. If port 8080 is taken, the next free port is used.

No internet, or just curious? Start with simulated prices:

```bash
java -jar target/currency-calculator.jar --demo
```

**IntelliJ IDEA:** open the project folder; IntelliJ recognises the Maven project (`pom.xml`).
Run the class `io.github.vestingdart.currencycalculator.App`. Program arguments such as `--demo`
or `convert 100 EUR USD` go into the run configuration.

## Command line

```text
$ java -jar target/currency-calculator.jar convert 100 EUR to USD

  100 EUR = 107.86 USD

  1 EUR = 1.0786 USD  ·  1 USD = 0.9271 EUR
  Source: Yahoo Finance, live, as of 21:58
```

| Command | Example | What it does |
| --- | --- | --- |
| `serve` (default) | `java -jar currency-calculator.jar` | starts the dashboard |
| `convert` | `convert 1 oz gold in EUR`, `convert 250g XAG CHF`, `100 EUR USD` | converts an amount |
| `rate` | `rate XAU EUR`, `rate EUR/USD`, `rate bitcoin` | price, daily change, 24-hour chart |
| `list` | `list`, `list metals crypto --in CHF` | all prices of one or more categories |
| `interactive` | `interactive` | a calculator prompt: type `100 EUR to USD`, `rate BTC`, `home CHF`, ... |
| `doctor` | `doctor` | tests every data source and shows what works |

Codes and names both work: `XAU`, `gold`, `Gold`, `GOLD`; `BTC` or `bitcoin`. Typos get suggestions.
Weights: `g`, `kg`, `oz` (troy ounce, as metals are traded), `lb`, `t`. Amounts may use a comma or
a dot as decimal separator.

### Options

| Option | Meaning |
| --- | --- |
| `--demo` | simulated prices, works offline |
| `--port <n>` | dashboard port (default 8080) |
| `--host <address>` | network interface, default `127.0.0.1` (only this computer). `0.0.0.0` makes the dashboard reachable from other devices in your network. |
| `--no-browser` | do not open the browser |
| `--in <code>` | your currency for conversions and lists; by default the currency of your computer's region, otherwise EUR |
| `--refresh <seconds>` | how often prices on screen are refreshed (default 20) |
| `--disable <ids>` | skip data sources, e.g. `--disable yahoo,coinbase` |
| `--coingecko-key <key>` | optional free CoinGecko demo key (also `COINGECKO_API_KEY`) |
| `--web-dir <folder>` | serve the dashboard files from a folder, for development |
| `--no-color`, `--verbose` | plain output, debug messages |

## Where the prices come from

All sources are free and need no account. Every price is converted through the US dollar, so any
asset can be combined with any other.

| Source | Used for | How fresh |
| --- | --- | --- |
| [Yahoo Finance](https://finance.yahoo.com) | everything, and the charts | currencies and crypto: live; futures and indices: delayed by the exchange (about 10-15 minutes) |
| [Frankfurter](https://frankfurter.dev) (European Central Bank and other central banks) | currencies, charts from 1 week | daily reference rates |
| [Gold API](https://gold-api.com) | gold, silver, platinum, palladium, copper | live spot prices |
| [CoinGecko](https://www.coingecko.com) | crypto, charts up to 1 year | live |
| [Coinbase](https://www.coinbase.com) | currencies, crypto, precious metals where listed | live |
| [Currency API](https://github.com/fawazahmed0/exchange-api) | currencies, metals, crypto | daily |

Order of preference per category:

| Category | Prices | Charts |
| --- | --- | --- |
| Currencies | Yahoo, Coinbase, Frankfurter, Currency API | Yahoo, Frankfurter |
| Metals | Yahoo, Gold API, Coinbase, Currency API | Yahoo |
| Energy, agriculture, indices | Yahoo | Yahoo |
| Crypto | Yahoo, CoinGecko, Coinbase, Currency API | Yahoo, CoinGecko |

Good to know:

- Metals, energy and agricultural prices from Yahoo are **futures** (the front-month contract),
  which differ slightly from spot prices. Stock indices are shown in points of their own currency
  (DAX in euros, Nikkei 225 in yen).
- The dashboard's status panel and the command line always say which source a price came from and
  whether it is live, delayed or a daily rate.
- Free sources change now and then, and some networks block them. If the dashboard says
  **Sources offline** or prices are missing, run `java -jar target/currency-calculator.jar doctor`
  to see which sources your network can reach. The dashboard picks up again by itself as soon as
  a source answers.
- The prices are for information only and are not suitable for trading decisions.

## How it works

```text
 Browser dashboard  <--- REST + live stream (Server-Sent Events) ---  DashboardServer
                                                                           |
 Command line (convert, rate, list, ...)  --------------------------->  MarketDataService
                                                                           |  fallback chains,
                                                                           |  caching, health
            Yahoo · Frankfurter · Gold API · CoinGecko · Coinbase · Currency API · Demo
```

The server uses only the JDK (its built-in HTTP server and HTTP client, virtual threads); the one
library is Jackson for JSON. Details are in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), the HTTP
API is described in [docs/API.md](docs/API.md).

## Development

```bash
./mvnw test                                  # unit and integration tests, no network needed
java -jar target/currency-calculator.jar --demo --web-dir src/main/resources/web
```

With `--web-dir` the dashboard files are read from disk on every request, so changes to HTML, CSS
and JavaScript show up after a browser reload.

The data source tests use response files in `src/test/resources/fixtures/`, built from the
providers' documented formats.

```text
src/main/java/io/github/vestingdart/currencycalculator/
  App.java            entry point and command line options
  cli/                convert, rate, list, interactive, doctor
  server/             HTTP API, live stream, static files
  market/             MarketDataService, cross rates, history, provider health
  provider/           one package per data source, plus the demo
  catalog/, model/    assets and price types
src/main/resources/
  catalog/assets.json all assets with their symbols per data source
  web/                the dashboard (HTML, CSS, JavaScript modules)
```

## Credits

- Charts: [TradingView Lightweight Charts™](https://www.tradingview.com/lightweight-charts/)
  (Apache License 2.0), Copyright TradingView, Inc.
- Flags: [flag-icons](https://github.com/lipis/flag-icons) (MIT).
  Crypto icons: [cryptocurrency-icons](https://github.com/spothq/cryptocurrency-icons) (CC0).
- JSON: [Jackson](https://github.com/FasterXML/jackson) (Apache License 2.0).
- Market data belongs to the providers listed above; please respect their terms of use.

Want to contribute? Pull requests are welcome! 😃
