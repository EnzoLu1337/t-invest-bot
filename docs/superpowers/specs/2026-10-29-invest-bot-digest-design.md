# Invest Bot — Stage 1: Evening Digest & Telegram Assistant — Design

Date: 2026-10-29
Revision: 2 (critical review of revision 1)
Status: revision 2 written, pending user review

## 0. Revision 2 summary

Revision 1 described data collection well but not decision making. Revision 2 keeps the
architecture (modular monolith, Kotlin, Spring Boot, PostgreSQL, Spring AI, T-Invest API,
MOEX ISS, OmniRoute, Telegram) and changes:

- The pipeline has six explicit logical stages (§8). The investment decision is a validated
  structured object (§9) and the Telegram text is rendered from it.
- Every number and statement has provenance (§6): observed fact, derived metric, web claim or
  model estimate. Web claims are verified by code against the source text. The model cannot
  put raw numbers into the digest; it references fact ids that code renders (§8.6).
- Validation errors block the affected recommendation or the whole decision step, not just
  logged (§8.5).
- Research is event-driven with deterministic triggers and hard caps (§8.3), replacing
  "3 fixed searches".
- Theses and recommendations have a lifecycle and the data needed to evaluate them later
  (§10). A new `thesis` table; `digest` becomes `digest_run`.
- `policy.yaml` is split into strategic / limits (soft + hard) / tactical rules. Limits are
  checked on the pro-forma portfolio after all proposed trades, with lots and commissions
  (§11).
- LLM usage revised (§12): no per-message classifier; web search through OmniRoute
  `/v1/search` + page fetch instead of a search model; one decision call per run.
- Stack versions corrected: Spring AI 2.0.x requires Spring Boot 4.x (§4).
- Instrument data for limits (issuer group, tags, ratings, structured flag, fund underlying) is
  collected automatically (§7.5); no manual instrument file.
- Ideas outside the portfolio: weekly need-driven screening of a defined universe, watchlist,
  capped research (§8.8).

## 1. Goal and quality criterion

A personal system that analyses the Russian market and the user's live portfolio and issues
well-founded, actionable recommendations consistent with the user's investment policy.

**Quality criterion: how well-founded the investment decisions are.** Not the amount of data
collected, number of models used, or lines of code.

The system must:

- use verifiable, timestamped data and say explicitly what is unknown;
- account for policy, risk, concentration and available cash;
- remember previous theses and recommendations and why they were made;
- revise a recommendation only when there is a new reason, and say what it is;
- analyse instead of retelling news;
- keep enough history to objectively evaluate its own recommendations later.

Reference format: the user's current ChatGPT digest (main takeaway, what changed and why,
portfolio actions, plan with a budget table, conditions that change the view).

## 2. Roadmap context

| Stage | Content |
|---|---|
| **1 (this spec)** | Evening digest + Telegram Q&A, read-only token, recommendation tracking |
| 2 | Shadow portfolio: a T-API sandbox account executes the bot's official recommendations; recommendation-quality evaluation reports |
| 3 | Autonomous sandbox portfolio with a hard `risk` module |
| 4 | Separate real account: confirm-each-trade, then autonomy |

Stage 1 stores what stages 2–3 need (§10.4) but implements no trading and no evaluation
reports.

## 3. Non-goals (stage 1)

- No order placement, no sandbox trading, no backtesting.
- No recommendation-quality reports (data is stored, reports are stage 2).
- No intraday alerts; recommendation triggers are checked once per trading day.
- No web dashboard, no morning digest.
- No database backups inside the project (the home server has automated backups).
- No empirical correlation matrix (factor tags cover correlated risk in stage 1, §7.4).
- No paid data feeds (ratings, fundamentals): only T-API, MOEX ISS, CBR and verified web sources.

## 4. Technology stack

- Kotlin ≥ 2.2, JVM toolchain from the `buildSrc` convention, Gradle multi-module, version catalog.
- **Spring Boot 4.x** (Spring AI 2.0.x does not support Boot 3.x).
- **Spring AI 2.0.x**: OpenAI-compatible `ChatClient` per tier, `.responseEntity()` for
  entity + usage, `StructuredOutputValidationAdvisor` for schema validation with retry,
  `@Tool`, JDBC chat memory.
- PostgreSQL 17, Spring Data JPA, Liquibase (YAML master changelog, formatted-SQL changesets).
- T-Invest Java SDK `ru.tinkoff.piapi:java-sdk-core` (1.40 at review time; requires Java 11+).
- Spring `RestClient` + `@HttpExchange` for MOEX ISS, CBR, OmniRoute `/v1/search` and budget API.
- jsoup for extracting text from fetched source pages.
- Telegram Bot API via a maintained Spring Boot starter (chosen at planning), long polling.
- Tests: JUnit 5, Kotest assertions, WireMock, Testcontainers.

## 5. Module structure

The template `utils` module is removed.

```
invest/
├── domain          pure Kotlin: value types (Money, Ratio, Pp, Price, BondPrice), Instrument,
│                   Position, Operation, PortfolioSnapshot, Fact/Claim, Thesis, Recommendation,
│                   DecisionSet; ports: BrokerPort, MarketDataPort, SearchPort, LlmPort,
│                   repository ports
├── analytics       pure Kotlin: portfolio metrics, returns (XIRR, TWR), bond math, pro-forma
│                   engine, policy checks, event detection, screening,
│                   FactSheet building
├── broker-tinvest  T-Invest SDK adapter → BrokerPort (read-only)
├── market-data     MOEX ISS + CBR adapters → MarketDataPort
├── llm             OmniRoute adapter: Spring AI ChatClients per tier → LlmPort; /v1/search and
│                   page fetcher → SearchPort; budget API; cost-header capture
├── storage         JPA entities, repository adapters, Liquibase changelogs
├── digest          pipeline orchestration, claim verification, decision validation, rendering
├── assistant       Telegram Q&A agent with read-only tools
├── telegram        bot, chat_id whitelist, commands, HTML rendering & message splitting
└── app             @SpringBootApplication, scheduling, configuration, Docker
```

Dependency rules (acyclic):

- `domain` → nothing. `analytics` → `domain`.
- Adapters (`broker-tinvest`, `market-data`, `llm`, `storage`) → `domain`.
- `digest` → `domain`, `analytics` (ports only, no adapters).
- `assistant` → `domain`, `analytics`, `digest` (reuses research and fact rendering).
- `telegram` → `domain`, `digest`, `assistant`.
- `app` → everything (wiring only).

Deterministic logic (metrics, pro-forma, policy checks, event detection) lives in `analytics`
and is unit-tested without Spring. Orchestration and validation of LLM output live in `digest`.

## 6. Data provenance model

### 6.1 Kinds of information

| Kind | Origin | Example | May support BUY/SELL |
|---|---|---|---|
| `OBSERVED` | API data (T-API, MOEX ISS, CBR) | SBER close 293.40 RUB | yes, if fresh |
| `DERIVED` | computed by `analytics` from facts | bank share of portfolio 17.5 % | yes, if all inputs are fresh |
| `CLAIM` | web source, extracted and verified by code | "Sber 9M net income 1.530 trn RUB" | only `CONFIRMED` or `REPORTED` |
| `ESTIMATE` | model judgement: assumption, forecast, scenario | "support at 2500" | never alone; rendered as "оценка" |

