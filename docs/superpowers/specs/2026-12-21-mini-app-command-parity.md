# Mini App command parity specification

The Mini App exposes structured, authenticated views over the same saved data
used by Telegram. Page load is read-only. It does not collect broker data,
deliver a digest, call an AI model or submit a Sandbox order.

## Current command matrix

| Telegram surface | Mini App status | Notes |
| --- | --- | --- |
| `/portfolio` and `full` | implemented | Stored portfolio, filters, position details and explicit refresh controls |
| `/market` | implemented | Stored indices, FX, key rate and freshness |
| `/news` | implemented | MOEX headlines, canonical links and source/freshness filters |
| `/news fundamentals`, `changes`, `events`, `macro`, `rates`, `web`, `financials` | implemented | Explicit action buttons invoke the same bounded ResearchCommand providers. Optional provider absence remains `UNAVAILABLE` |
| `/ideas` | implemented | Candidate state, policy and research timestamps |
| `/watch`, `/unwatch` | implemented | Owner-authenticated, idempotent explicit actions |
| `/position` | implemented | Exact ticker and board lookup with ambiguity and staleness states |
| `/why` | implemented | Saved official-digest explanation with facts, counterargument, uncertainty and policy blocks |
| `/deep` | implemented | Assistant form exposes the deep analysis mode with the same bounded question limit |
| `/cost` | implemented | Redacted local ledger, token totals, daily limit and remaining budget |
| `/evaluation` | implemented | Recommendation quality, history and Sandbox execution result |
| `/status` | implemented | Operational freshness, synchronization and warnings |
| `/shadow status` | implemented | History, execution quality and P&L |
| `/shadow import`, `/shadow reconcile` | implemented | Explicit read-only observation actions |
| `/shadow submit` | deferred | Requires a separate confirmation, idempotency and audit design |
| `/digest` | implemented | Latest persisted digest parts. Delivery remains Telegram-owned |
| `/calendar` | implemented | Date, account, instrument and status filters, coverage and revisions |
| `/income` | implemented | Date range, categories, pagination, account/instrument/class/status filters and gap reasons |
| `/dividends` and detail/history views | implemented | Summary, details and history with estimate basis, credit match and booked income |
| `/check` | implemented | Explicit authenticated policy check with BUY/SELL, lots, price and no submission |
| `/menu`, `/help`, `/hide`, `/cancel`, `/start` | Telegram-only | Telegram navigation and dialog controls |

## Manual refresh contract

`POST /api/web/refresh/portfolio`, `market` and `calendar` are explicit
owner-authenticated actions. They use a single admission lock, a 30-second
cooldown and return `QUEUED`, `RUNNING`, `SUCCESS`, `PARTIAL`, `FAILED` or
`UNAVAILABLE`. `GET /api/web/refresh` returns the last job. The legacy
`POST /api/web/portfolio/refresh` route delegates to the same service when it
is wired and otherwise returns `DISABLED`.

## Safety rules

- Every endpoint requires authenticated Telegram Web App init data.
- URLs are generated from fixed server-side allowlists.
- Missing, stale, partial, incomplete and unavailable data remain explicit.
- Production broker access remains read-only. No Mini App route submits an order.
- Raw texts and unverified headlines are not sent to the AI context.
