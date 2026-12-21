# Mini App command parity specification

## Purpose

The Mini App exposes structured read-only views over the same stored investment
data used by Telegram. It must not silently acquire data, deliver a digest,
invoke an AI action or submit a sandbox order on page load.

## Command matrix

| Telegram surface | Mini App status | Planned surface |
| --- | --- | --- |
| `/portfolio` | Partial | Portfolio tab reads the stored snapshot. Refresh and full report are separate planned actions. |
| `/market` | Missing | Market tab with stored indices, FX, key rate and freshness. |
| `/news` | Partial | MOEX feed exists. CBR feed, filters and research actions are planned. |
| `/news fundamentals`, `changes`, `events`, `macro`, `rates`, `web`, `financials` | Missing | Allowlisted read-only research actions. |
| `/ideas` | Missing | Ideas and evidence tab. |
| `/watch`, `/unwatch` | Missing | Validated owner watchlist controls. |
| `/position` | Missing | Exact instrument and board position view. |
| `/why`, `/deep` | Missing | Bounded explanation and evidence views. |
| `/cost` | Missing | Redacted local AI ledger view. |
| `/evaluation` | Implemented | Aggregate quality and recommendation cards. |
| `/status` | Implemented | Operational state and source freshness. |
| `/shadow status` | Implemented | History, execution quality, P&L and freshness. |
| `/shadow import`, `/shadow reconcile` | Implemented | Explicit buttons in Sandbox. |
| `/shadow submit` | Deferred | Requires a separate confirmation, idempotency and audit design. |
| `/digest` | Missing | Latest persisted digest view. Delivery remains Telegram-owned. |
| `/calendar` | Missing | Calendar view with bounded date range. |
| `/income` | Partial | Summary, ranges and instrument gaps exist. Category, daily, monthly and pagination views are planned. |
| `/dividends` and detail/history views | Missing | Structured payout and schedule views. |
| `/check` | Telegram-only | Interactive deal checker stays in Telegram. |
| `/menu`, `/help`, `/hide`, `/cancel`, `/start` | Telegram-only | Navigation and dialog controls stay in Telegram. |

## Safety rules

- Every endpoint requires authenticated Telegram Web App init data.
- Every source URL is generated or allowlisted server-side.
- Missing, stale, partial and unavailable data remain explicit in the response.
- The first parity release adds no production trading endpoint and does not add
  automatic sandbox submission.