### 6.2 Fact record

Every `OBSERVED` and `DERIVED` fact in a run has:
`id` (short, run-local, e.g. `F12`), `key` (e.g. `price.close:SBER`), `value`, `unit`
(`RUB`, `USD`, `PCT`, `PP`, `PCT_OF_NOMINAL`, `POINTS`, `SHARES`, `YEARS`, …),
`instrumentUid` (if applicable), `source` (`TINVEST`, `MOEX_ISS`, `CBR`, `CALC`),
`asOf` (time the value refers to), `fetchedAt`, `priceBasis` (for prices:
`MAIN_SESSION_CLOSE` / `LAST_TRADE` / `BID` / `ASK`), and for `DERIVED`: `formula` id and
`inputs` (fact ids).

### 6.3 Claim record

`id` (`C7`), `topic`, `statement`, `valueText` (exact substring of the quote, optional),
parsed `value` + `unit` (optional), `instrumentUid` (optional), `metricKey`
(issuer + metric + period, e.g. `SBER:net_income:9M2026`, optional), `quote` (verbatim,
≤ 300 chars), `url`, `publisher`, `sourceTier`, `publishedAt`, `eventDate`, `fetchedAt`,
`verification`, `freshness`.

Verification (by code, §8.3):

| Status | Rule |
|---|---|
| `CONFIRMED` | quote found in fetched page text of a `PRIMARY` source, or of ≥ 2 independent `REPUTABLE` sources |
| `REPORTED` | quote found in fetched page text of one `REPUTABLE` source |
| `UNVERIFIED` | `OTHER` source, snippet-only, page not fetchable, or quote not found in the page |
| `CONTESTED` | another claim with the same `metricKey` and a different value |

Source tiers are configured by domain: `PRIMARY` (cbr.ru, minfin.gov.ru, moex.com,
rosstat.gov.ru, e-disclosure.ru, rating agencies acra-ratings.ru, raexpert.ru, nkr-rating.ru,
ra-national.ru), `REPUTABLE`
(e.g. interfax.ru, rbc.ru, vedomosti.ru, kommersant.ru, finmarket.ru), `OTHER` (everything else).

Freshness: `publishedAt` and `eventDate` are kept separately. A claim can be a "what changed"
item only if its `eventDate` (or `publishedAt` when no event date) is within the change window
(default 3 days). Older claims are `BACKGROUND`. A claim with no date is `UNDATED`, background
only. A republished old event (old `eventDate`, new `publishedAt`) is background.

### 6.4 Correctness rules enforced by types

- `Money(BigDecimal, Currency)`; arithmetic across currencies is a compile/runtime error;
  conversion only through an explicit `FxRate` fact. No `Double` anywhere in money paths.
- `Ratio` (fraction, 0.175) and `Pp` (percentage points) are distinct types; a change of a
  percentage-valued metric (yields, rates, shares) is always `Pp`. The renderer prints
  `17,5%` and `+0,3 п.п.` from the type, the model never chooses the unit.
- Bond prices are `BondPrice` in percent of current nominal; cash value =
  `price% × nominal + accrued interest`, per bond.
- Rounding happens only at rendering (HALF_EVEN). Times are `Instant`, rendered in
  `Europe/Moscow`.

### 6.5 Freshness and price basis

- Valuation of the portfolio: T-API last prices at run time (may include evening-session
  trades), shown with their time.
- Returns, index comparisons, triggers: main-session close of the current trading day
  (T-API close prices if they are confirmed to be the main session close, otherwise MOEX ISS
  history; to verify, §19).
- A share/ETF price older than the current trading day's main session is `STALE`. For bonds a
  last trade up to 5 trading days old is accepted and flagged; older → `STALE`.
- A `STALE` price blocks BUY/SELL decisions on that instrument (§8.5).

## 7. Metric catalogue

Tiers: **M** — mandatory every run; **A** — computed when data is available, otherwise the
fact is absent and marked "нет данных"; **E** — researched only when an event triggers it (§8.3).
Values not available from a confirmed source are never estimated by code or model.

### 7.1 Market and macro

| Metric | Tier | Source |
|---|---|---|
| IMOEX, MCFTR (total return), RGBI, RGBITR: close, day change | M | MOEX ISS history |
| Sector indices (MOEXFN, MOEXOG, MOEXCH, MOEXEU, MOEXMM, MOEXCN, MOEXTL, MOEXIT, MOEXRE) | A | MOEX ISS |
| Market breadth (advancers/decliners) and traded value over TQBR | A | MOEX ISS, computed |
| Key rate, USD/RUB, CNY/RUB (CBR official) | M | CBR |
| CNY/RUB exchange rate | A | MOEX ISS `CNYRUB_TOM` |
| OFZ zero-coupon curve (G-curve) at 1/3/5/10 years, change | M | MOEX ISS `zcyc` |
| Brent, gold, natural gas (front-month BR, GD, NG futures) | A | MOEX ISS FORTS |
| Inflation (weekly/monthly), inflation expectations, CBR forecast | E | claims (no confirmed API) |
| Minfin OFZ auction results | E | claims (Minfin, MOEX) |
| Budget, sanctions, geopolitics | E | claims (daily macro scan) |

### 7.2 Shares and funds

| Metric | Tier | Source |
|---|---|---|
| Price, day change, 20-day volatility, drawdown from 20/250-day high | M | T-API candles, computed |
| Average daily traded value (20 days) | A | MOEX ISS / T-API candles |
| Fundamentals: multiples, profitability, debt, FCF, dividend yield | A | T-API `GetAssetFundamentals` (field list to verify) |
| Report calendar | A | T-API `GetAssetReports` |
| Consensus / analyst forecasts | A | T-API `GetConsensusForecasts`, `GetForecastBy` (shown as `ESTIMATE` from third parties) |
| Dividends: declared amount, record date | A | T-API `GetDividends`, MOEX ISS dividends |
| Financial results, guidance, corporate events, dividend decisions | E | claims |

"Already priced in" is not a metric. The model may argue it only from observed price move vs
the event, as an `ESTIMATE`.

### 7.3 Bonds

| Metric | Tier | Source |
|---|---|---|
| Clean price, accrued interest, nominal, coupons, amortizations, offers | M | T-API bond data, `GetBondCoupons`, `GetAccruedInterests`, `GetBondEvents`; MOEX ISS `bondization` |
| YTM (to maturity or to the nearest offer), Macaulay and modified duration | M (fixed coupon) | computed from cash flows and price; cross-checked with MOEX ISS YIELD/DURATION if available |
| Floaters | M | YTM not computed; flagged `FLOATER`, duration ≈ time to next reset |
| Spread to G-curve at equal duration | A | computed |
| Flags: floating, amortizing, perpetual, subordinated, structured/securitized, default | M | T-API flags + MOEX ISS `BOND_TYPE`, `BOND_SUBTYPE`, `HASDEFAULT`, `HASTECHNICALDEFAULT` |
| Credit rating | A | instrument profile (§7.5), from rating agencies' sites |
| Issuer credit news | E | claims |

