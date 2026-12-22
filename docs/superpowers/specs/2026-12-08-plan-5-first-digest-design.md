# Plan 5: First evening digest

- **Date:** 2026-12-08
- **Parent design:** [Invest Bot Digest](2026-10-29-invest-bot-digest-design.md), §§6, 8–9, 12–19.
- **Baseline:** Plan 4 (`988b78b`). This document defines the first runnable slice; the parent design remains the roadmap for subsequent slices.

## 1. Scope and success

Produce a Russian Telegram digest from persisted snapshots, market observations, and policy check results. Confirm the entire path first with synthetic data and a fake decision provider and sender. The digest remains useful with no model. The scheduled issue is for weekday MOEX trading days at 19:15 Moscow time; the owner can request `/digest` on demand. This slice is read-only at the broker.

The model may explain what to watch among held instruments. No `BUY`/`SELL`, order or sizing fields, watchlist mutations, thesis or recommendation persistence, research, verified claims, `/digest fresh`, `/why`, or `/cost`. No free-text assistant. This slice never invents a prior recommendation when none exists.

## 2. Components and data flow

`stored inputs → FactSheet → decision port (optional) → validated DecisionSet or facts only → HTML parts → persisted delivery`

- **`domain`** owns the fact, decision, and run contracts and ports for model, calendar, persistence, and lock. No Spring or serialization dependencies.
- **`digest`** assembles `FactSheet` from existing collection and analysis read paths, orchestrates the run, validates model output, and renders HTML. `analytics` remains pure and supplies existing computations; it does not read repositories or policy files.
- **`storage`** owns the PostgreSQL lock, run/part persistence, and JSON representations. **`broker-tinvest`** supplies the read-only calendar. **`llm`** implements the decision port through Spring AI 2.0.x against the OpenAI-compatible OmniRoute endpoint.
- **`telegram`** handles the owner-only command and Telegram transport. **`app`** wires the scheduled trigger, recovery and feature gates. The delivery adapter uses the same allow-listed destination for commands and scheduled issues.

The established 19:05 collection job remains the producer of snapshots and market observations in this slice. `/digest` and the 19:15 job read stored data; neither recollects nor calls T-Invest portfolio RPCs. The calendar check is separate. Market collection that is still running at 19:15 does not hold up the digest: show available observations with their actual dates. This preserves Plan 4's collection behavior while testing the new run independently.

## 3. FactSheet and data quality

Build one immutable input per run using one clock reading, one policy load and one overrides load. Read active accounts alongside their latest stored snapshots so an active account without a snapshot is not silently lost. Use `PortfolioAnalysis` and `MarketOverview` for existing policy checks and market views rather than recalculate portfolio analytics in the digest. A run reuses its persisted facts after rendering, never mixes a newer snapshot into a delivery retry.

- **Portfolio:** account type, reported total and cash, compact holdings table (instrument ref, display label, quantity, value and currency, valuation time). Keep clean bond value and accrued interest separate when present. Do not label a broker snapshot price a confirmed last trade; carry price basis only when known. Show each account independently; no cross-account sum. DFA and empty accounts may be displayed but are not policy-eligible. A DFA entry with no catalogue match follows the existing display convention and cannot enter the model's instrument set.
- **Market and policy:** main-session MOEX index levels, key rate, FX, selected G-curve tenors, and the existing policy deviations per eligible account. Display missing feeds or dates explicitly. CBR rates have effective dates, not necessarily trade dates. Preserve `Ratio`/`Pp` semantics and format decimals only at rendering. For policy results based on incomplete valuations, warn that the checks are partial; do not assert that all limits passed.
- **Identity and provenance:** deterministic run-local `F1…` and `I1…` assigned after sorting by explicit stable keys (account ID, instrument UID, metric key and dimensions). `I<n>` identifies an instrument, not a ticker; accounts get their own local refs. Every model-addressable fact has a typed value and unit, source, and original observation timestamp or effective date. Record `fetchedAt` when the source already preserves it; leave it absent otherwise. A derived numeric fact names the existing calculation and references its inputs; results whose inputs are not carried in this slice may be displayed as code-rendered checks, not addressable evidence. Never use render time as a substitute for observation time.
- **Gates:** require a same-date snapshot for every active real account other than DFA, even if its last recorded snapshot was empty. Otherwise the digest cannot tell an empty account from one not refreshed by collection. An unresolved nonzero holding, missing price for a nonzero holding, failed consistency check, or missing valuation needed for policy also blocks the model. `totalChecked = false` alone is not failure: mixed currencies can still have complete valuation for policy. Use Plan 4's DFA exception. Exclude future-dated observations and report them as unavailable; a future-dated portfolio snapshot is unusable and blocks the model. Missing or invalid policy and invalid overrides also block the model, without exposing file errors. An absent optional overrides file is valid. A loaded draft is explicitly marked «Черновик политики» in both input and output and does not by itself block this commentary-only call. Missing market observations do not block portfolio commentary. If no usable current holdings are available, skip the call. Render stale snapshots under their actual date as «Последний сохранённый снимок», not as today's values. If no usable portfolio snapshot exists, show available market facts and a portfolio-unavailable notice.

