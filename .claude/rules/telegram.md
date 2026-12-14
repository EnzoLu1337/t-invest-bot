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
- Both manual and guided `/check` results can be interactive in the owner's private chat. A new check starts
  a new message. Keep details, pagination and maximum previews on the original snapshot without I/O. Editing
  quantity or price triggers a fresh check bound to the same account and instrument; keep all data out of callbacks.
- Only edit the current check message ID returned by our own `sendMessage`. Never use a callback's
  source ID as an edit target. A failed edit may send an already-rendered ordinary reply, never rerun the
  calculation or use the ordinary sender to deliver a digest.
- `DigestRunner` delivers stored parts in ordinal order. `digest_manual_request` uses `request_key` alone for conflict handling, not the run date. Preserve the existing message key namespace across releases and keep distinct request sources disjoint.