### 7.4 Portfolio

| Metric | Tier | Source |
|---|---|---|
| Value, cash, allocation by asset class / sector / issuer / currency | M | computed |
| Factor exposure by tags (e.g. `banks`, `oil_exporters`, `rate_sensitive`) | M | profile tags (§7.5), computed |
| Unrealized P&L (per position, vs average price) | M | T-API portfolio |
| Realized P&L, received coupons and dividends, taxes, commissions | M | operations |
| Money-weighted return (XIRR) since inception, with deposits/withdrawals | M | operations |
| Time-weighted return since the first bot snapshot; vs MCFTR and policy benchmark | A | daily snapshots + MOEX ISS |
| Drawdown from peak (TWR series) | A | snapshots |
| Rate sensitivity: value change for +1 p.p. on bonds (−D_mod × value) | M | computed |
| FX exposure | M | instrument currency + fund underlying currency from the profile (§7.5) |
| Coupons, dividends, maturities, offers in the next 14 days | M | computed |
| Cash opportunity cost (key rate as proxy, labelled as proxy) | M | computed |
| Policy deviations | M | computed (§11) |

Policy benchmark = target weights × (MCFTR for shares and funds, RGBITR for bonds, key-rate
accrual for cash). It is labelled as a simplified benchmark.

### 7.5 Instrument profile (automatic)

Instrument data the limits depend on is collected automatically; the user does not maintain it.
Stored in `instrument.profile` (jsonb); every field has `value`, `source`, `verification`, `asOf`.
Refreshed weekly for held, watched and shortlisted instruments, and on demand when a decision
needs a missing field.

| Field | Source | If unavailable |
|---|---|---|
| Issuer group | MOEX ISS `EMITTER_ID` (verified: SBER and SBERP share one id) | instrument is its own issuer; `WARN` |
| Sector | T-API instrument `sector` | `unknown` sector bucket |
| Factor tags | built-in mapping sector → tags (resource file shipped with the code, not edited by the user) + rules: bonds, banks and real estate are `rate_sensitive`; exporters by sector | no tags |
| Bond type, structured, default | T-API flags + MOEX ISS `BOND_TYPE`, `BOND_SUBTYPE`, `HASDEFAULT`, `HASTECHNICALDEFAULT` | treated as structured → no new BUY |
| Qualified-investor only | MOEX ISS `ISQUALIFIEDINVESTORS`, T-API flag | excluded from ideas |
| Credit rating (corporate bonds) | research restricted to rating-agency domains; accepted only if `CONFIRMED` on the agency's own page; value, agency and date stored; the latest rating among agencies is used | unknown → no new BUY; a held bond is flagged |
| Fund underlying asset and currency | T-API fund data (fields to verify, §19), otherwise a claim from the fund manager's page | FX exposure "не определена"; no block |

Ratings are refreshed every 90 days, and immediately when a credit-related claim about the issuer
appears (downgrade, technical default). A rating change produces a `RATING_CHANGE` trigger for
held and watched bonds. An optional `instrument-overrides.yaml` can correct a wrong value; it is
never required and empty by default.

## 8. Digest pipeline

Six logical stages. They are not separate modules and not separate LLM calls.

Trigger: `@Scheduled` at 19:15 `Europe/Moscow` (configurable). The run happens only if T-API
`TradingSchedules` reports a trading day for MOEX on a weekday; weekend sessions are skipped
(configurable). `/digest` runs it on demand (§13.4).

### 8.1 Collect & normalize (code)

1. In parallel: T-API (accounts, portfolio, positions, operations since cursor, instruments,
   last and close prices, candles, bond data, dividends, fundamentals, reports calendar),
   MOEX ISS (indices, curve, futures, breadth, bond market data), CBR (key rate, FX).
2. Normalize into domain types with units, `asOf`, `priceBasis`; resolve every position by
   `instrument_uid`.
3. Consistency checks: positions value + cash ≈ portfolio total (tolerance 0.5 %); currency of
   every position known; every held instrument resolved. Failures here are `CRITICAL` (§8.5).
4. **Persist the portfolio snapshot and operations immediately**, before any LLM call, so TWR
   and history do not depend on the LLM part succeeding.

Source criticality: `CRITICAL` — T-API portfolio, positions, prices of held instruments;
`IMPORTANT` — MOEX ISS indices and curve, CBR; `OPTIONAL` — breadth, sector indices, futures,
fundamentals, reports calendar. Missing `IMPORTANT`/`OPTIONAL` data → affected facts absent,
the digest continues.

### 8.2 Deterministic analytics (code)

`analytics` computes §7 metrics, checks policy (§11) on the current portfolio, updates the
state of active recommendations (§10.2: triggered, executed by the user, expired, invalidated)
and builds the **FactSheet**: facts with ids, a compact positions table, policy deviations and
recommendation state changes.

### 8.3 Event detection & research

**Detection (code).** Triggers, each with a priority score = trigger weight × position weight
factor (held > watched > universe):

| Trigger | Rule (defaults, configurable) |
|---|---|
| `PRICE_MOVE` | \|day return\| > max(2 × σ20, 3 %) for shares/funds; > 1 % for bonds |
| `REPORT_DUE` | report date within [−1; +3] trading days |
| `DIVIDEND_CHANGE` | new or changed dividend record vs the stored one |
| `FUNDAMENTALS_CHANGE` | material change in fundamentals vs the last stored values (weekly refresh) |
| `BOND_EVENT` | coupon reset, offer, call, amortization or maturity within 14 days |
| `REC_NEAR_TRIGGER` | price within 2 % of an entry range or an invalidation level |
| `REC_TRIGGERED` / `REC_INVALIDATED` / `REC_EXPIRING` | from §8.2 |
| `THESIS_REVIEW_DUE` | thesis `review_by` reached |
| `ROTATION` | held instrument not researched for 10 trading days |
| `MACRO_CALENDAR` | CBR meeting day, Wednesday CPI release, Wednesday OFZ auctions (calendar in config) |
| `MACRO_MOVE` | key rate change; USD/RUB > 2 %; Brent > 4 %; RGBI > 1 %; IMOEX > 2 % |
| `POLICY_BREACH` / `DRAWDOWN` | from policy checks |
| `RATING_CHANGE` | rating of a held or watched bond changed (§7.5) |
| `CANDIDATE` | watchlist candidate not yet researched (§8.8) |
| `MACRO_SCAN` | always: one query on sanctions, geopolitics, budget, market-wide news |

**Research plan (code).** Take triggers by score within caps: `max-queries-per-run` (10, of
them ≤ 2 for candidates), `max-pages-per-run` (30), `max-extraction-calls-per-run` (10);
profile research (ratings, fund data) has its own cap of 10 queries per week; a deep dive (2 queries) only for
the top 2 triggers. Each trigger maps to a query template (e.g. `REPORT_DUE` →
"<issuer> результаты МСФО <period>"). Instruments without a trigger are not researched that day;
their theses are carried forward.

**Search and fetch (code).** OmniRoute `/v1/search` returns results with URLs; code fetches up to
3 pages per query (2 MB limit, 10 s timeout, text via jsoup).

