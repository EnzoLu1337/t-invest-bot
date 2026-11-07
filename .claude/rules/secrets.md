# Secrets

- Secrets come only from environment variables (`.env`, git-ignored). `.env.example` lists every variable the owner
  sets; secret values (tokens, chat id, passwords) are empty or placeholders. `DB_URL` is not listed:
  `docker-compose.yml` sets it, and its `environment` overrides `env_file`. Never create, overwrite or print `.env`.
- The T-Invest token is read-only in stage 1.
- Tokens never reach logs or exception messages: property classes override `toString()`; the Telegram client masks
  the bot token (it is part of the URL) and drops exception causes; log `e.message` of `TelegramException`, not the
  underlying `RestClientException`.
- Do not enable DEBUG logging for `org.springframework.web.client`, `jdk.httpclient` or `io.grpc` in deployed
  configuration: they log URLs and headers.
- `application.yml` pins `io.grpc.netty.shaded.io.grpc.netty.NettyClientHandler` to INFO: at DEBUG it prints gRPC headers, including the T-Invest authorization token. Keep that pin.
- The bot answers only `TELEGRAM_CHAT_ID`; other chats are logged by id, never by message text.
- Bot replies never carry messages of internal exceptions (they may hold SQL or other internals): show «внутренняя
  ошибка, подробности в логах.» and log the exception with its stack trace. Only `BrokerException`
  messages are shown, escaped (our prefix plus the gRPC status description). `MarketDataException` messages wrap
  arbitrary causes and raw response text: decide how to display them before they reach any reply.
