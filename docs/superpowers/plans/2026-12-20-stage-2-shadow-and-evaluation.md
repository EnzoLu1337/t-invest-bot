# Stage 2: shadow portfolio and recommendation evaluation

**Status: complete.** This historical project Stage 2 is implemented through
the deterministic evaluation report, sandbox planning and executor, persisted
receipts, reconciliation, execution-quality aggregates, and the authorized
live sandbox smoke. It is separate from Stage 2 of the current product roadmap,
which is structured AI-context expansion. Use
`2026-12-21-current-roadmap.md` for current work.

## Objective

Use official Stage 1 recommendations to build a shadow portfolio and measure recommendation quality without touching the real account.

Stage 2 has two separate boundaries:

1. deterministic evaluation from stored recommendations and market history;
2. sandbox execution through an explicit write-capable broker port.

The first boundary must remain useful when the sandbox is unavailable. The second boundary must target only accounts marked `SANDBOX_SHADOW`, reject real accounts, and require a persisted idempotency key for every order attempt.

## Delivery order (completed)

All six delivery steps below are complete. They are retained as the historical
implementation sequence.

1. Add pure forecast and signal evaluation over stored reference prices, benchmark values and dated closes.
2. Add a read-only evaluation report and Telegram command backed by synthetic integration coverage.
3. Add a shadow-order plan that converts accepted BUY/SELL recommendations into idempotent sandbox intents. The plan itself must not submit orders.
4. Add the T-Invest sandbox adapter and an explicit disabled-by-default executor. Verify with a fake gRPC service before any disposable sandbox call.
5. Reconcile sandbox operations, persist fills, and include execution slippage and benchmark-relative results in evaluation reports.
6. Run a real sandbox smoke test only after the owner explicitly enables the sandbox route. Keep real-account and production routes unchanged.

## Evaluation rules

- Forecast quality uses the recommendation reference price and the first available market close on or after the calendar horizon date.
- Benchmark quality uses the same endpoint and the benchmark value captured at issue.
- BUY and SELL use signed returns so a successful SELL benefits from a falling price.
- Trigger quality uses execution price when a fill exists, otherwise the first confirmed trigger price.
- Missing endpoint, benchmark or price evidence yields `PENDING` or `INSUFFICIENT_DATA`, never zero.
- Reports show sample size and missing-data counts beside every aggregate.

## Verification gates

- Pure analytics tests cover BUY, SELL, pending horizon, missing benchmark and trigger-without-fill.
- Storage integration tests verify recommendation joins, duplicate suppression and date cutoffs.
- Telegram tests use synthetic rows and never print account identifiers or broker payloads.
- Sandbox tests reject `REAL` accounts and duplicate idempotency keys before any gRPC call.
- Docker and AyuGram checks happen only for the read-only report until sandbox execution is explicitly enabled.

## Deferred Stage 1 backlog

See `2026-12-20-stage-1-followups.md`. Those items stay separate from Stage 2 scope and are reviewed after the main stages.