**Extraction (CHEAP model, one call per query).** Input: query intent + page texts. Output
(strict schema): claims with `statement`, `quote`, `valueText`, `unit`, `eventDate`,
`publishedAt`, `url`. Instruction: extract only what is in the text; no opinions.

**Verification (code)** sets `verification` and `freshness` (§6.3): quote must be a substring of
the fetched page text (normalized whitespace, quotes, dashes); `valueText` must be inside the
quote and parse to a value with a unit; contradictions by `metricKey`. Claims from URLs that
were not fetched are `UNVERIFIED` — so a hallucinated source can never become `CONFIRMED`.

Fallback when `/v1/search` is unsuitable (§19): a SEARCH-tier model returns candidate URLs only;
fetching, extraction and verification stay the same.

### 8.4 Investment decision (STRONG model, one call)

Input (compact, §12.3): policy, FactSheet, verified claims (with status and freshness), active
theses and recommendations in short form, triggers, recommendation state changes, the previous
official digest headline.

Output: a `DecisionSet` (§9) through Spring AI structured output with schema validation.

The model is instructed to: decide per instrument with an active recommendation, a trigger or a
policy deviation; keep `UNCHANGED` unless there is new evidence; separate business quality from
price attractiveness; list counter-arguments; express uncertainty; reference facts and claims by
id; never write numbers directly in narrative text (§8.6).

### 8.5 Risk & consistency validation (code)

Validation runs on the `DecisionSet` and the pro-forma portfolio (§11.4). Outcomes by severity:

**`BLOCK_RUN`** — no decisions are issued; the digest is sent with market facts and portfolio
state only, plus the reason ("решения не сформированы: …"):
- `CRITICAL` collection failure or failed consistency check (§8.1);
- invalid or missing `policy.yaml`;
- the decision call still fails schema validation after the advisor retry and the repair call.

**`BLOCK_DECISION`** — the decision is stored with status `BLOCKED` and rendered as
"решение отложено: <reason>"; the previous recommendation for this instrument stays as is:
- instrument reference unknown;
- `STALE` price for a BUY/SELL;
- BUY/SELL supported only by `UNVERIFIED`/`CONTESTED` claims or `ESTIMATE`s;
- BUY/SELL with empty `argumentsAgainst`;
- BUY without a valuation argument referencing a valuation fact (§9), i.e. "good company" ≠
  "good price";
- `confidence` below the policy minimum for the action (§11.3);
- `MODIFIED` with price/size/condition changes but no evidence newer than the previous version;
- `UNCHANGED` whose fields differ from the stored recommendation;
- BUY that repeats a purchase the user already executed under the previous recommendation
  (matched by operations) without a new reason;
- lots not an integer, or `lots × lot × priceMax × (1 + commission)` exceeds `maxBudgetRub`;
- limit breach in the pro-forma portfolio that cannot be resolved by reducing lots (§11.4);
- violation of a tactical rule enforced by code (§11.3).

**`REPAIR`** — one repair call with the list of errors (STRONG, same input + errors):
- schema errors (handled by `StructuredOutputValidationAdvisor`);
- unknown fact/claim ids or placeholders;
- raw numbers in narrative text;
- more than 5 "what changed" items; narrative over the word budget.

After the repair attempt, remaining `BLOCK_DECISION` rules apply. Remaining narrative issues:
sentences with unknown placeholders or raw numbers are dropped; an over-long narrative is sent
with a `WARN` marker.

**`WARN`** — shown compactly at the end of the digest: missing `IMPORTANT`/`OPTIONAL` sources,
contested claims, stale claims excluded, lots reduced by limits.

### 8.6 Rendering & tracking (code)

- Narrative fields contain text with placeholders: `[F12]` (fact) or `[C7]` (claim value).
  Code replaces them with formatted value + unit, and the first mention of a claim gets a source
  footnote. Digits are allowed in narrative only inside placeholders, dates and instrument names
  or codes from the input (e.g. "ОФЗ 26244"); anything else is a `REPAIR` error.
- Portfolio, budget and plan tables are rendered by code from validated data.
- `ESTIMATE` statements are rendered with "оценка:" / "сценарий:".
- Output: Telegram HTML (model text is escaped; only the code-generated markup is allowed),
  split at 4096 characters.
- Persist: run record with FactSheet, claims, decision input, raw and validated `DecisionSet`,
  validation results, rendered text, Telegram message ids; theses and recommendations per §10.

### 8.7 Digest format (Russian)

Target 400–700 words of narrative (tables not counted):

1. **Главный вывод дня** — 2–3 sentences.
2. **Что изменилось и почему** — at most 5 material items, each with a source footnote.
3. **Действия по портфелю** — only changed recommendations with the reason for the change; a
   one-line status for the rest ("без изменений: …"). Includes "Идеи вне портфеля" (§8.8) when
   there are new or changed ideas.
4. **План** — table: instrument, action, condition, lots, budget; total budget, cash share
   after the plan.
5. **Условия изменения вывода** — positive / negative conditions.

