# Mini App remaining functionality transfer plan

## Goal

Move the remaining useful read-only Telegram functionality into the Mini App
without adding production trading, automatic broker calls on page load or raw
unverified text to AI requests. Each slice must deliver a complete API, UI,
test and release result in a separate commit.

## Current boundary

The transfer slices in this plan are complete through the parity closure
commit. The Mini App now exposes the stored portfolio, market snapshot,
calendar and dividends, income categories and pagination, recommendation
evaluation, MOEX research with source filters, Ideas, Watchlist, Position,
Assistant, AI cost, persisted digest, Sandbox observation and operational
status. Portfolio, market and calendar have explicit owner-triggered refresh
jobs with progress states and cooldowns.

The remaining explicit boundaries are the following.

- Research actions use the same bounded providers as Telegram. When an optional provider is absent or fails, the UI returns explicit `UNAVAILABLE` or `PARTIAL` state.
- Navigation dialogs remain Telegram-only. `/why`, `/check` and `/deep` are available in the Mini App with explicit read-only or policy-check boundaries.
- `/shadow submit`, production trading and all broker writes remain deferred
  to Stage 8.

Production broker access stays read-only. Sandbox submission, production
trading and Telegram-only dialog controls are outside this plan.

## Delivery rules for every slice

1. Inspect the current service and repository contract before changing a web
   adapter.
2. Add a failing test for the new response or state transition first.
3. Keep Telegram and Mini App adapters separate while reusing the same saved
   domain data and deterministic analysis services.
4. Require Telegram Web App authentication on every route.
5. Keep `FRESH`, `STALE`, `PARTIAL`, `INCOMPLETE`, `UNAVAILABLE` and `DISABLED`
   explicit. Missing evidence must not become zero or an empty successful
   result.
6. Do not fetch a broker, market provider, AI model or digest delivery service
   during page load.
7. Run focused tests, `git diff --check`, JavaScript syntax checks and the
   applicable Gradle build before each commit.
8. Push each code commit separately. Wait for CI, publish its immutable image,
   create and verify a PostgreSQL backup, deploy through the tracked Compose
   contract and run health, readiness, public Mini App and authenticated route
   smoke checks.
9. Record the source commit, image, backup, smoke result and any unavailable
   route in `HANDOFF.md`.

## Slice 0 — refresh the parity contract

Make the command matrix match the deployed implementation before adding more
features.

- Mark Market, Evaluation, Status and Sandbox as implemented.
- Mark Calendar and Dividends as basic structured views with advanced UI still
  pending.
- Mark Ideas, Watchlist, Position and Digest according to their current
  backend behavior.
- Keep Telegram navigation controls and `/shadow submit` explicitly deferred.
- Add this plan to the current roadmap and handoff.

Acceptance means no plan or matrix claims a UI surface exists when it only has a
stub route. Every command has one of `implemented`, `partial`, `unavailable`,
`disabled`, `Telegram-only` or `deferred`.

## Slice 1 — Ideas, Watchlist and Position

Close the largest visible gap between the Telegram bot and the Mini App.

### Backend

- Add a stored `WebIdeasSource` over the existing ideas and lifecycle data.
- Expose bounded candidate cards with instrument, score, reasons, evidence
  freshness, policy state and missing-data explanations.
- Add a stored `WebWatchlistSource` for current entries and lifecycle state.
- Wire owner-authenticated add and remove actions to the existing watchlist
  service. Actions must be explicit button clicks and idempotent.
- Add a `WebPositionSource` that resolves an exact instrument and optional
  board against the saved portfolio snapshot, including account, quantity,
  market value, average cost when available, P&L state and snapshot age.

### UI and tests

- Replace generic unavailable cards with Ideas and Watchlist sections.
- Add instrument, asset-class and status filters.
- Add a position search form and a detailed instrument card.
- Show policy blocks, stale data and unresolved identity as visible states.
- Test candidate identity, evidence mapping, watchlist authorization,
  idempotency, exact UID resolution, ambiguous ticker, wrong board and stale
  snapshots.
- Run browser smoke for filters, detail expansion and rejected watchlist input.

Commit `Connect Ideas, Watchlist and Position to Mini App`.

## Slice 2 — Assistant, AI cost and latest digest

- Add a structured assistant response with answer state, bounded facts, source
  references and policy blocks. Keep the question limit and do not send raw
  unverified news.
- Add cost data with daily request count, token totals, cost, limit, remaining
  budget and ledger freshness.
- Read the latest persisted digest parts with delivery state, generated time,
  source freshness and partial failures. Delivery remains Telegram-owned.
- Add the Assistant form, AI cost card and persisted digest section.
- Test request bounds, ledger redaction, daily limits, digest ordering and
  empty or partial states. Browser smoke must prove page load makes no AI call.

Commit `Add Assistant cost and digest views to Mini App`.

## Slice 3 — Advanced calendar, dividends and income

- Add validated account, instrument, asset-class, status, date and page
  parameters.
- Return separate summary, details, history, days and months projections with
  coverage, revisions, estimate basis, credit match and booked-income reasons.
- Extend income with categories, daily rows, monthly rows, pagination and
  instrument-level gap reasons.
- Add date, account, instrument, asset-class and status filters, expandable
  dividend history and daily/monthly income views.
- Test Moscow date bounds, pagination, account isolation, identity, revisions,
  cancellation, unmatched credit and incomplete estimates.

Commit `Complete calendar dividends and income views`.

## Slice 4 — Research and source coverage

- Add read-only sections for fundamentals, corporate events, macro, rates,
  financials and issuer changes where saved repositories exist.
- Generate or allowlist URLs server-side and distinguish unavailable, stale,
  partial and verified sources.
- Add source, instrument, event-type and freshness filters with publisher,
  timestamp and verification state.
- Test URL allowlists, source identity, freshness and partial providers.

Commit `Expand Mini App research coverage`.

## Slice 5 — Safe manual refresh

- Add explicit owner-authenticated endpoints for market sync, portfolio sync
  and corporate calendar refresh where the existing jobs are safe to invoke.
- Use one admission lock per job, bounded execution time, cooldowns and a
  visible job ID.
- Return `QUEUED`, `RUNNING`, `SUCCESS`, `PARTIAL` or `FAILED` with timestamps
  and source warnings.
- Add separate Market, Portfolio and Calendar controls with confirmation,
  progress, cooldown and partial-failure display.
- Keep the global reload button as a saved-data reload. Do not add trade or
  sandbox submission paths.
- Test owner authorization, duplicate-click idempotency, cooldowns, timeout,
  failure and partial-source mapping.

Commit `Add safe owner refresh controls to Mini App`.

## Slice 6 — Final parity and release closure

- Reconcile the command matrix with every implemented route and UI action.
- Add full browser smoke for all tabs, filters and explicit states.
- Run CI, release contract checks, migrations, backup verification,
  health/readiness, public smoke and authenticated route checks.
- Recheck Telegram reference commands and update `HANDOFF.md` with exact
  commits and deployment evidence.

Acceptance means all remaining gaps are either implemented, explicitly
unavailable, Telegram-only or deferred by the Stage 8 trading boundary.

## Excluded from this plan

- `/shadow submit`.
- Production trading and automatic trade execution.
- Production broker write access.
- Replacing Telegram-only dialog controls with unsafe web mutations.
