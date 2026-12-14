# Plan 6.0: Telegram navigation and guided trade checks

## Goal and scope

An owner should be able to find every available report, move between related reports and check a hypothetical trade without memorizing slash commands. Preserve the existing text commands, financial calculations, broker read-only contract and strict digest delivery. This is a Telegram interface change, not a new account selector, report redesign, trade execution feature or data collection job.

## Navigation

Use native controls rather than a Web App. A command list alone does not help with arguments or guide the next action after a long report. A reply keyboard alone cannot distinguish a tap on an obsolete check prompt from an answer to the current step. Combine a persistent reply keyboard for frequent actions, scoped Telegram commands for discovery when the keyboard is hidden, and inline buttons for context and stateful choices.

`/start` and `/menu` install the compact persistent keyboard (`resize_keyboard` and `is_persistent` true, not one-time). The message says how to open `/help` and tap `/hide` to remove it. `/hide` sends `ReplyKeyboardRemove` and names `/menu` to restore it. `/help` describes enabled actions, including manual check syntax, without changing keyboard visibility. Ordinary reports and check prompts never reinstall a hidden keyboard. No unsolicited startup message.

| Left | Right |
| --- | --- |
| 💼 Портфель | 📊 Рынок |
| 📰 Сводка | 📅 Календарь |
| 💰 Доходы | 💵 Дивиденды |
| 🧮 Проверка | ⚙️ Меню |

Use two columns to keep Russian labels readable. Reuse the same label and icon for an action across surfaces so owners can scan for familiar actions without relying on color. Remove unavailable actions before grouping into pairs. No empty rows, placeholder actions or dead ends.

A single Telegram action catalogue provides stable tokens, Russian labels and descriptions, command names without slash for Telegram, and contextual destinations. Filter by actual handler availability: `DigestCommand` enables the digest independently of automation and commentary; `CorporateCommand` enables all three corporate pages. `/start` aliases `/menu`; publish the enabled reports, `/check`, `/menu`, `/help`, `/hide` and `/cancel`. Keep `/start` supported without a duplicate menu entry. Recognize exact keyboard labels and existing case-insensitive slash commands with optional bot suffix. Preserve existing argument checks. Never interpret arbitrary callback strings as command text.

Register with `setMyCommands` once on poller startup, off the Spring startup thread, only for the configured private owner chat (`scope.type=chat`, explicit `chat_id`, no language override). No global fallback, no bot-wide settings changes. A failure logs a sanitized warning and polling continues. The next restart refreshes the list. Existing language-specific overrides can take precedence. Disabling Telegram makes no API calls. Do not send names, tickers or portfolio data in registration.

## Related reports

| Source | Destinations in order, filtered by availability |
| --- | --- |
| Portfolio | Income, dividends, calendar, digest |
| Market | Portfolio, digest |
| Digest | Portfolio, market, calendar, income |
| Calendar | Dividends, income, portfolio |
| Dividends | Calendar, income, portfolio |
| Income | Dividends, calendar, portfolio |
| Check result | New check, portfolio |

Show a menu action when a report has no remaining destinations. Inline actions produce a new reply, leaving earlier evidence readable. A portfolio action still requests a live sync and may save a snapshot; corporate reports and market overview use stored data. Explain the distinction in help. For ordinary replies, split HTML as today and attach markup only to the last part. Each `sendMessage` carries at most one markup object. Do not add a separate navigation message.

## Input and authorization

`TelegramPoller` keeps sequential processing and explicitly requests `message` and `callback_query`. Extend `TelegramApi` and its kotlinx DTOs for optional markup, registration and callback acknowledgement. The router returns HTML with optional typed markup, or no ordinary reply for separate delivery. Keep compatible text entry points for current callers, backed by the same actions.

- Check the configured chat before any command, state access or reply. New interactive features require the private owner chat. Retain the existing chat allowlist and legacy text-only behavior for a configured non-private chat, without starting a shared wizard, registering a group menu or attaching controls there.
- For callbacks require a nonempty query ID, accessible positive-ID source message with positive date, private chat matching the configured ID, and `from.id` matching that owner. Reject missing, inline-only, inaccessible, mixed or foreign origins without acknowledgement or business work. Never use `chat_instance` as authority.
- For an authorized query, check the exact versioned action against enabled destinations or the current wizard's issued choices. Use 1 to 64 UTF-8 bytes per payload. No arbitrary arguments, financial amounts, UIDs, account IDs or ticker text in callback data. Answer promptly via `answerCallbackQuery` before expensive work. Invalid, stale or disabled choices get a brief Russian notice and no business action. A failed acknowledgement must not cause another dispatch or prevent a valid action.
- Consume ignored updates and isolate failed registration, acknowledgements, command handling and sending. Keep long-poll backoff and ordinary send retries for Telegram 429 only. Do not leak JSON diagnostics, raw API descriptions, tokens, user text or callback data into logs or replies. Preserve existing safe error messages and HTML escaping.

## Guided `/check`

The keyboard action and `/check` without arguments start a new check. `/check buy SBER 10 275` and other supported manual forms still run directly. No order placement or extra confirmation that suggests a trade will be submitted.

