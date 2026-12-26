# Current product roadmap

This document is the authoritative status map for the current investment-bot
roadmap. Historical implementation plans retain their original checklists and
are not active task lists. Runtime evidence belongs in
[`HANDOFF.md`](../../../HANDOFF.md).

## Local audit follow-up for stages 1–7

[Recommendation integrity and reporting](2026-12-26-recommendation-integrity.md)
tracks the post-baseline audit of `b3f49ca`. A1–D7 cover sandbox eligibility, price
units, publication, evaluation, income, controls and diagnostics. Local verification
is recorded in [the handoff](../../../HANDOFF.md). Deployment and read-only
historical reconciliation remain separate. E1–E3 are optional future increments.
The items below describe delivered baseline features, not audit clearance.

## Active follow-up for stages 2–6

[Review, income and data quality](2026-12-26-review-income-and-data-quality.md) is implemented locally.
The work covers run-bound identities, review validation and status, period results,
weekly selection, source diagnostics and explanations for one sent issue.
Local test evidence and the remaining post-release observations are recorded in
[`HANDOFF.md`](../../../HANDOFF.md). Deployment remains a separate owner action.

## Stage 1 — sandbox observability

**Status: complete.** The Mini App and bot observation surfaces now cover the
bounded sandbox order history, `planned`/`filled`/`partial`/`rejected`/`unknown`
statuses, requested and executed lots, fill ratio, adverse slippage,
recommendation-run links, realized and unrealized P&L, and explicit
`FRESH`/`STALE`/`UNAVAILABLE`/`NO_ACCOUNT`/`DISABLED` states. Missing cost basis
and incomplete results remain explicit. Manual order submission is absent from
the Mini App. The live sandbox account was checked through the bot and the
Mini App without submitting an order.

Evidence is recorded in `HANDOFF.md` and covered by
`ShadowPortfolioMetricsTest`, `ShadowExecutionQualityTest`,
`WebShadowPortfolioMappingTest`, and the static Mini App tests.

## Stage 2 — AI context expansion

**Status: complete.** `DecisionRequest` now carries a bounded structured
context with sandbox freshness, positions, requested and executed lots, fill
ratio, adverse slippage and recommendation-run links. It also includes prior
recommendation outcomes, risk profile, horizon, contribution plan, liquidity
limits, structured corporate events, selected issuer-report facts, and policy
block codes. Missing sandbox data stays explicit as `DISABLED`, `NO_ACCOUNT`,
`FRESH`, `STALE`, `UNAVAILABLE` or `INCOMPLETE`. The OmniRoute payload uses
prompt/schema version `digest-decisions-v8`. Broker account identifiers, raw
text and unverified news must stay local. The candidate projection still needs
the isolation work in the active follow-up.

The context is assembled in `DigestInput.modelRequest()` and wired into the
scheduled digest in `DailyDigestConfig`. It is bounded to 50 positions, 30
executions, 30 outcomes, 40 corporate events, 30 issuers and 50 policy blocks.
Focused digest and LLM tests pass. Docker-backed app integration tests pass in
the local Colima/Testcontainers environment when the Docker socket system
property and socket override are supplied.

## Stage 3 — full recommendation report

**Status: complete.** The shared evaluation contract now exposes one bounded
card per official recommendation with instrument and action, thesis and
valuation, supporting facts and sources, counterargument, uncertainty,
horizon, entry and cancellation conditions, position sizing, maximum budget,
policy constraints, current lifecycle status, and linked Sandbox execution
results. The same cards are rendered by Telegram `/evaluation` and the Mini
App Evaluation section. Blocked, expired, triggered, executed and Sandbox
statuses remain explicit. No broker write path was added.

## Stage 4 — recommendation quality evaluation

**Status: complete.** Each evaluated recommendation now exposes directional
return, benchmark return, excess, hit result and maximum path drawdown. The
aggregate view includes hit rate, average excess, average drawdown, separate
BUY/SELL slices, share/bond/fund slices, and pending or incomplete counts.
Recommendation cards carry version numbers and a bounded version history.
Telegram `/evaluation` and the Mini App expose the same aggregate and
per-recommendation quality data. No broker write path was added.

## Stage 5 — daily operations

**Status: complete.** The operational status contract reports portfolio and
market-data age, last delivered digest time, collection and digest scheduler
state, bounded partial-source warnings, research freshness, sandbox executor
state and the local daily AI call limit. Telegram exposes the private `/status`
command with warnings, and the Mini App exposes the same data in its Status
section. No production write path was added.

## Stage 6 — Mini App development

**Status: complete.** The responsive tabbed shell now provides Portfolio,
Income, Evaluation, MOEX News, Sandbox and Status sections. Portfolio
positions can be filtered by account, instrument, class and status. Instrument
details, expandable recommendation history, dedicated Sandbox analytics,
value/P&L/execution charts and source-freshness details are available in the
Mini App. The mobile bottom navigation and read-only design remain intact.
The Stage 6 changes are deployed and externally verified with the Stage 7
release.

The command-parity follow-up is implemented in separate authenticated
read-only endpoints and navigation. Market uses the stored `MarketOverview`,
news exposes canonical source metadata and filtered sections, income has
bounded category/view/page parameters, and Calendar and Dividends read the
saved `CorporateCalendar` through structured DTOs with coverage and revision
metadata. Ideas, Watchlist, Position, Assistant, Cost and Digest expose their
stored contracts. Portfolio, market and calendar have explicit owner-triggered
refresh controls with admission, cooldown and job states. Some research
sections deliberately return `UNAVAILABLE` when no saved structured provider
exists. `UNAVAILABLE`, `PARTIAL`, `INCOMPLETE` and `DISABLED` remain explicit.
`/shadow submit`, production trading, and Telegram-only controls remain
deferred by design. The immutable deployment and public shell smoke are
recorded in `HANDOFF.md`. The execution plan is
[`2026-12-21-mini-app-command-parity.md`](2026-12-21-mini-app-command-parity.md).
The remaining transfer plan is
[`2026-12-21-mini-app-remaining-transfer.md`](2026-12-21-mini-app-remaining-transfer.md).

## Stage 7 — release reliability

**Status: complete.** The tracked `docker-compose.release.yml` requires an
immutable `INVEST_IMAGE` and keeps the application config read-only. CI runs a
boot-jar migration/readiness smoke, validates the release Compose contract and
checks the release scripts. `scripts/release-smoke.sh` verifies health,
readiness and the Mini App shell. `scripts/verify-postgres-backup.sh` checks a
PostgreSQL custom-format archive. OmniRoute routes default off with an
explicit daily call limit, and the operator sequence is recorded in
`docs/release-checklist.md`. The release was deployed with immutable image
`sha-b5c6342`, backed up before rollout, and externally verified. The follow-up
MOEX compatibility and operational-status fixes were also deployed and
confirmed through Telegram `/status`; production trading remains read-only.

## Stage 8 — real trading preparation

**Status: not started.** Production remains read-only. Any future trading work
requires a separate trading policy, manual confirmation, kill switch, daily and
position limits, duplicate-order protection, dry-run, audit, reconcile/rollback,
and explicit owner approval.
