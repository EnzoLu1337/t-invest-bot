# Invest Bot — Stage 1: Evening Digest & Telegram Assistant — Design

Date: 2026-10-29
Status: approved in brainstorming, pending written-spec review

## 1. Goal

A personal bot that replaces the manual "ChatGPT + portfolio screenshot" workflow:

- Every trading day at 19:15 MSK it sends a market digest with **exact, live** portfolio data
  from the T-Bank Invest API (T-Invest API) and structured recommendations.
- In Telegram it answers free-form questions about the portfolio and the market using
  read-only tools.
- It uses several LLM tiers through the user's OmniRoute router to keep API costs low.

Reference format: the user's current ChatGPT digest (sections: main takeaway, what changed
and why, portfolio actions, plan for the next days with budget table, conditions that change
the view, summary). The bot keeps this structure.

## 2. Roadmap context (not in scope of this spec)

| Stage | Content |
|---|---|
| **1 (this spec)** | Evening digest + Telegram Q&A, read-only token |
| 2 | "Shadow portfolio": a T-API sandbox account that executes the bot's own digest recommendations; compared with the real portfolio and IMOEX |
| 3 | Autonomous sandbox portfolio: bot trades by itself, hard risk limits in a `risk` module |
| 4 | Separate real account: confirm-each-trade in Telegram first, then autonomy |

Stage 1 must not block stages 2–4: `account.kind`, structured `recommendation` rows and the
`BrokerPort` abstraction are designed so that later stages add code without rewriting it.

## 3. Non-goals (stage 1)