| Step | Choices and validation |
| --- | --- |
| Side | «Покупка» or «Продажа». Explain this is a calculation only. |
| Ticker | Suggest up to six distinct, valid tickers from stored positive positions on the largest eligible stored account, sorted by ticker. Omit ambiguous UID mappings. Accept a typed ticker directly; «Другой тикер» opens a text prompt. If no suggestions or storage is unavailable, ask for typed input. |
| Lots | Offer 1, 5, 10, 20 or direct input. «Другое количество» opens a text prompt. Require a positive `Int`, not a piece count. |
| Price | «Последняя цена» leaves price absent for `broker.lastPrice`. «Указать цену» opens a text prompt. Accept positive decimal input with a dot or a single decimal comma in the wizard. Explain percent of nominal for bonds and currency per unit otherwise. |

Show the choices already made on subsequent prompts. Include «Назад» from the second step onward and «Отмена» at every step. Back from explicit text entry returns to the corresponding choices; otherwise return one step and discard downstream answers. `/cancel` clears the draft even without buttons. An unrelated recognized command or report action ends the draft; restarting `/check` replaces it. Invalid input stays on the same step with a specific correction. Each text field accepts exactly one value, never additional command arguments.

Maintain one in-memory draft on the owner poller, with an injected `Clock` and ten minutes of inactivity allowed. At ten minutes discard on next access. Use a fresh opaque random prompt token on every transition, including back and retries. Match only issued choices for that token; use indices for ticker suggestions. Expired, replayed and pre-restart buttons cannot change a newer draft. Show how to restart. Free text outside a draft never triggers a calculation. Clear state before evaluating a valid final answer, including when evaluation fails. No database or background cleanup task.

Share `CheckParser` field validation between both paths, normalize decimal commas only for guided input and keep `BigDecimal`. Use `PortfolioSync.latestStored()` and the existing eligibility rule for suggestions; do not query broker or market while collecting answers. Suggestions fill only the ticker field, not a binding account or instrument identity. `CheckService` still resolves the instrument and chooses the largest eligible account after live sync. Execute the same service and `CheckRenderer` once at completion, preserving policy blocks, non-held candidate handling and safe rejections. An unknown but well-formed ticker is resolved only at that point.

## Digest invariants

Keep the original `digest-command-v1` hash of destination and incoming message ID for `/digest` and its reply-keyboard equivalent. For an inline action hash `digest-callback-v1`, destination and `CallbackQuery.id`, separated by newlines. Never substitute the source bot message ID. Both feed `DigestRunner.manual` and the existing durable request receipt. A redelivery of the same query cannot reserve a second run, call the provider again or resend a part. Distinct intentional taps have distinct IDs and share the existing cap of three new manual runs per Moscow day. Preserve busy, waiting, duplicate, failure and unknown-delivery behavior.

Pass a transport-neutral final-part flag from `DigestRunner` through `DigestSender`, based on the last stored ordinal, including recovery. `StrictTelegramDelivery` adds currently available inline destinations only to that final POST. Supply the available destinations from app wiring without depending on `CommandRouter` from the sender (the router depends on the runner). Keep all Telegram markup types out of `domain` and `digest`.

Do not change the destination fingerprint, stored HTML, archive schema, provider bytes, timing, one-attempt HTTP policy or existing handling of explicit 429 deferral. No `sendMessage` fallback, separate footer, retry without buttons or post-delivery edit. Recovery uses persisted HTML and static navigation only, never reloading portfolio, calendar or model. The keyboard may reflect different enabled actions after a restart; the archived report does not change.

## Verification and release boundary

1. Mock Bot API requests for scope, all markup forms, exact callback decoding and acknowledgements, payload byte bounds, 429 and error redaction. Verify startup failure does not stop polling or send a greeting.
2. Exercise optional feature combinations across help, registration, keyboard and inline actions. Test foreign senders, wrong chats, missing or inaccessible messages, invalid actions, stale buttons, acknowledgement failure, offsets and multipart output.
3. With fixed clocks and synthetic snapshots test manual and guided equivalence, both sides, invalid and injected fields, decimal precision, empty and ambiguous holdings, back, cancel, expiry, replacement, restart and duplicate final taps. Assert no premature financial calls.
4. Exercise repeated callback IDs, message/callback namespace separation, shared cap and restart recovery with synthetic PostgreSQL. Verify the last part alone carries buttons through a loopback strict sender, including single-part delivery. Confirm no second delivery path or additional model call.
5. Update Russian README and Spring wiring tests. Run module tests, full offline build and opt-in boot jar smoke with disposable PostgreSQL. No live Telegram registration, owner database access, external provider calls, deployment, merge or commit without separate authorization.

Bot API reference: [keyboard](https://core.telegram.org/bots/api#replykeyboardmarkup), [callback query](https://core.telegram.org/bots/api#callbackquery), [command scope](https://core.telegram.org/bots/api#botcommandscopechat), [command registration](https://core.telegram.org/bots/api#setmycommands).