## 4. Decision and rendering contract

Use a versioned subset of parent §9. No generic action enum with dormant trade values. Strict structured output is necessary but not sufficient; validation is independent of the provider.

| Field | Contract |
|---|---|
| `noMaterialChange` | Boolean; when true, changes and instrument watch entries must both be empty |
| `headline` | One or two short evidence-backed statements |
| `changes` | Up to five evidence-backed statements |
| `watch` | Up to three distinct held `I<n>` refs, each with a reason, a counter-argument, and explicit uncertainty |
| Statement | Nonblank Russian text (max 300 UTF-16 code units) and a nonempty list of current `F<n>` ids; deduplicate refs |

A numerical assertion in model text must use `[F<n>]` and list that ID in the statement evidence. The only literal digits allowed are in the exact instrument codes provided for that statement; dates and other numbers use fact refs in this slice. Reject unknown refs, malformed placeholders, missing evidence, unsupported fields or values, out-of-scope instruments, and oversized text. A watch reason must cite at least one fact scoped to that instrument; market evidence may supplement it. Instructions request observations and conditions to watch, no forecasts, trading advice, or imperative actions; the schema cannot carry orders or recommendations. Code cannot verify every prose inference, so all rendered model text lives in a clearly marked commentary section, distinct from the source facts.

Send at most one non-streaming request per new eligible run. No advisor, transport, or repair retries in this slice. Bound the encoded fact/policy payload to 64 KiB UTF-8; when it is too large, skip the model rather than silently removing required context. Cap the HTTP exchange at 2 minutes (owner revision 2026-12-14: infrequent, non-urgent requests may wait longer for non-streaming generation) and the decoded response body at 64 KiB; an over-limit response is a model failure. Use local refs instead of broker IDs, account numbers or names. No raw operations, credentials, raw config, research or tools. Use an explicit configured model and `X-OmniRoute-No-Cache: true`; a header capture test proves emission, not router behavior. Record prompt version, outcome and validated commentary; no raw provider request or response in logs or run storage in this slice. The real adapter defaults off and can be enabled only independently of schedule; a synthetic connectivity check must verify schema support on the configured route before enabling it with owner data. No substitute provider or model if it fails.

Render portfolio, market and policy values in code. Interpolate model placeholders in code, then HTML-escape the entire statement. For no-material-change output, say no material changes were identified; do not imply a comparison against stored recommendations. On a timeout, malformed or failed decision, or policy/data gate, retain all deterministic sections and add a short Russian reason why commentary is absent. Store warnings as typed codes, not service response bodies. Assemble balanced, independently renderable HTML parts of at most 4096 UTF-16 code units, including entity text and markup in that conservative bound. Truncate untrusted display fields before escaping; never cut inside an entity, tag, or surrogate pair. Store and reuse the exact ordered parts on retry.

## 5. Trigger and run rules

Moscow time throughout. `runDate` is the Moscow request date; a historical observation keeps its own date. No historical backfill delivery.

| Trigger | Behavior |
|---|---|
| Scheduled, 19:15 | Start `OFFICIAL` only for a verified weekday MOEX session with no reserved official slot. Recover an existing delivery separately; do not start a replacement. |
| Startup, 19:15 inclusive to 23:00 exclusive | First recover persisted delivery state. Apply the same calendar and official slot checks as the scheduled trigger before starting a missed issue. |
| `/digest` | Before 19:15, on weekends or unknown/nontrading days, or after a sent official issue: `PREVIEW`. From 19:15 to 23:00 on a verified trading day without an extant official issue: `OFFICIAL`. Resume/report an unresolved official issue rather than start a competing one. Requests at or after 23:00 are previews unless resuming or reporting an unresolved delivery. |

The manual cap is three new runs per Moscow date, counting failed manual runs; busy responses, resumes and status replies are not new runs. The official uniqueness constraint and admission logic both prevent duplicates. Only pre-render `FAILED` releases the official slot. `RENDERED`, `SENT`, `DELIVERY_UNKNOWN`, and `DELIVERY_FAILED` all retain it; a terminal delivery failure is reported rather than treated as an invitation to create a new official issue. After a known `SENT`, a new manual preview is an intentional new issue, labelled «Предварительная сводка». Before admitting a new manual run, recover or report any pending or ambiguous manual delivery for that date; a known permanent failure of a preview is terminal and counts toward the cap. Reply with status text only when no digest parts are being delivered; the generic command reply path never sends digest parts a second time.

