# Mini App Command Parity Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Move useful read-only Telegram functionality into the Mini App through structured authenticated APIs while preserving the broker read-only boundary and leaving side-effecting actions explicitly gated.

**Architecture:** Keep Telegram commands and Mini App controllers as separate adapters over existing digest, analytics and storage services. Add structured web contracts in app, render them in the static Mini App, and reuse persisted-data calculations instead of parsing Telegram HTML. Deliver one vertical slice per commit with its own API, UI, tests and release evidence.

**Tech Stack:** Kotlin, Spring Boot, JUnit Jupiter, Kotest matchers, static JavaScript and CSS, Telegram Web App initData authentication, Gradle and Docker Compose.

**Spec:** docs/superpowers/plans/2026-12-21-current-roadmap.md, HANDOFF.md section Mini App command-parity audit and follow-up, and telegram/src/main/kotlin/ru/enzolu/invest/telegram/Navigation.kt.

## Global Constraints

- Production broker access remains read-only. Do not add a production order endpoint.
- Do not create or overwrite .env, expose tokens, account identifiers, raw provider payloads or personal portfolio data.
- Use existing stored-data services for GET views. Page load must not trigger broker synchronization, digest delivery or AI calls.
- Validate Telegram initData on every web request through TelegramWebAppAuth.
- Add a failing test before changing behavior. Use synthetic data and disposable databases for tests.
- Use DOM text nodes and DOM properties in app.js. Do not add innerHTML.
- Validate and allowlist every URL returned to the browser.
- Finish each task with focused tests, git diff --check and a separate commit. Push, image publication, deployment and smoke checks remain separate.
- Keep /shadow submit out of the first parity release. It requires a later explicit sandbox-action design with confirmation, idempotency and audit checks.

---

## Task 1: Establish a command-to-UI contract matrix

Files:
- Create docs/superpowers/specs/2026-12-21-mini-app-command-parity.md
- Modify docs/superpowers/plans/2026-12-21-current-roadmap.md
- Modify HANDOFF.md
- Test app/src/test/kotlin/ru/enzolu/invest/WebAppStaticShellTest.kt

