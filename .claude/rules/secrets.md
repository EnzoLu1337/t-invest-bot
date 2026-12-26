# Secrets

- Secrets come only from environment variables (`.env`, git-ignored). `.env.example` lists every variable the owner
  sets; secret values (tokens, chat id, passwords) are empty or placeholders. Runtime connection and deployment
  settings such as `DB_URL`, `TZ` and collection schedules also belong in `.env`; Compose files only wire them into
  services. Never create, overwrite or print `.env`.
- The T-Invest token is read-only in stage 1.
- Tokens never reach logs or exception messages: property classes override `toString()`; the Telegram client drops
  transport messages (the URL contains the token), raw API descriptions, decoder diagnostics and exception causes.
  Log only sanitized `TelegramException` details, never the underlying `RestClientException` or callback payload.
- Do not enable DEBUG logging for `org.springframework.web.client`, `jdk.httpclient` or `io.grpc` in deployed
  configuration: they log URLs and headers.
- `application.yml` pins `io.grpc.netty.shaded.io.grpc.netty.NettyClientHandler` to INFO: at DEBUG it prints gRPC headers, including the T-Invest authorization token. Keep that pin.
- The bot answers only `TELEGRAM_CHAT_ID`; other chats are logged by id, never by message text.
- Wire the same CallMeter into digest, ideas, key-rate search and extraction. Reserve one
  Moscow-day slot before each transport attempt. Do not retry on accounting failures.
  Store only task, configured model, time, transport status, token counts, price and its
  origin in llm_call. Never persist payloads, response headers, exception details, account
  references or credentials there. /cost reads the local ledger in the private owner chat only.
  Meter each REVIEW transport once against the shared Moscow-day limit. Leave historical DIGEST
  labels intact. A validation rejection can follow a successful transport. An unfinished reservation
  consumes one slot, but neither a failure nor a price is known until completion.
  Keep unknown prices distinct from explicit zero and use exact model names for estimated rates.
- OmniRoute settings are optional and default off; never log their key, URL, model, request, response, or exception details.
  Enabling the adapter transfers compact portfolio facts to the configured provider. Keep its activation independent from automatic scheduling.
  Digest v9 and portfolio review v3 keep the v5 public BOND_YIELD projection.
  Use only public instrument aliases for types and fact IDs for the bond-to-curve
  links. Weekly screen diagnostics and assessed trade descriptions stay local.
  Price levels, event conditions and review type are response fields only.
  Keep prior terms, review links, dividend checks and execution reasons local.
  Never project tradeOperations, tradeActions, TradeTerms or TradeClose to the provider.
  In `digest-watch-v4`, the only added wire field is rechecked=true on an existing public
  KEY_RATE, FX or INDEX_CLOSE fact with an exact primary match. When research is on,
  omit unconfirmed key rates, FX and failed or contested index checks before selecting
  effective dates. Never send titles, articles, URLs, source errors or issuer checks.
  Keep `INPUT_*`, `LOCAL_*`, `RECOVERED` results, operation details and calculation links
  local to the archive. A confirmed latest interval remains independent of a recovered TWR window.
  Only send the scoped analytical results. Rank close moves and clean price contributions separately per account
  (up to three of each). Never trim an oversized encoded request to fit the 64 KiB limit; skip commentary.
  The configured route passed schema decoding and evidence validation with one synthetic `digest-watch-v2`
  request on 2026-12-13. On 2026-12-14 a synthetic completion returned HTTP 200 and decoded, but failed
  `DecisionValidator`. Schema compliance does not establish evidence validity. Recheck both with synthetic
  facts after changing the route, model, or schema.
  Check candidate projections with synthetic broker IDs before enabling new screens.
  `StoredFactSheet` assigns account refs before DFA filtering. Pass its run-local map to
  `ShareIdeas` and resolve owner checks only against that cached run and unchanged membership.
  Keep broker IDs and UIDs local. Verify the encoded request, including nested evidence.
  This check does not establish whether the provider honors `X-OmniRoute-No-Cache`.
  A successful `/v1/models` check does not verify `/v1/chat/completions`. In OkHttp 5.5.1, `callTimeout`
  does not override the 10 s default read timeout. Set `readTimeout` explicitly to the same budget for
  non-streaming generation. The digest adapter defaults to and caps a single attempt at 2 minutes, including
  reading the response. Log only the fixed `NoCommentary` category and elapsed milliseconds on failure.
  Older `PROVIDER_FAILED` records also cover non-2xx responses and rejected completion envelopes; do not
  infer a timeout from that code.
- /ideas ai requires separate IDEAS_OMNIROUTE_ENABLED opt-in and an explicit private command.
  OMNIROUTE_IDEAS_MODEL overrides the digest model for ideas only. Chat-completion
  routes use reasoning_effort=high by default, including digest, ideas, assistant,
  routing, key-rate extraction and structured research. Verify new settings with
  synthetic signals before activation.
  Keep scheduled reviews, /ideas and /ideas screen offline from the model. Only send ordinal
  refs and enum signals for locally eligible Watch cases. Never send text, identities,
  financial amounts, watchlists or policy. Validate the entire permutation and per-ref evidence
  before rendering local templates. Keep the one-attempt bound and suppress provider errors.
- Manual /news keyrate and /news web search use the configured OmniRoute route only when enabled.
  Keep both fixed public searches independent of portfolio reads and automatic digests. The search endpoint accepted a query
  and returned results with URLs on 2026-12-16. Enforce caps locally because the supplied limit was
  exceeded. Never forward snippets, arbitrary URLs, Telegram input or personal data. Send only the
  validated CBR decision sentence to structured extraction. Check all fields against the fetched text.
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
- Assistant explanation requires ASSISTANT_OMNIROUTE_ENABLED independently of other
  routes. The assistant_v1 input is focus, topics and qualitative signals only.
  Never include questions, answers, tickers, identifiers, tool arguments, values
  or publisher content. Keep the /deep model separate from the ordinary model.
  Both assistant tiers use high reasoning effort by default.
  Use the shared CallMeter for both. Never retry a rejected explanation.