- No order placement of any kind, no sandbox trading.
- No web dashboard.
- No morning digest.
- No database backups inside the project (the user's home server already has automated backups).
- No automatic prompt-quality evaluation.

## 4. Technology stack

- Kotlin (JVM, toolchain from existing `buildSrc` convention), Gradle multi-module, version catalog.
- Spring Boot (web stack not required; `spring-boot-starter` + Actuator).
- Spring AI — `ChatClient` per model tier, tool calling via `@Tool`, JDBC chat memory.
- PostgreSQL 17, Spring Data JPA, **Liquibase** (master changelog in YAML, changesets as
  Liquibase formatted SQL files).
- Official T-Invest Java SDK (exact artifact/version verified at planning time).
- Spring `RestClient` + `@HttpExchange` interfaces for MOEX ISS, CBR, OmniRoute usage API.
- Telegram Bot API via a Spring Boot starter (library chosen at planning time after checking
  maintenance status), long polling.
- Tests: JUnit 5, Kotest assertions, WireMock, Testcontainers.

## 5. Module structure

The template `utils` module is removed. Shared build logic stays in `buildSrc`.

```
invest/
├── domain          pure Kotlin, no Spring: Money, Instrument (Share/Bond/Etf), Position,
│                   PortfolioSnapshot, Recommendation, Operation; ports BrokerPort, MarketDataPort
├── analytics       pure Kotlin, no Spring: allocation, P&L, cash share, YTM/duration,
│                   upcoming events, policy checks, FactSheet building
├── broker-tinvest  Spring @Configuration + T-Invest SDK adapter implementing BrokerPort
├── market-data     MOEX ISS + CBR clients implementing MarketDataPort
├── llm             Spring AI ChatClients per tier, usage/cost recording advisor, OmniRoute budget client
├── storage         JPA entities, repositories, Liquibase changelogs
├── digest          digest pipeline (@Service)
├── assistant       Telegram Q&A agent with read-only @Tool methods
├── telegram        bot, chat_id whitelist, commands, HTML rendering & message splitting
└── app             @SpringBootApplication, scheduling, application.yml, Dockerfile, docker-compose
```

Dependency rules:

- `domain` depends on nothing.
- `analytics` depends only on `domain`.
- Adapters (`broker-tinvest`, `market-data`, `llm`, `storage`) depend only on `domain`.
- `digest`, `assistant`, `telegram` depend on ports/interfaces, not on concrete adapters.
- Only `app` wires everything together.

## 6. Data sources

| Data | Source |
|---|---|
| Positions, cash, operations, instruments, bond coupons, dividends, last prices, trading schedule | T-Invest API (read-only token) |
| IMOEX, RGBI (close, change), market breadth over the most liquid shares, sector indices, OFZ yields, BR/GD futures (Brent/gold proxy) | MOEX ISS |
| Key rate, USD/RUB, CNY/RUB | CBR |
| News, earnings, auctions, macro releases, report calendar | LLM with web search (SEARCH tier via OmniRoute) |

Exact MOEX ISS endpoints (breadth, sector indices) are verified at planning time.

## 7. LLM tiers

Configured in `application.yml`; every tier is a Spring AI `ChatClient` pointing to the
OmniRoute base URL (OpenAI-compatible format) with its own model name.

| Tier | Used for |
|---|---|
| CHEAP | Telegram question classification |
| MEDIUM | factual Telegram questions |
| STRONG | digest writing; analytical Telegram questions |
| SEARCH | news research (model with web search) |

## 8. Digest pipeline

Core principle: **numbers come from code, the model writes the narrative.** Portfolio and
market tables are rendered by code from data, never by the model.

Trigger: `@Scheduled` at 19:15 `Europe/Moscow`, runs only if today is a trading day according
to T-API `TradingSchedules`. Also runnable on demand via `/digest`.

1. **Collect** (parallel, code only): T-API portfolio, operations since the last snapshot,
   instrument data, last prices; MOEX ISS market data; CBR rates.
2. **Compute** (`analytics`) → `FactSheet`: structured facts, each with a stable id —
   allocation by class/sector/issuer, day and total P&L, cash share, deviations from
   `policy.yaml`, coupons/dividends/maturities in the next 7 days, changes since the last snapshot.
3. **Research** (SEARCH, 2–3 calls): macro & CBR; issuers held in the portfolio; report calendar.
   Output: JSON list of `{topic, summary, figures, sourceUrl, publishedAt}`.
4. **Write** (STRONG, 1 call). Input: FactSheet + news + `policy.yaml` + recommendations of the
   last 5 digests. Output (structured): narrative sections in Markdown +
   `recommendations[] {ticker, action, condition, priceMin, priceMax, qty, budget, validUntil, rationale}`.
5. **Validate** (code):
   - every ticker resolves to a known instrument;
   - sum of BUY budgets ≤ `limits.tranche_max_cash_share × cash` and ≤ cash;
   - numbers in the narrative are searched in FactSheet and news figures; unmatched numbers are
     logged as possible hallucinations (log only in stage 1);
   - on failure: one retry with the error list fed back to the model; if it still fails, the
     digest is sent with a ⚠️ marker and `status = WARN`.
6. **Render**: code-rendered tables + model narrative → Telegram HTML, split at 4096 chars.
7. **Persist**: snapshot, FactSheet, news, digest body, recommendations, LLM calls. Previous
   `OPEN` recommendations past `valid_until` → `EXPIRED`; those replaced by new ones for the same
   instrument → `SUPERSEDED`.

Failure handling:

- A non-broker source is down → its section is marked "no data", the digest is still sent.
- T-API is down → 3 retries with backoff, then a Telegram message "digest not built: <reason>".

Header line of every digest states the data timestamp (e.g. "Данные на 19:15 мск, цены
закрытия основной сессии").

## 9. Telegram assistant

Commands (no LLM): `/portfolio` (code-rendered snapshot), `/digest` (run pipeline now),
`/cost` (LLM spend today/month by task and model), `/help`.

Free text:

1. CHEAP classifier → `FACTUAL` (→ MEDIUM) or `ANALYTICAL` (→ STRONG).
2. Agent with read-only tools: `getPortfolio`, `getPosition(ticker)`, `getQuote(ticker)`,
   `getBondInfo(ticker)`, `getMarketOverview`, `getUpcomingEvents(days)`, `getLatestDigest`,
   `getRecommendations(days)`, `webSearch(query)` (SEARCH tier).
3. System prompt: `policy.yaml` + current Moscow date/time. Chat memory: last 20 messages in
   Postgres.
4. Tool-call limit per question: 12 (configurable). On reaching it the agent answers with what it
   has and states what is missing.

Chat recommendations are **not** stored as `recommendation` rows — only digest recommendations
are, so stage 2 compares the bot's digests, not ad-hoc chat advice.

## 10. Cost tracking & budget

- The bot uses a **dedicated OmniRoute API key**. Initially the key has **no budget limit**: the
  user observes real spend via `/cost` and later sets a monthly limit on the key matching it.
- Total spend and limits are read from OmniRoute `GET /api/usage/budget`
  (`totalCostToday`, `totalCostMonth`). If a limit is set: at 80 % the bot warns in Telegram;
  when the router rejects requests for budget reasons the bot reports it in plain text. If no
  limit is set, no warnings are sent — `/cost` still works.
- Until the router limit exists, spend is bounded only by the fixed digest pipeline (4–5 LLM
  calls/day) and the per-question tool-call limit (§9).
- Per-task breakdown is recorded by the bot in `llm_call` (task, tier, model, tokens from
  `usage`). Cost per call: taken from the router response if it provides it (to verify at
  planning time with a real request, e.g. `X-OmniRoute-*` headers), otherwise computed from
  per-model prices in config; `cost_source` = `router` | `config`.
- Note: OmniRoute prices come from LiteLLM; for free/subscription providers its "cost" means
  saved, not spent, money.

## 11. Data model (PostgreSQL)

Money: `numeric(24,9)` (T-API `units` + 9-digit `nano`). Domain: `Money(BigDecimal, currency)`,
never `Double`. Time: `timestamptz` (UTC), displayed in `Europe/Moscow`.

| Table | Key fields |
|---|---|
| `account` | `broker_account_id`, `kind` (`REAL`/`SANDBOX_SHADOW`/`SANDBOX_AUTO`), `name`, `active` |
| `instrument` | `uid`, `figi`, `ticker`, `isin`, `class` (`SHARE`/`BOND`/`ETF`/`CURRENCY`), `sector`, `lot`, `currency`, `bond_details` jsonb |
| `portfolio_snapshot` | `account_id`, `taken_at`, `total_value`, `cash`, `positions` jsonb, `metrics` jsonb |
| `operation` | `broker_op_id` unique, `account_id`, `ts`, `type`, `instrument_uid`, `qty`, `price`, `amount`, `commission` |
| `digest` | `trading_date` unique, `fact_sheet` jsonb, `news` jsonb, `body_md`, `status` (`OK`/`WARN`/`FAILED`), `issues` jsonb |
| `recommendation` | `digest_id`, `instrument_uid`, `action` (`BUY`/`SELL`/`HOLD`/`AVOID`/`WATCH`), `condition_text`, `price_min`, `price_max`, `qty`, `budget`, `valid_until`, `rationale`, `status` (`OPEN`/`EXPIRED`/`SUPERSEDED`) |
| `llm_call` | `ts`, `task`, `tier`, `model`, `tokens_in`, `tokens_out`, `tokens_cached`, `cost`, `cost_source`, `latency_ms`, `success`, `digest_id` nullable |
| `chat_memory` | Spring AI JDBC chat memory schema, created by Liquibase (auto-init disabled) |

Liquibase layout: `storage/src/main/resources/db/changelog/db.changelog-master.yaml` includes
SQL changesets under `db/changelog/changes/`, one table per changeset file.

## 12. Investment policy (`policy.yaml`)

A file (mounted into the container, versioned in git), re-read on every run. Values are drafted
together with the user after this spec; the structure:

```yaml
profile:
  horizon_years: 5
  risk: moderate                     # conservative | moderate | aggressive
  monthly_contribution_rub: 10000
allocation:                          # target ± band
  shares: { target: 0.50, band: 0.10 }
  bonds:  { target: 0.30, band: 0.10 }
  funds:  { target: 0.10, band: 0.05 }
  cash:   { target: 0.10, min: 0.05 }
limits:
  max_position_share: 0.10
  max_sector_share: 0.25
  max_issuer_share: 0.15
  tranche_max_cash_share: 0.10
rules:                               # free text, passed to the model verbatim
  - "Не усреднять убыточные позиции без нового фундаментального повода"
```

`allocation` and `limits` are enforced by code (`analytics` → FactSheet deviations; digest
validation blocks over-budget recommendations). `rules` are model-only guidance.
Every field is documented in `docs/policy.md` (meaning, allowed values, enforced by code or by
model, example).

## 13. Testing

| Level | What | How |
|---|---|---|
| `analytics` | allocation, P&L, YTM/duration, policy checks | unit tests on fixtures, no Spring |
| `market-data`, `llm` | MOEX ISS / CBR / OmniRoute response parsing | WireMock + recorded real responses |
| `broker-tinvest` | SDK → domain mapping | mapper unit tests; `@Tag("live")` tests against real T-API, run manually |
| `storage` | migrations, repositories | Testcontainers Postgres 17 + Liquibase |
| `digest` | whole pipeline | fake ports + canned LLM responses; golden test of final Telegram HTML |

Prompt quality is evaluated manually: the digest runs alongside ChatGPT for 1–2 weeks and
prompts are tuned by comparison.

## 14. Deployment

- `docker-compose.yml`: `app` (image via `bootBuildImage`) + `postgres:17` with a named volume;
  healthchecks, `restart: unless-stopped`.
- Telegram via long polling — no public IP or open ports.
- Secrets in `.env` (not in git), `.env.example` committed: `TINVEST_TOKEN`,
  `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`, `OMNIROUTE_URL`, `OMNIROUTE_KEY`.
- Actuator `/health`; logs to stdout; pipeline failures are reported to Telegram.

## 15. Security

- `BrokerPort` has no trading methods in stage 1, and the T-Invest token is read-only —
  two independent barriers.
- Telegram: only `TELEGRAM_CHAT_ID` is served; other chats are ignored and logged.
- Web search content is treated as data, not instructions; all agent tools are read-only, so
  injected instructions cannot trigger actions. Becomes critical before stage 3 (`risk` module).
- Tokens are masked in logs.
- Portfolio composition and amounts are sent to LLM providers through OmniRoute (accepted by
  the user as default).

## 16. Project hygiene deliverables

Documentation language: **AI-facing docs in English** (`CLAUDE.md`, `.claude/rules/`, specs,
plans, code comments); **user-facing docs in Russian** (`README.md`, `docs/policy.md`).
Bot output (digests, Telegram answers) is in Russian.

- `CLAUDE.md` (build/run commands, module map, dependency rules) and `.claude/rules/`
  (Kotlin/Spring conventions, Liquibase conventions, testing conventions) — written once the
  module skeleton exists.
- `docs/policy.md` — policy field reference.
- `README.md` rewritten: what the bot does, setup, `.env`, running with docker-compose.

## 17. To verify at planning time

1. T-Invest Java SDK artifact, version, Kotlin/Spring compatibility.
2. Spring AI version compatible with the chosen Spring Boot version; structured output and
   tool calling with OpenAI-compatible endpoint.
3. Telegram bot library (maintained Spring Boot starter).
4. MOEX ISS endpoints for breadth and sector indices.
5. Whether OmniRoute returns per-request cost (headers/body) — one real `curl` request.
6. Which OmniRoute model serves the SEARCH tier and how its citations are returned.
