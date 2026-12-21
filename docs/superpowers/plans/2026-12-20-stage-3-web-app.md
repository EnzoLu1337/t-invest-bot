# Stage 3: Telegram Mini App foundation

**Status: complete for this plan.** Authentication, read-only report routes,
the responsive shell, research view, sandbox observation section, and the
verified UI surface are implemented. The operational status view was delivered
in Stage 5 of the current product roadmap. Further filters, drill-downs and
charts belong to Stage 6. Use
`2026-12-21-current-roadmap.md` for current work.

## Goal

Provide a read-only HTTP contract for a future Telegram Mini App while keeping
the existing Telegram bot, broker boundaries and sandbox executor unchanged.
The web surface is disabled by default and authenticates every request with
Telegram Web App `initData` verified against the configured bot token and owner
chat ID.

## Delivery order (completed)

The five delivery steps below are complete for this plan. Future UI work is
tracked in Stage 6 of the current roadmap.

1. **Authentication**
   - Verify the Telegram HMAC-SHA256 `data_check_string`.
   - Reject stale, future, malformed, duplicated or tampered fields.
   - Accept only the configured owner user ID.
   - Keep the token and raw init data out of logs.
2. **Read-only API**
   - Add `GET /api/web/portfolio` behind `INVEST_WEB_ENABLED=false` by default.
   - Return sanitized account, money and position DTOs without broker account IDs,
     instrument UIDs, raw operations or provider payloads.
   - Read the existing local snapshot path only. The endpoint never triggers a
     broker refresh and never submits orders.
3. **Mini App shell**
   - Add a static or separately served client after the API contract is stable.
   - Use Telegram `initData` in the request header and render loading, stale and
     incomplete-data states explicitly.
4. **Report coverage**
   - Expose income, evaluation and research views through bounded read-only
     endpoints that reuse existing domain services.
   - Preserve the bot commands as a fallback and keep callback state server-side.
5. **Sandbox controls**
   - Add a separate, explicit UI route only after the read-only app is verified.
   - Keep sandbox writes opt-in and never expose real-account order methods.

## First slice status

- Telegram Web App authentication and unit coverage are implemented.
- The read-only portfolio controller and sanitized DTO contract are implemented.
- The static Mini App shell is implemented under `app/src/main/resources/static/web/`.
- Read-only income and recommendation-evaluation endpoints are implemented
  under `/api/web/income` and `/api/web/evaluation`, with bounded sanitized DTOs.
- The bounded research endpoint is implemented under `/api/web/research` and
  exposes only official MOEX headline titles and timestamps.
- The static shell renders income and evaluation summaries without HTML injection.
- The static shell renders the bounded MOEX headline list without HTML injection.
- The shell has section anchors for portfolio, income and evaluation plus a refresh control that reloads all three read-only reports with the signed header.
- Telegram startup registers a native chat-scoped Web App menu button only when
  `INVEST_WEB_ENABLED=true` and `INVEST_WEB_URL` is a trimmed HTTPS URL.
- The menu button payload and registration ordering have direct Telegram API and
  poller coverage.
- Spring wiring, Colima-backed Docker verification and a real AyuGram `/help`
  regression check are complete.
- The web property and all Web App API routes are disabled by default.
- The sandbox Mini App section is implemented after read-only verification.
  `GET /api/web/shadow` exposes bounded aggregate status and explicit owner-only
  `POST` actions import accessible sandbox accounts and reconcile orders. The
  browser deliberately has no manual order-submission route and no production
  broker method.