Header: data timestamp and price basis ("Данные на 19:15 мск; оценка портфеля по последним
ценам, динамика — по закрытию основной сессии"). Footer: numbered sources, warnings, and
"подробности: /why <n>".

If there are no material changes and no recommendation changes, the digest says so directly
(≈ 150–250 words: headline, portfolio status, "рекомендации без изменений"); the model is not
asked to invent new ones (`noMaterialChange = true` is a valid outcome).

### 8.8 Ideas outside the portfolio

Goal: propose instruments the user does not hold when the portfolio needs them, without daily
deep research of the whole market.

**Universe** (`policy.universe`, §11.2):
- shares: MOEXBMI constituents (MOEX ISS index analytics, ≈ 100 shares, verified);
- OFZ: all TQOB bonds;
- corporate bonds: TQCB (≈ 3000), pre-filtered by code;
- funds: MOEX-traded funds available in T-API;
- excluded: qualified-investor-only (unless the user is qualified), defaulted, policy-forbidden
  flags, below liquidity minimums, non-RUB, the user's `exclude` list.

**Weekly screening** (code, first trading day of the week, before the digest):
1. Needs from the policy: under-allocated asset classes, sectors or factors; cash above target;
   bonds maturing within 60 days to replace. No need → no new ideas that week.
2. Deterministic scores within each needed bucket, breakdown stored:
   - shares: valuation vs sector median (multiples and dividend yield from T-API fundamentals),
     quality (ROE, debt load), liquidity, drawdown from the 250-day high;
   - bonds: spread to the G-curve at equal duration, duration fit, liquidity; rating is looked up
     only for the top 10 per bucket (profile research, §7.5);
   - funds: asset class fills the gap, liquidity, fee where available.
3. Top candidates (≤ `max_new_candidates_per_week`) enter `watchlist` as `CANDIDATE`. Rejected
   instruments are skipped until their cooldown ends.

**Daily:** up to 2 research queries per run for candidates (§8.3 caps). After research the
decision call gives each candidate `NEW` with `WATCH` or `BUY`, or rejects it with a reason
(→ `REJECTED`, cooldown). BUY of an instrument not held additionally requires at least one
research round, a valuation fact, support not only from `UNVERIFIED` claims, a complete profile
(rating for corporate bonds) and the pro-forma check.

Scores are inputs, not decisions: the model sees the score breakdown as `DERIVED` facts.

**Digest:** "Идеи вне портфеля" inside section 3, at most `max_new_ideas_per_digest` items, only
new or changed ones, each stating which portfolio need it addresses.

## 9. Decision schema

```
DecisionSet
  noMaterialChange: Boolean
  market:
    regime: RISK_ON | NEUTRAL | RISK_OFF
    summary: Text                          // placeholders only
    drivers[]:       { text, evidence[] }
    contradictions[]:{ text, evidence[] }  // e.g. index up while yields rise
  decisions[]: InstrumentDecision
  tranchePlanOverride: LimitOverride?      // only for tranche_share_of_cash above soft
  narrative:
    headline: Text                         // 2–3 sentences
    changes[≤5]: { text, evidence[] }
    conditions: { positive[]: Text, negative[]: Text }

InstrumentDecision
  instrumentRef: String                    // short ref from the input table, e.g. "I3"
  changeType: NEW | UNCHANGED | MODIFIED | CANCELLED
  previousRecommendationId: Long?          // required unless NEW
  changeReason: { text, evidence[] }?      // required for MODIFIED / CANCELLED
  action: BUY | SELL | HOLD | AVOID | WATCH
  thesis:
    stance: POSITIVE | NEUTRAL | NEGATIVE
    businessView: { text, evidence[] }     // quality of the business / issuer
    valuationView: { text, evidence[] } | INSUFFICIENT_DATA   // price attractiveness
    horizonDays: Int
  argumentsFor[]:     { text, evidence[] }
  argumentsAgainst[]: { text, evidence[] }
  risks[]:            { text, evidence[] }
  entry:                                   // BUY / SELL only
    trigger: PRICE_RANGE | ON_EVENT | NOW
    priceMin: Decimal?  priceMax: Decimal? // in the instrument's price unit
    eventCondition: Text?
  sizing: { lots: Int, maxBudgetRub: Decimal }   // BUY / SELL only
  validUntil: Date
  invalidation[]: { type: PRICE_BELOW | PRICE_ABOVE | EVENT | METRIC, level: Decimal?, text }
  confidence: LOW | MEDIUM | HIGH
  uncertainty: Text                        // what is unknown and how it would change the view
  priority: Int                            // order for the pro-forma check
  limitOverrides[]: LimitOverride          // only when the pro-forma exceeds a soft limit

LimitOverride
  limit: String                            // e.g. "position_share", "factor_share.banks"
  justification: { text, evidence[] }
  whyRiskAcceptable: Text                  // what offsets the extra concentration
```

`evidence[]` are fact/claim ids. How each field is used:

| Field | Used by |
|---|---|
| `changeType`, `previousRecommendationId`, `changeReason` | validation (§8.5), "Действия" section, history |
| `evidence[]` | validation (verification status, freshness), footnotes, `/why` |
| `argumentsAgainst`, `risks` | validation for BUY/SELL; `/why`; thesis record |
| `valuationView` | validation for BUY (must reference a valuation fact or block) |
| `entry`, `sizing` | pro-forma check, plan table, daily trigger tracking |
| `invalidation` | daily tracking → `REC_INVALIDATED` trigger next day |
| `confidence` | policy minimums per action (§11.3) |
| `limitOverrides`, `tranchePlanOverride` | pro-forma soft/hard check (§11.4); rendered in "Действия" and plan |
| `uncertainty` | rendered in "Действия" for changed decisions; thesis record |
| `validUntil` | expiry → `REC_EXPIRING` / `EXPIRED` |
| `thesis` | `thesis` table version; carried into future decision inputs |

## 10. Theses, recommendations, consistency

### 10.1 Thesis

One active thesis per instrument (held or watched), versioned. A new version is created only
when stance, business view, valuation view or horizon changes; otherwise the existing version is
re-confirmed (`last_confirmed_run_id`). Each version stores a snapshot of its evidence (fact
values and claim quotes), so later runs and evaluation do not depend on run-local ids. `review_by`
defaults to `horizonDays / 4` (max 90 days) and produces `THESIS_REVIEW_DUE`.

### 10.2 Recommendation lifecycle

```
            ┌──────────── EXPIRED (validUntil passed)
            ├──────────── SUPERSEDED (MODIFIED/NEW for the same instrument)
ACTIVE ─────┼──────────── CANCELLED (CANCELLED decision or invalidation hit)
  │         │
  └─► TRIGGERED (entry condition met on main-session range) ─► EXECUTED (user operation matched)
BLOCKED (validation) — terminal, audit only
```

- HOLD / AVOID / WATCH stay `ACTIVE` until superseded, cancelled or expired.
- Daily tracking (code, §8.2): `TRIGGERED` when the day's main-session low/high crosses the entry
  range; `EXECUTED` when operations after the recommendation show a matching side and instrument
  (stores executed quantity and average price, partial execution allowed); `CANCELLED` when an
  invalidation level is crossed.
- `UNCHANGED` decisions do not create rows; they update `last_reviewed_run_id`.

### 10.3 Consistency rules (enforced in §8.5)

- No change of price levels, size or conditions without evidence newer than the previous version.
- No repeated BUY for a purchase already executed, without a new reason.
- Decisions are checked against current positions and operations, never against the previous
  digest text.
- Policy is checked on the pro-forma portfolio.

### 10.4 Evaluation data (stored now, used in stage 2)

Per recommendation: reference price, its basis and time; benchmark id (MCFTR for shares and
funds, RGBITR for bonds, configurable per instrument) and its value at issue; `horizonDays`;
trigger time and price; executed quantity and average price; closing time and reason.

This separates:
- **forecast quality** — instrument vs benchmark return from issue over the horizon;
- **signal execution quality** — return from trigger/execution price vs benchmark, and whether
  the trigger was reached at all.

Index histories are available from MOEX ISS at any time, so they are not stored.

## 11. Investment policy

### 11.1 Files

- `policy.yaml` — the user's rules. **All values below are placeholders, not an agreed policy.**
  The file has `status: draft | approved`; while `draft` the digest header says
  "политика не утверждена" and every BUY/SELL is marked "по черновику политики"; validation is
  the same as for an approved policy.
- The file is mounted into the container, versioned in git, re-read on every run, validated at
  load (`BLOCK_RUN` if invalid). Fields are documented in Russian in `docs/policy.md`.
- Instrument data needed by the limits (issuer group, factor tags, credit rating, structured
  flag, fund underlying) is collected automatically into the instrument profile (§7.5); the user
  does not maintain it.

### 11.2 Structure

```yaml
status: draft

strategic:
  horizon_years: 5
  risk_profile: moderate               # conservative | moderate | aggressive
  contributions: { monthly_rub: 10000, day_of_month: 10 }
  allocation:                          # target ± band
    shares: { target: 0.50, band: 0.10 }
    bonds:  { target: 0.30, band: 0.10 }
    funds:  { target: 0.10, band: 0.05 }
    cash:   { target: 0.10, band: 0.05 }
  max_drawdown_alert: 0.15             # from TWR peak; alert and review, no forced selling
  rebalancing: { method: contributions_first, trigger: band_breach }

limits:
  # Concentration limits have two levels:
  #   soft — may be exceeded only with a justified override (§11.4), shown in the digest;
  #   hard — never exceeded.
  position_share:  { soft: 0.08, hard: 0.12 }
  issuer_share:    { soft: 0.12, hard: 0.18 }   # issuer = MOEX ISS EMITTER_ID (§7.5)
  sector_share:    { soft: 0.25, hard: 0.35 }
  factor_share:    { banks: { soft: 0.20, hard: 0.30 } }   # factor tags from the profile (§7.5)
  tranche_share_of_cash: { soft: 0.10, hard: 0.20 }
  # Hard-only limits:
  min_cash_share_after_plan: 0.05
  liquidity:
    shares_min_avg_daily_value_rub: 10000000
    bonds_min_avg_daily_value_rub: 1000000
  credit:
    corporate_min_rating: "A-"         # from the profile (§7.5); unknown rating → no new BUY
    forbidden: [subordinated, perpetual, structured, defaulted]
    max_floater_share_of_bonds: 0.30
    max_corporate_issuer_share: 0.05
  commission_rate: 0.0004              # 0.04 % tariff for shares, bonds, funds (API orders may
                                       # be cheaper; not relied upon); checked against actual fees

tactical:
  min_confidence: { BUY: MEDIUM, SELL: MEDIUM }
  staged_buying: { tranches: 3, min_days_between_buys: 5 }
  buy_on_dips: { drawdown_from_20d_high: 0.05 }        # guidance for the model
  pre_catalyst_buy: { allowed: true, min_confidence: HIGH }
  averaging_down:
    allowed: true
    min_loss_from_avg_price: 0.10
    thesis_confirmed_within_days: 30
    max_times_per_position: 2
  thesis_review: { on: [report, dividend_change, invalidation, review_due] }

universe:                              # ideas outside the portfolio (§8.8)
  qualified_investor: false
  shares: MOEXBMI
  bonds: [ofz, corporate]
  funds: true
  currencies: [RUB]
  max_new_candidates_per_week: 5
  max_new_ideas_per_digest: 2
  candidate_cooldown_days: 60
  exclude: []                          # tickers never to propose (optional)

rules:                                 # free text, model guidance only
  - "Не усреднять убыточные позиции без нового фундаментального повода"
```

### 11.3 Enforcement

| Section | Enforced by |
|---|---|
| `strategic.allocation` bands, `max_drawdown_alert`, `rebalancing` | code → policy deviations and triggers; model decides how to react |
| `limits.*` (soft and hard), credit, liquidity | code, pro-forma (§11.4) → accept with override, reduce lots or `BLOCK_DECISION` |
| `tactical.min_confidence`, `pre_catalyst_buy`, `averaging_down`, `staged_buying.min_days_between_buys` | code → `BLOCK_DECISION` |
| `tactical.buy_on_dips`, `staged_buying.tranches`, `thesis_review` | model guidance; derived facts (drawdown from 20-day high) supplied |
| `rules` | model guidance only |

### 11.4 Pro-forma check

1. Start from the current portfolio (positions at last price, cash).
2. Assume all BUY/SELL decisions execute at once (conditions are independent, so the worst case
   is all of them), in `priority` order: BUY at `priceMax`, SELL at `priceMin`, quantity
   = lots × lot size, bond cost includes accrued interest, commission added.
3. After each decision check all limits on the resulting portfolio:
   - **within soft** → accepted;
   - **between soft and hard** → accepted only with a valid `limitOverride` for that limit (§9):
     a justification citing `OBSERVED`/`DERIVED` facts or `CONFIRMED` claims (not only
     `ESTIMATE`s), confidence `HIGH`, and an explanation why the concentration risk is acceptable
     (e.g. what diversifies it). Accepted overrides are shown in "Действия" as
     "превышение мягкого лимита <limit>: <обоснование>". Without a valid override, lots are reduced
     to the soft level (marked "уменьшено до лимита");
   - **above hard** → lots reduced to the hard level if an override is valid, otherwise to the
     soft level; if fewer than 1 lot remains → `BLOCK_DECISION`.
   Hard-only limits (cash after plan, credit, liquidity) are never overridden.
4. Check `min_cash_share_after_plan` and `tranche_share_of_cash` on the total; the tranche limit
   uses the same soft/hard rule with `DecisionSet.tranchePlanOverride`; without a valid override,
   lower-priority BUY decisions are reduced or blocked until the total fits.
5. The plan table shows the final lots, budgets, cash share after the plan and any overrides.

### 11.5 Commissions

- The pro-forma check uses `commission_rate` from the policy (0.04 %).
- `analytics` computes the **actual** commission from broker-fee operations linked to trades
  (sum of fees / sum of trade amounts, per instrument type, last 90 days) and total commissions
  paid per month and since inception (`/portfolio`, digest only when changed materially).
- If the actual rate differs from the configured one by more than 10 % relative, the digest shows
  a `WARN` suggesting to update `commission_rate`; the configured value stays in use, so a cheaper
  API tariff is never assumed.

## 12. LLM usage

### 12.1 Tiers

| Tier | Used for | Calls per digest |
|---|---|---|
| CHEAP | claim extraction from fetched pages | 0–10 |
| MEDIUM | Telegram questions (default) | — |
| STRONG | digest decision; `/deep` questions | 1 (+ ≤ 1 schema retry, + ≤ 1 semantic repair) |
| SEARCH | fallback only: candidate URLs if `/v1/search` is unsuitable | 0 (fallback: ≤ 10) |

Typical digest: 3–6 CHEAP + 1 STRONG; maximum 10 CHEAP + 3 STRONG. Weekly profile research adds
≤ 10 CHEAP calls per week. Each tier is configured as
a model name on the OmniRoute base URL.

### 12.2 Structured output

`ChatClient...responseEntity(DecisionSet::class)` returns the entity and `ChatResponse` (usage) in
one call. `StructuredOutputValidationAdvisor` validates against the JSON schema and retries once on
schema errors. Native structured output (`response_format: json_schema`) is enabled per tier only
if the model behind OmniRoute supports it (to verify, §19); otherwise prompt-based format
instructions + validation. Semantic validation (§8.5) is separate and runs after the entity is parsed.

### 12.3 Context size

- The decision input is rendered as compact tables with short ids, not pretty JSON.
- Only relevant facts: portfolio table, deviations, triggers, verified claims (quote + status +
  dates), active theses and recommendations in short form (≤ 120 words each), the previous
  headline. No raw history, no full previous digests.
- Static prefix (system prompt, policy, schema) comes first so provider-side prompt caching can
  apply where OmniRoute and the provider support it; the design does not depend on it.
- Target decision input: ≤ 20k tokens; if exceeded, `BACKGROUND` claims are dropped first, then
  theses of instruments without triggers are shortened to one line.

### 12.4 Reproducibility and cost of reruns

- Stored per LLM call: prompt template version (hash), model, parameters, full request and raw
  response, cost.
- Digest calls send `X-OmniRoute-No-Cache: true`, so a cached answer from another day is never used.
- A manual rerun on the same trading day reuses the stored collection, claims and FactSheet;
  only the decision call is repeated. `/digest fresh` repeats research too.
- Manual runs are capped per day (default 3).

## 13. Telegram assistant

### 13.1 Commands (no LLM)

`/ideas` — watchlist with scores and status; `/watch <ticker>` / `/unwatch <ticker>` — add or remove
a candidate manually (research follows the normal caps);
`/portfolio` — snapshot table; `/digest [fresh]` — run now (§13.4); `/why <n>` — evidence,
claims with sources, calculations and validation result for recommendation `n`; `/cost` —
spend by task and model; `/help`.

### 13.2 Free text

- Default: MEDIUM agent. `/deep <question>` uses STRONG. No classifier call per message (it adds
  a call and latency without improving answers; the user chooses depth explicitly).
- Read-only tools: `getPortfolio`, `getPosition(ticker)`, `getQuote(ticker)`, `getBondInfo(ticker)`,
  `getMarketOverview`, `getUpcomingEvents(days)`, `getLatestDigest`, `getRecommendations(days)`,
  `getThesis(ticker)`, `getWatchlist`, `research(query)`.
- `research` uses the same search → fetch → extract → verify path as the digest (§8.3) and returns
  claims with verification status; raw page text never reaches the agent.
- Tickers are resolved to `instrument_uid`; ambiguity is returned to the model as a list.
- Tool-call limit: 12 per question, set explicitly (Spring AI defaults are 40 per tool and 150 per
  turn). At the limit the agent answers with what it has and states what is missing.
- Memory: last 20 messages (`MessageWindowChatMemory`, JDBC repository).
- Chat advice is not stored as recommendations.

### 13.3 Untrusted content

Web content reaches models only as page text in the extraction call (strict claim schema, no
tools) and as verified claim quotes afterwards. All tools are read-only. Model text is escaped
before Telegram HTML rendering.

### 13.4 Manual runs and roles

- The scheduled run is `OFFICIAL`; it is the only run that creates or changes theses and
  recommendations.
- Manual runs before the scheduled time, or after a successful official run, are `PREVIEW`
  (rendered and stored, no recommendation changes).
- If the scheduled run failed or was missed, the first successful manual run after the scheduled
  time becomes `OFFICIAL`.

## 14. Cost tracking

- A dedicated OmniRoute API key, initially without a budget limit; the user sets one after
  observing spend via `/cost`.
- Per-call cost from the `X-OmniRoute-Response-Cost` header (non-streaming), captured by an
  interceptor on the HTTP client used by Spring AI (feasibility to verify, §19); otherwise computed
  from configured per-model prices. `cost_source = router | config`.
- `GET /api/usage/budget` (requires `apiKeyId` and management auth) for totals and limits; if a
  limit is set, warn at its `warningThreshold`, report router rejections in plain text.
- Bot-side safety caps independent of money: research caps (§8.3), manual run cap (§12.4),
  `llm.max-calls-per-day` (default 80). When reached, LLM features stop for the day and the
  digest falls back to deterministic content (facts, portfolio, recommendation states).
- OmniRoute cost for free/subscription providers means saved, not spent, money.

## 15. Data model (PostgreSQL)

Money `numeric(24,9)`; time `timestamptz` (UTC); all enums as `text` with check constraints.

| Table | Purpose and key fields |
|---|---|
| `account` | `broker_account_id`, `kind` (`REAL`/`SANDBOX_SHADOW`/`SANDBOX_AUTO`), `name`, `active`, `operations_cursor` |
| `instrument` | `uid` (PK), `figi`, `ticker`, `class_code`, `isin`, `type` (`SHARE`/`BOND`/`ETF`/`CURRENCY`), `sector`, `lot`, `currency`, `nominal`, `flags` jsonb (floating, amortizing, perpetual, subordinated), `details` jsonb, `emitter_id`, `profile` jsonb (§7.5), `profile_refreshed_at`, `updated_at` |
| `watchlist` (new) | `instrument_uid` unique, `origin` (`SCREEN`/`USER`), `bucket` (e.g. `bonds.corporate`, `sector.metals`), `need` (which policy need it addresses), `score`, `score_breakdown` jsonb, `status` (`CANDIDATE`/`WATCHED`/`REJECTED`/`HELD`), `reason`, `added_at`, `last_screened_at`, `last_researched_at`, `cooldown_until` |
| `portfolio_snapshot` | `account_id`, `trading_date`, `taken_at`, `total_value`, `cash`, `positions` jsonb, `metrics` jsonb, `fx` jsonb; unique (`account_id`, `trading_date`) |
| `operation` | `broker_op_id` unique, `account_id`, `ts`, `type`, `instrument_uid`, `qty`, `price`, `amount`, `currency`, `commission`, `state` |
| `digest_run` | `trading_date`, `kind` (`SCHEDULED`/`MANUAL`), `role` (`OFFICIAL`/`PREVIEW`), `status` (`RUNNING`/`RENDERED`/`SENT`/`FAILED`), `stage`, `started_at`, `finished_at`, `fact_sheet` jsonb, `claims` jsonb, `triggers` jsonb, `decision_input` text, `decision_raw` jsonb, `decision` jsonb, `validation` jsonb, `rendered_html` text, `telegram_message_ids` jsonb, `prompt_version`; partial unique index on `trading_date` where `role = 'OFFICIAL' and status <> 'FAILED'` |
| `thesis` (new) | `instrument_uid`, `version`, `status` (`ACTIVE`/`RETIRED`), `stance`, `business_view`, `valuation_view`, `arguments_for` jsonb, `arguments_against` jsonb, `risks` jsonb, `horizon_days`, `review_by`, `evidence` jsonb (snapshot), `change_reason`, `created_run_id`, `last_confirmed_run_id`; partial unique (`instrument_uid`) where `ACTIVE` |
| `recommendation` | `instrument_uid`, `thesis_id`, `created_run_id`, `last_reviewed_run_id`, `previous_id`, `change_type`, `change_reason`, `action`, `entry_trigger`, `price_min`, `price_max`, `event_condition`, `lots`, `max_budget`, `valid_until`, `invalidation` jsonb, `confidence`, `uncertainty`, `evidence` jsonb (snapshot), `priority`, `validation_outcome` (`ACCEPTED`/`REDUCED`/`BLOCKED`), `block_reasons` jsonb, `status` (§10.2), evaluation fields (§10.4): `ref_price`, `ref_price_basis`, `ref_price_at`, `benchmark_id`, `benchmark_value`, `horizon_days`, `triggered_at`, `trigger_price`, `executed_qty`, `executed_avg_price`, `closed_at`, `close_reason`; partial unique (`instrument_uid`) where status in (`ACTIVE`, `TRIGGERED`) |
| `llm_call` | `ts`, `run_id`, `task`, `tier`, `model`, `prompt_version`, `tokens_in`, `tokens_out`, `tokens_cached`, `cost`, `cost_source`, `latency_ms`, `success`, `error`, `request` jsonb, `response` jsonb |
| `SPRING_AI_CHAT_MEMORY` | Spring AI schema, created by Liquibase; `spring.ai.chat.memory.repository.jdbc.initialize-schema=never` |

Changes vs revision 1: `digest` → `digest_run`; `thesis` and `watchlist` added; `recommendation`
and `instrument` extended.
Liquibase layout: `storage/src/main/resources/db/changelog/db.changelog-master.yaml` including
formatted-SQL changesets under `db/changelog/changes/`, one table per changeset.

## 16. Runs: idempotency, concurrency, calendar

- A run takes a PostgreSQL advisory lock keyed by trading date; a concurrent trigger gets
  "сводка уже собирается".
- The scheduler skips a date that already has an `OFFICIAL` run with status `SENT`. On startup a
  missed scheduled run is started if the app comes up before 23:00 MSK of the same trading day.
- A `RUNNING` run older than 30 minutes is marked `FAILED` at startup.
- Telegram sending is the last step; message ids are stored, so a crash after sending does not
  resend on recovery (status set atomically with ids).
- Operations sync is incremental by cursor and idempotent by `broker_op_id`.
- Trading day: T-API `TradingSchedules` for MOEX, weekday main session; holiday and shortened
  sessions come from the schedule, not from a local calendar (coverage to verify, §19).
- The Wednesday CPI release is at 19:00 MSK; if no verified claim exists at run time the digest
  says "данные ожидаются", never a guessed value.

## 17. Error handling and degradation

| Situation | Behaviour |
|---|---|
| T-API unavailable | 3 retries with backoff → message "сводка не собрана: <причина>"; no decisions |
| Portfolio consistency check fails | `BLOCK_RUN`: facts + state only |
| MOEX ISS or CBR unavailable | affected facts absent; triggers depending on them skipped; `WARN` |
| Optional source unavailable | affected facts absent; `WARN` |
| Search/fetch unavailable | no claims; decisions only from facts; changes based on news impossible; `WARN` |
| Extraction call fails | claims from that query dropped; `WARN` |
| Decision call fails (after repair) | `BLOCK_RUN` |
| Stale price for an instrument | `BLOCK_DECISION` for BUY/SELL on it |
| LLM daily cap reached | deterministic digest |
| Telegram API unavailable | retry with backoff for 1 hour; run stays `RENDERED` until sent |

## 18. Testing

| Level | What | How |
|---|---|---|
| `analytics` | allocation, XIRR/TWR, bond YTM/duration, pro-forma, policy checks, triggers, recommendation tracking | unit tests on fixtures; bond math checked against MOEX ISS values for real bonds |
| `digest` validation | every `BLOCK_*` / `REPAIR` rule | one test per rule with a minimal `DecisionSet` |
| claim verification | quote matching, tiers, freshness, contradictions | fixtures of real page texts |
| rendering | placeholders, units (% vs п.п.), raw-number detection, escaping, splitting | golden tests |
| adapters | MOEX ISS, CBR, OmniRoute parsing | WireMock + recorded responses |
| `broker-tinvest` | SDK → domain mapping | mapper tests; `@Tag("live")` tests against T-API, run manually |
| `storage` | migrations, constraints, repositories | Testcontainers Postgres 17 + Liquibase |
| pipeline | end to end with fake ports and canned LLM responses | including "no material change" and `BLOCK_RUN` paths |

Prompt quality: the digest runs alongside ChatGPT for 1–2 weeks; prompts are tuned by comparison.
Stored decision inputs allow replaying a past run with a new prompt version.

## 19. To verify before implementation

1. T-API: `GetClosePrices` session (main vs evening); `GetLastPrices` time field; fields of
   `GetAssetFundamentals`, `GetAssetReports`, `GetConsensusForecasts`, `GetBondEvents`,
   `GetDividends`; `TradingSchedules` coverage of holidays/shortened/weekend sessions; operation
   type enum; whether the SDK version works with Java 21+/Kotlin 2.2. Broker-fee operations: link to the
   parent trade (e.g. parent operation id) and fee amount fields.
2. MOEX ISS: field names for current index values, breadth computation over TQBR, bond
   YIELD/DURATION columns, FORTS front-month selection, MCFTR/RGBITR history, data completeness
   at 19:15.
3. Spring AI 2.0.x: native structured output through OmniRoute for the chosen models; per-turn
   tool-call limit configuration; capturing response headers (cost) via the underlying HTTP client.
4. OmniRoute: `/v1/search` request/response format, result quality for Russian financial news;
   cost headers; budget API auth.
5. Telegram starter compatibility with Spring Boot 4.
6. Screening inputs: `GetAssetFundamentals` batch size and coverage of MOEXBMI; T-API fund fields
   for underlying asset; T-API sector names for the sector → tags mapping; MOEX ISS `BOND_SUBTYPE`
   values for structured bonds; whether rating agencies' pages are fetchable (no bot blocking).

Any item that fails changes the corresponding fallback already described (metric tier `A` → absent,
SEARCH fallback, config-based cost), not the architecture.

## 20. Deferred to later stages

- Shadow portfolio, recommendation evaluation reports (stage 2).
- `risk` module, autonomous trading, kill-switch (stage 3).
- Intraday alerts on triggers; empirical correlations; peer valuation beyond T-API fundamentals;
  native Anthropic prompt caching; morning digest; screening of foreign-currency and
  qualified-investor instruments.

## 21. Open questions for the user

1. Is the user a qualified investor? (default `false`: qualified-only instruments are excluded.)
2. Asset classes for ideas outside the portfolio: shares, OFZ, corporate bonds, funds — all
   enabled by default; any to exclude?

Resolved: draft policy allows marked BUY/SELL (§11.1); commission 0.04 % + actual-fee check
(§11.5); limit breaches use soft/hard levels with justified overrides (§11.4);
instrument data collected automatically (§7.5); ideas outside the portfolio added (§8.8).

## 22. Project hygiene deliverables

Documentation language: AI-facing docs in English (`CLAUDE.md`, `.claude/rules/`, specs, plans,
code comments); user-facing docs in Russian (`README.md`, `docs/policy.md`). Bot output is Russian.

- `CLAUDE.md` (build/run, module map, dependency rules) and `.claude/rules/` (Kotlin/Spring,
  Liquibase, testing, provenance rules) once the module skeleton exists.
- `docs/policy.md` — `policy.yaml` field reference.
- `README.md` rewritten: what the bot does, setup, `.env`, docker-compose.

## 23. Deployment and security

- `docker-compose.yml`: `app` (`bootBuildImage`) + `postgres:17` with a named volume; healthchecks,
  `restart: unless-stopped`. Telegram long polling, no open ports.
- Secrets in `.env` (git-ignored), `.env.example` committed: `TINVEST_TOKEN`, `TELEGRAM_BOT_TOKEN`,
  `TELEGRAM_CHAT_ID`, `OMNIROUTE_URL`, `OMNIROUTE_KEY`, `OMNIROUTE_MANAGEMENT_TOKEN`.
- `policy.yaml` mounted read-only.
- `BrokerPort` has no trading methods; the T-Invest token is read-only.
- Only `TELEGRAM_CHAT_ID` is served; others ignored and logged. Tokens masked in logs.
- Portfolio data is sent to LLM providers through OmniRoute (accepted by the user).