Interfaces:
- Consumes Navigation.commands, existing /api/web/* controllers and the six current Mini App panels.
- Produces a stable matrix marking every command implemented, partial, Telegram-only, deferred or planned.

- [x] Write the failing documentation/static assertion for the six-panel baseline and parity backlog. It must state that /shadow submit is deferred and /news currently exposes only the MOEX headline feed.
- [x] Run ./gradlew :app:test --tests ru.enzolu.invest.WebAppStaticShellTest --offline --no-daemon and verify the new assertion fails.
- [x] Write rows for /portfolio, /market, /news and subcommands, /ideas, /watch, /unwatch, /position, /why, /deep, /cost, /evaluation, /status, /shadow, /digest, /calendar, /income, /dividends, /check, /menu, /help, /hide and /cancel.
- [x] Update the roadmap and handoff so Stage 6 remains complete only for its documented baseline and parity work is a separate follow-up.
- [x] Run the static test and commit with git add followed by git commit -m "Define Mini App command parity contract".

## Task 2: Add the stored Market section

Files:
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebMarketController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/index.html
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebMarketControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebAppStaticShellTest.kt

Interfaces:
- Consumes the stored market snapshot already used by MarketCommand and MarketRenderer.
- Produces GET /api/web/market with indices, FX, key rate, observation dates, source freshness and bounded warnings. It must never call the broker or trigger collection.

- [x] Add failing tests for valid and invalid auth, an empty stored snapshot and a partial snapshot with stale observations.
- [x] Run the new controller test and verify the endpoint and response contract do not exist.
- [x] Implement WebMarketResponse and WebMarketSource by mapping stored MarketSnapshot fields. Preserve UNAVAILABLE, STALE and INCOMPLETE states.
- [x] Add a Market tab with metric cards, observation dates, source freshness and a compact stale-data warning.
- [x] Add the endpoint to loadAll as an independent request.
- [x] Run focused tests and commit with git commit -m "Expose stored market data in Mini App".

## Task 3: Reach News feed parity safely

Files:
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebResearchController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebResearchControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebAppStaticShellTest.kt

Interfaces:
- Consumes NewsSource, CbrEvents, ResearchCommand capability flags and existing canonical page adapters.
- Produces a structured response with separate MOEX and CBR feeds, publisher labels, partial/unavailable state, canonical URLs and an allowlisted detail action.

- [x] Add failing tests proving that a MOEX item keeps https://www.moex.com/n{id}, a CBR item keeps only its canonical CBR URL and an untrusted URL is omitted.
- [x] Run WebResearchControllerTest and verify the new feed and URL assertions fail.
- [x] Extend the response with source, publisher, url, verified and detailAvailable. Keep the existing MOEX URL behavior from c9d100c.
- [x] Add News filters for source, instrument and status plus a detail drawer that calls an allowlisted server endpoint.
- [x] Add read-only action endpoints for fundamentals, changes, events, macro, rates, web and financials only when the existing capability flag is enabled. Return explicit DISABLED, UNAVAILABLE and INCOMPLETE states.
- [x] Run focused tests and commit with git commit -m "Complete Mini App news feed parity".

## Task 4: Transfer Calendar and Dividends views

Files:
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebCalendarController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebDividendController.kt
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebCorporateCalendar.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebParityControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebCorporateCalendarTest.kt

Interfaces:
- Consumes saved calendar and dividend analysis services used by CorporateCommand and IncomeReport.
- Produces GET /api/web/calendar?from=&through= and GET /api/web/dividends?from=&through=&view=. view is one of summary, details, history, days or months.

- [x] Add failing tests for Moscow-inclusive date bounds, empty schedules, partial schedules and account-level dividend rows.
- [x] Run the focused controller tests and verify the endpoints are absent.
- [x] Map persisted calendar and payout records into structured DTOs with source freshness and missing coverage.
- [x] Render saved Calendar and Dividends rows in the existing Calendar tab with account snapshot and warning states.
- [ ] Add date controls, account filters, instrument details, payout history and monthly/daily grouping to the Mini App.
- [x] Keep refresh actions separate from read-only views. An explicit refresh must use the existing owner policy.
- [x] Run focused tests and commit with git commit -m "Add calendar and dividends views to Mini App".

## Task 5: Finish Income parity

Files:
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebReportController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebReportControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebAppStaticShellTest.kt

Interfaces:
- Consumes IncomeAnalysis, FinancialPeriod, IncomeReport semantics and the existing GET /api/web/income contract.
- Produces view and bounded page query parameters for summary, securities, winners, losers, dividends, coupons, expenses, taxes, fees, details, days and months.

- [x] Add failing API tests for every view, invalid view names, page bounds and incomplete rows with an explicit ResultGap explanation.
- [x] Run WebReportControllerTest and verify the new parameters fail validation or are ignored.
- [x] Extend WebIncomeResponse with bounded view, page, pages and rows matching Telegram report semantics.
- [x] Add view navigation in the Income tab and preserve current date controls and per-account warnings.
- [x] Add a regression test ensuring a concrete gap never becomes an unexplained generic warning.
- [x] Run focused tests and commit with git commit -m "Complete Mini App income views".

## Task 6: Add Ideas, Watchlist and Position views

Files:
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebIdeasController.kt
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebPositionController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/index.html
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebIdeasControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebPositionControllerTest.kt

Interfaces:
- Consumes the stored UID-based watchlist, ShareIdeas read paths and ResearchCommand.position data.
- Produces GET /api/web/ideas, GET /api/web/watch, POST /api/web/watch, DELETE /api/web/watch and GET /api/web/position?code=&board=.

- [x] Add failing tests for empty watchlists, ambiguous ticker/board pairs, blocked candidates and an exact UID position lookup.
- [x] Run the focused tests and verify the endpoints are absent.
- [x] Implement read-only ideas and position DTOs with evidence state, policy blocks, freshness and source links.
- [x] Implement watchlist mutation with strict ticker/class validation, owner auth, duplicate-safe writes and exact stored identity in the response.
- [x] Add Ideas, Watchlist and Position tabs with filters and an instrument detail card linked from Portfolio and Income.
- [x] Run focused tests and commit with git commit -m "Add ideas watchlist and position views".

## Task 7: Add assistant explanations and cost view

Files:
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebAssistantController.kt
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebCostController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/index.html
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebAssistantControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebCostControllerTest.kt

Interfaces:
- Consumes the existing bounded assistant callback, recommendation history and local AI ledger.
- Produces POST /api/web/assistant with a bounded question body and GET /api/web/cost. Recommendation cards gain direct evidence/details access.

- [x] Add failing tests for missing auth, empty questions, question length limits, daily AI cap, redacted cost output and bounded evidence responses.
- [x] Run the focused tests and verify no assistant or cost endpoint exists.
- [x] Implement the assistant endpoint with the same read-only context and policy as Telegram. Reject questions requiring raw external news or a broker write.
- [x] Implement cost output with request count, token totals and cost totals without provider keys, endpoints or raw prompts.
- [x] Add an Assistant panel and cost card with explicit loading, cap and unavailable states.
- [x] Run focused tests and commit with git commit -m "Add bounded assistant and cost views".

## Task 8: Add stored Digest and safe Portfolio detail views

Files:
- Create app/src/main/kotlin/ru/enzolu/invest/config/WebDigestController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppController.kt
- Modify app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt
- Modify app/src/main/resources/static/web/index.html
- Modify app/src/main/resources/static/web/app.js
- Test app/src/test/kotlin/ru/enzolu/invest/WebDigestControllerTest.kt
- Test app/src/test/kotlin/ru/enzolu/invest/WebAppControllerTest.kt

Interfaces:
- Consumes persisted digest message parts, the latest stored portfolio and the existing owner-authenticated portfolio sync entry point.
- Produces GET /api/web/digest/latest for the latest digest and GET /api/web/portfolio/details for the full stored report. A separate POST /api/web/portfolio/refresh is allowed only as an explicit owner action and returns a bounded status.

- [x] Add failing tests for no digest, incomplete digest, full portfolio details and refresh auth/response behavior.
- [x] Run focused controller tests and verify the endpoints are absent.
- [x] Map persisted digest parts and full portfolio details into structured sections rather than copying Telegram HTML.
- [x] Add Digest and Portfolio detail screens. Never refresh automatically on tab load.
- [x] Add idempotency and failure tests for repeated refresh clicks, broker read failures and stale snapshots.
- [x] Run focused tests and commit with git commit -m "Add stored digest and portfolio detail views".

## Task 9: Release and parity verification

Files:
- Modify docs/release-checklist.md
- Modify HANDOFF.md
- Modify docs/superpowers/plans/2026-12-21-current-roadmap.md
- Test existing app, static shell and release contract tests

Interfaces:
- Consumes all web endpoints and UI sections from Tasks 2 through 8.
- Produces a versioned release image, deployment evidence and a parity checklist with every row verified, unavailable by design or deferred.

- [x] Run focused web tests for every new controller and the static shell.
- [x] Run git diff --check and ./gradlew build --offline --no-daemon. Record expected integration warnings separately from failures.
- [x] Run release contract, boot-jar, readiness, migration and backup checks from docs/release-checklist.md.
- [x] Commit the complete slice before publishing an image. Keep the commit separate from image publication and deployment.
- [x] After explicit deployment approval, publish the immutable image `ghcr.io/enzolu1337/t-invest-bot:sha-c4c9c9c` and deploy it through the immutable Compose override.
- [x] Deploy with a pre-release PostgreSQL backup, verify health/readiness and run the public Mini App shell smoke.
- [x] Verify the owner bot with the available read-only command set and new UI actions. `/help`, `/market`, `/portfolio`, `/income`, `/evaluation` and `/shadow status` were observed in AyuGram. `/status` is a private command documented in the existing handoff, but repeated text entry was intercepted by the AyuGram reply keyboard. No sandbox submission or production trading was executed.
- [x] Update HANDOFF.md with exact commit, image, backup, smoke and bot evidence. Keep unavailable or keyboard-blocked checks explicit.

## Definition of Done

- Every Telegram command is represented by a structured Mini App flow, explicitly Telegram-only or marked deferred with a reason.
- Every transferred read-only flow has an authenticated endpoint, focused controller tests, a static/UI regression assertion and explicit unavailable/incomplete states.
- No Mini App page triggers broker synchronization, digest delivery, AI generation or a sandbox order implicitly.
- News links are canonical and validated. Income gaps explain their source. Portfolio and market ages remain visible.
- Production remains read-only and /shadow submit remains outside the first parity release.
- Code, image, deployment, release smoke and real-bot verification have separate evidence and separate records.
