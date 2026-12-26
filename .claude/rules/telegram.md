---
paths:
  - "telegram/**"
  - "app/src/**/Telegram*.kt"
  - "app/src/**/DailyDigestConfig.kt"
---

# Telegram Bot API

Reference checked 2026-12-14 at https://core.telegram.org/bots/api (documentation, not a live bot check).

- `setMyCommands` defaults to global scope. Always supply `scope: {type: "chat", chat_id: ...}` for the owner. Chat-specific language overrides take precedence over the same scope without a language. `setChatMenuButton` without `chat_id` also changes the default. Neither method authorizes inbound requests.
- `sendMessage.reply_markup` accepts one markup object. `ReplyKeyboardMarkup.is_persistent` requests persistent display; `ReplyKeyboardRemove.remove_keyboard=true` removes the keyboard until sent again. An inline keyboard cannot also install or remove a reply keyboard in the same message.
- `CallbackQuery.from` identifies the clicker. The optional `message` identifies the source message, not a new user request. `message.date=0` marks an inaccessible message. Inline-only queries lack a verifiable source chat. Do not infer the chat from `chat_instance` or change global `callback_query_mode` to work around missing messages.
- `callback_data` is 1 to 64 bytes, not characters. Telegram warns the source message may have no button matching the received data. Validate against allowed actions and current state. Answer authorized queries with `answerCallbackQuery` using the query ID, even when no notification text is needed.
- `n1:dividend_details` and `n1:dividend_history` are corporate-only inline actions, not commands or persistent
  shortcuts. They read stored data; history must not read schedules. Only the main dividend action may refresh.
- `/portfolio` refreshes and shows a compact report. Consolidation is local, per currency-compatible
  same-date observed totals from reconciled real accounts excluding DFA. Never sum returns or missing totals.
  `/portfolio full` and inline-only `n1:portfolio_details` read the latest stored snapshots without live sync.
  They can be newer than the originating message. Keep the two paths distinct.
- Keep the review assessment and weekly screen diagnostic local to the archived report.
  Distinguish an opinion, a preview, a refused proposal, and a sized trade with verified
  account and instrument. Never infer trade terms on reload from a WATCH or an example lot.
- `/review latest` is read-only. Expand only cited values from that run's archived fact sheet for
  both Telegram and the web report. Validated headlines, changes and watch entries are independent
  of the decision count. Never derive action buttons, trade terms or recommendations from them.
  Review cards already identify the account and instrument. Keep decision prose qualitative.
  In validated text, distinguish a sentence-ending period after a cited code from a symbol suffix.
- Review check buttons are single use. Revalidate the run-bound alias and active account membership
  on click, including when the account was valid at button creation. Keep local IDs out of callback data.
  Both clients must resolve a unique account/instrument pair. Do not generate a generic one-lot
  command from a decision. A saved review cannot refresh the lifetime of a stale check.
  Bind the one-use action to the run, decision and replacement leg. Keep the final lot count,
  original UID, instrument terms and active account IDs on the server. Recheck them after sync.
  The Mini App passes only the opaque token in `X-Review-Check` and the selected route.
- Use the exact sent run and instrument for evaluation evidence and receipts. A sandbox account
  is distinct from the original account in the trade terms. Never look up a review by official
  ordinal. Only a verified official card may open the dated /why selector in the digest panel.
  A non-trading WATCH from a successful review may show directly cited account and peer
  facts separately from its own evidence. Require the exact archived decision, a direct
  reason for the target, matching account scope and unambiguous UID bindings throughout
  the dependency graph. For a legacy WATCH without a review report, require a single account
  and only direct instrument citations. Never attach comparison facts to a trade or show
  calculation inputs as cited WATCH evidence.
- `/income` period and report navigation is owner-only. Callback data carries opaque bounded in-memory tokens, never
  financial values. Resolve without reading; acknowledge the callback before rendering. View/page buttons reuse the
  same report snapshot until expiry. Like other commands, `/income` clears the previous `/check` draft. Callbacks
  within an existing income report must not edit or clear a newer check prompt. Keep custom date input as `/income DD.MM.YYYY DD.MM.YYYY`, not a free-text dialog state.
- Both manual and guided `/check` results can be interactive in the owner's private chat. A new check starts
  a new message. Keep details, pagination and maximum previews on the original snapshot without I/O. Editing
  quantity or price triggers a fresh check bound to the same account and instrument; keep all data out of callbacks.
- Only edit the current check message ID returned by our own `sendMessage`. Never use a callback's
  source ID as an edit target. A failed edit may send an already-rendered ordinary reply, never rerun the
  calculation or use the ordinary sender to deliver a digest.
