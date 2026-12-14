# Secrets

- Secrets come only from environment variables (`.env`, git-ignored). `.env.example` lists every variable the owner
  sets; secret values (tokens, chat id, passwords) are empty or placeholders. `DB_URL` is not listed:
  `docker-compose.yml` sets it, and its `environment` overrides `env_file`. Never create, overwrite or print `.env`.
- The T-Invest token is read-only in stage 1.
- Tokens never reach logs or exception messages: property classes override `toString()`; the Telegram client drops
  transport messages (the URL contains the token), raw API descriptions, decoder diagnostics and exception causes.
  Log only sanitized `TelegramException` details, never the underlying `RestClientException` or callback payload.
- Do not enable DEBUG logging for `org.springframework.web.client`, `jdk.httpclient` or `io.grpc` in deployed
  configuration: they log URLs and headers.
- `application.yml` pins `io.grpc.netty.shaded.io.grpc.netty.NettyClientHandler` to INFO: at DEBUG it prints gRPC headers, including the T-Invest authorization token. Keep that pin.
- The bot answers only `TELEGRAM_CHAT_ID`; other chats are logged by id, never by message text.
- OmniRoute settings are optional and default off; never log their key, URL, model, request, response, or exception details.
  Enabling the adapter transfers compact portfolio facts to the configured provider. Keep its activation independent from automatic scheduling.
  In `digest-watch-v2`, keep `INPUT_*`, `LOCAL_*`, `RECOVERED` results, operation details and calculation links
  local to the archive. A confirmed latest interval remains independent of a recovered TWR window.
  Only send the scoped analytical results. Rank close moves and clean price contributions separately per account
  (up to three of each). Never trim an oversized encoded request to fit the 16 KiB limit; skip commentary.
  The configured route passed schema decoding and evidence validation with one synthetic `digest-watch-v2`
  request on 2026-12-13. Recheck with synthetic facts after changing the route, model, or schema.
  This check does not establish whether the provider honors `X-OmniRoute-No-Cache`.
- Digest delivery uses a strict one-attempt sender with the same owner-chat and bot credentials as commands; ordinary command replies keep current retry behavior.
- Bot replies never carry messages of internal exceptions (they may hold SQL or other internals): show «внутренняя
  ошибка, подробности в логах.» and log the exception with its stack trace. Only `BrokerException`
  messages are shown, escaped (our prefix plus the gRPC status description). `MarketDataException` messages wrap
  arbitrary causes and raw response text: decide how to display them before they reach any reply.
- Digest scheduler failures log only the operation and exception class, never provider or request messages.
- OkHttp 5.5.1 can throw `NumberFormatException` while parsing an out-of-range numeric `Retry-After` on HTTP 503.
  With `enqueue`, `AsyncCall` notifies `onFailure` and then rethrows on its dispatcher thread; sanitizing only the
  callback does not prevent a stack trace containing the raw header. Both one-attempt adapters remove `Retry-After`
  from HTTP 503 responses in their network interceptors, before OkHttp's follow-up logic reads it. This does not
  affect Telegram's HTTP 429 handling, which uses the validated JSON `parameters.retry_after`.