Use `TradingSchedules` as the positive signal, not a guessed holiday calendar. A weekday, `isTradingDay`, and a usable main-session end at or before the scheduled time are required for an official issue. Unknown, contradictory or unavailable schedule data fails closed for official delivery; manual preview remains available. Check actual holiday, shortened and weekend coverage before enabling auto-run. No auto-run or missed-run catch-up by default; the existing collection schedule is unaffected. Telegram disabled means no admission or delivery from either trigger. Recovery of an admitted delivery does not need another calendar or model call.

## 6. Locking, persistence and delivery

Acquire one nonblocking PostgreSQL session advisory lock keyed by a digest namespace and Moscow run date, covering admission, state changes and each delivery attempt. Hold it on a dedicated physical connection that is closed on every exit, including failure; do not hold a database transaction over provider or Telegram I/O. If the date is locked, return «Сводка уже собирается». Take the same lock during recovery. Persist `digest_run` state with conditional updates, a unique eligible official slot per date, and `digest_message_part` rows keyed by run and ordinal. Persist facts, accepted model commentary or fallback reason, prompt version, and exact HTML parts before any sends. Bind delivery to a fingerprint of the configured bot and owner chat at render time, never to a token stored in the database. If either changes, do not send pending parts to the new destination or retry ambiguous parts; report delivery as blocked by configuration. Writes that change both a part and overall run status are atomic.

| State or outcome | Durable transition |
|---|---|
| New run | Commit `RUNNING` at admission; commit ordered parts as `PENDING` and run as `RENDERED` together. |
| About to send a part | Commit `IN_FLIGHT` before issuing exactly one request. Send parts in order. |
| Telegram returns success with `message_id` | Commit that part's `SENT` with its ID; set run `SENT` in the same transaction as the last part's confirmation. Confirmed parts are never sent again. |
| Telegram returns a verified rejection | A valid rate-limit rejection with `retry_after` returns the part to `PENDING` and persists the earliest retry time. Defer retries to a recovery sweep, without sleeping under the lock, up to one hour from the first attempt for the issue. Permanent rejections and expiry become `DELIVERY_FAILED`. No retry unless the adapter can prove non-acceptance; this first slice treats only a valid rate-limit response as retryable. |
| Connection failure, time-out, unparseable response, success without a usable ID, or crash with `IN_FLIGHT` | Mark the part and run `DELIVERY_UNKNOWN`; never resend it or send later parts automatically. Expose an owner-facing status pointing to the date, with no internals. |

The strict one-attempt send path for the digest is separate from normal command replies, which retain their current behavior. Startup and a periodic recovery sweep reconcile `IN_FLIGHT` immediately when the lock is available and resume eligible `PENDING` parts without rebuilding. A rendered issue not yet attempted can start delivery until 23:00 MSK on its run date if official, or until midnight if a preview; after that it becomes `DELIVERY_FAILED` without sending. An already attempted issue may finish within its one-hour retry window, even across midnight. A `RUNNING` row older than 30 minutes without rendered parts is marked `FAILED` under the lock; until then it is treated as in progress. No expiry can change an ambiguous part into a retryable one. A lost response may mean Telegram did send the part: avoiding duplication takes precedence over guaranteed delivery. No force-resend or manual reconciliation command in this slice.

## 7. Verification and rollout gates

1. Unit tests: stable IDs and units, dated stale and missing facts, policy states, critical and optional gaps, evidence validation, invalid schema and model text, escaping and balanced part splitting.
2. Synthetic pipeline: valid commentary, no material change, provider unavailable, critical partial input and disabled model. Assert code-rendered numbers and prove no provider call when gated. Independently exercise calendar, Moscow cutoffs, manual cap, owner whitelist and reuse of persisted parts.
3. PostgreSQL integration: Liquibase changesets; contention between distinct connections; official uniqueness; crash before render; crash after first confirmation; crash after committing `IN_FLIGHT`; known rate limit; no resend after ambiguity. HTTP adapter tests use canned Telegram, OmniRoute and calendar responses; no owner database or external services in tests.
4. Opt-in checks after local tests: confirm `TradingSchedules` coverage using calendar data only, and check structured output with a synthetic request against the configured OmniRoute route. No owner data or real Telegram message in automated verification. Passing these checks does not deploy anything or authorize enabling delivery or the model for owner data. The live Plan 4 check remains separate.

Parent design items deferred here: unified collection at 19:15, recommendation history and tracking, research/claims, full decision schema and risk/repair loop, raw prompt/response audit, provider cost controls, and fresh/manual research. Each can extend the same persisted run model without changing the read-only broker boundary.