- Private /why uses 1–3 for observations and 4–6 for accepted trades in proposal order.
  Skipped trade numbers remain empty. Resolve each number only within one fully delivered OFFICIAL
  digest. Without a date use the latest such issue, even if it has no commentary. Never fall
  back to a different date. Read facts from that archive and match previous observations by
  stored UID only. A WatchEntry is commentary and cannot establish a trade recommendation.
- Private /digest fresh shares ordinary manual receipts, admission and delivery recovery.
  It bypasses preview research reuse only. Never refresh the broker or bypass unknown delivery.
- DIGEST_MANUAL_CAP defaults to three admitted manual runs per Moscow day, including failures.
  Zero disables only this cap. Set it in the ignored Compose override for local development.
  Preserve receipt deduplication, pending delivery recovery and the independent OmniRoute cap.
  A manual DELIVERY_UNKNOWN blocks ordinary /digest admission for that Moscow date
  even with cap zero. Never retry ambiguous delivery or reset stored state for verification.
  Only the explicit owner-private /digest test with DIGEST_TEST_ENABLED=true can build
  a fresh marked PREVIEW after an unknown PREVIEW. Keep the same receipt namespace
  and cap. Never resume pending deliveries, bypass an unknown OFFICIAL, invoke the
  commentary model or advance rotation from this command.
- For unconfirmed strict sends, log only fixed failure categories, HTTP status and
  whether the network interceptor ran. This flag does not prove Telegram received a POST.
  Never log exception messages, response bodies, request URLs or recipient data.
  Allow at most one TLS reconnect on EOF or socket loss before the network interceptor
  runs. Share the original deadline and atomic one-POST guard. Keep OkHttp retries off.
  Do not reconnect on certificate errors or after entering the interceptor.
- Automatic admission may retry only before an official record exists. Check under the Moscow
  date lock, including FAILED, before the next provider call. Unknown calendars, busy dates and
  transient failures get up to three retries at least five minutes apart in the same window.
  Delivery recovery reuses stored parts independently. Keep daily HOLD/WATCH explanations
  separate from checked trade terms and never require a manual review to read the outcome.
- `DigestRunner` delivers stored parts in ordinal order. `digest_manual_request` uses `request_key` alone for conflict handling, not the run date. Preserve the existing message key namespace across releases and keep distinct request sources disjoint.
- Research actions are private-chat only. Keep watch mutations explicit, outside callback routing and free text.
  Resolve watch additions with unique supported UIDs, optionally narrowed by board. Do not reuse the board
  preference of `findInstrument` for the persistent watchlist. Guided `/check` owns text while awaiting input.
  Resolve shortcuts and guided input before running any question handler, including feed and report reads.
  Dividend questions use saved data only. Keep the refresh callback exclusive to explicit dividend actions.
  Route news questions through the same dispatch as `/news` to replace the offered article IDs and buttons together.
  Bind event and movement reviews to the latest report with opaque callbacks. Keep the saved code map
  and offered titles from both feeds fixed. Rank CBR links by matching event priority before general
  mentions. Keep CBR links outside the numbered MOEX buttons. Share MOEX article checks between
  reviews and defer them until acknowledgement.
  Only the explicit `/news events` command starts a separate event scan. Both event paths read
  stored financial changes only. Keep the weekly refresh on its own worker, also accessible through
  the private /news changes command or its acknowledged button. No portfolio, model or broker reads
  for this refresh.
- /news fundamentals and its acknowledged private button use the separate broker monitor. Use
  stored positions and watches only. Both event paths use the existing selection at report time
  and read saved broker changes without starting a collection. Never forward TTM figures to a model.
- Docker health checks do not prove Telegram connectivity. When polling fails, compare unauthenticated
  HTTPS requests to the root of api.telegram.org from the host and app. Compare the same
  address family. On 2026-12-17 host IPv6 returned 302 while host and Docker IPv4 had
  intermittent TLS EOF. A successful root request alone does not establish polling or delivery.
  Distinguish polling failures from reply failures. Never use a token in diagnostics.
  A temporary fixed-destination TCP relay on host loopback via host.docker.internal
  restored polling and PREVIEW SENT on 2026-12-19 with host IPv6 to api.telegram.org:443.
  Preserve the original HTTPS URL, certificate validation and destination fingerprint.
  Keep local transport tests time-limited, with no payload logging or public listener.
- Keep /deep and assistant questions private. Resolve shortcuts, guided /check text and
  deterministic questions before the assistant. Limit each question to 12 reads.
  Use only stored broker snapshots. A prior subject is usable only for a follow-up
  with one unambiguous resolved instrument. Re-resolve the symbol on every read.
  Keep only ten normalized exchanges in assistant_dialogue. Never replay a preview
  or a partially delivered digest as the latest official issue.
