# Telegram navigation implementation plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Make reports and hypothetical checks discoverable without memorizing slash commands.

**Architecture:** A Telegram catalogue drives native controls. A serial owner session routes validated actions to existing commands. Digest delivery gets a transport-neutral part marker, never a second sender.

**Tech Stack:** Kotlin, kotlinx.serialization, Spring RestClient, OkHttp, JUnit Jupiter, Kotest, PostgreSQL Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-14-plan-6-0-telegram-navigation-design.md`

## Global Constraints

- Use 1 to 64 UTF-8 bytes per payload. No arbitrary arguments, financial amounts, UIDs, account IDs or ticker text in callback data.
- Keep all Telegram markup types out of `domain` and `digest`.
- No database or background cleanup task. No order placement. Keep Russian UI and English code comments.
- Do not change the destination fingerprint, stored HTML, archive schema, provider bytes, timing, one-attempt HTTP policy or existing handling of explicit 429 deferral.
- No live Telegram registration, owner database access, external provider calls, deployment, merge or commit without separate authorization.

---

Paths below use T=`telegram/src/main/kotlin/ru/enzolu/invest/telegram`, D=`digest/src/main/kotlin/ru/enzolu/invest/digest`, A=`app/src/main/kotlin/ru/enzolu/invest`; suffix `t` replaces `main` by `test`. Run each red command again after implementation. Keep the local branch uncommitted.

### Task 1: Bot API boundary

Files: T/api/{TelegramApi,RestTelegramApi,Markup}.kt, Tt/api/RestTelegramApiTest.kt, Tt/TelegramPollerTest.kt, At/DailyDigestIntegrationTest.kt. Produce `Markup`, `Button(text,data)`, `BotCommand(command,description)`, `CallbackQuery` and `TelegramApi` methods for sending, registering and acknowledging.

- [x] Change the strict update assertion, test inaccessible messages and markups, scoped registration, response redaction and 429. Run `./gradlew --offline :telegram:test --tests '*RestTelegramApiTest'`; expect the old allowed types to fail.
```kotlin
content().json("""{"timeout":0,"allowed_updates":["message","callback_query"]}""", JsonCompareMode.STRICT)
```
- [x] Decode optional callback, sender, chat type and date. Encode one typed keyboard object per request. Keep diagnostics free of response bodies; update both API fakes. Use no retry for registration or acknowledgement.
```kotlin
putJsonObject("scope") { put("type", "chat"); put("chat_id", chatId) }
markup?.let { put("reply_markup", it.json()) }
```
- [x] Run targeted suite and `:telegram:test`; verify no ordinary message changes without markup.

### Task 2: Guided check

Files: D/check/{CheckParser,CheckService}.kt, T/{CheckCommand,CheckDialog}.kt, Dt/check/{CheckParserTest,CheckServiceTest}.kt, Tt/CheckDialogTest.kt. Consume task 1 markup. Produce `Reply(html,markup)`, `CheckDialog` with start, cancel, text and issued-choice dispatch, `CheckService.suggestedTickers(): List<String>`.

- [x] Test malformed field boundaries, both sides, direct and guided equivalence, replay, ten-minute boundary, storage failure, back and cancellation. Test stored eligible positions with no live calls. Run `./gradlew --offline :digest:test --tests '*Check*' :telegram:test --tests '*Check*'` before changes.
```kotlin
CheckParser.parse("sell TEST 4 1.25")!!.price shouldBe BigDecimal("1.25")
CheckParser.parse("buy TEST 0") shouldBe null
```
- [x] Extract nullable `ticker`, `lots`, `price` validators; share largest eligible selection, resolve only positive stored holdings, group by valid ticker and reject multiple UIDs. Keep state in the serial router, regenerate nonce and choice indices on each prompt, clear before invoking `CheckCommand.run`.
```kotlin
val price = CheckParser.price(input.replace(',', '.'))
val expired = !clock.instant().isBefore(lastActivity.plusSeconds(600))
```
- [x] Rerun both suites and verify no provider calls before a complete request.

### Task 3: Catalogue and commands

Files: T/{Navigation,CommandRouter,DigestCommand}.kt, Tt/CommandRouterTest.kt. Consume `Reply`, `CheckDialog`, `BotCommand`. Produce `Navigation(digest, corporate)` with enabled actions, `CommandRouter.message`, `callback`, `commands`, and existing `handle` adapters.

- [x] Test keyboard aliases, enabled combinations, manual command compatibility, stale callbacks, cancellation and scoped digest keys. Run `./gradlew --offline :telegram:test --tests '*CommandRouterTest'`; expect unknown `/menu`.
```kotlin
router.handle("📊 Рынок") shouldBe router.handle("/market")
router.handle("/menu") shouldContain "/hide"
```
- [x] Filter the spec's destination table and expose stable `n1:` tokens only for real targets. Accept exact labels or slash syntax; use callbacks for issued steps, not arbitrary text. Share `RunReply` mapping across digest entry points.
```kotlin
val key = sha256Hex("digest-callback-v1\n$destination\n$queryId")
```
- [x] Rerun tests, verifying successful delivery still returns null and legacy message hash is unchanged.

### Task 4: Polling and wiring

Files: T/TelegramPoller.kt, Tt/TelegramPollerTest.kt, A/config/TelegramConfig.kt, At/TelegramWiringTest.kt. Consume task 3 actions and commands. Produce authenticated dispatch and best-effort registration on the poll thread.

- [x] Exercise wrong chat/sender, inaccessible, mixed and inline-only updates, ACK failure, failed registration, offsets, group legacy behavior and final-only controls. Run `./gradlew --offline :telegram:test --tests '*TelegramPollerTest'` expecting no ACK before implementation.
```kotlin
poller.pollOnce(null) shouldBe 43L
```
- [x] Gate before invoking the router. Acknowledge validated choices before work; leave disabled choices inert. Supply injected clock and stored suggestions in Spring. Preserve backoff and existing 50-second poll timeout.
```kotlin
parts.forEachIndexed { index, html -> api.sendMessage(allowedChatId, html, reply.markup.takeIf { index == parts.lastIndex }) }
```
- [x] Rerun poller and Spring wiring tests with a loopback or fake API.

### Task 5: Strict sender, durable replay and verification

Files: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/DigestRunStore.kt`, D/run/DigestRunner.kt, Dt/run/{DigestRunFixture,DigestRunnerTest}.kt, T/api/StrictTelegramDelivery.kt, Tt/api/StrictTelegramDeliveryTest.kt, A/config/DailyDigestConfig.kt, At/{DailyDigestIntegrationTest,DailyDigestRecoveryIntegrationTest,TelegramWiringTest}.kt, README.md. Consume navigation from task 3. Produce `DigestSender.send(html: String, finalPart: Boolean)`.

- [x] Record flags in fixture and test a two-part resume, single-part and loopback requests. In PostgreSQL integration replay a callback, mix message and callback IDs and reach the shared cap. Run targeted runner, sender and integration tests before changes.
```kotlin
fixture.finalParts shouldBe listOf(false, true)
```
- [x] Use stored ordinal to pass the marker; attach only enabled digest destinations in strict sender without injecting router. Migrate sender fakes. Document controls, inactivity, price units and scope in Russian.
```kotlin
sender.send(pending.html, pending.ordinal == parts.last().ordinal)
```
- [x] Rerun targeted tests. Review diff and fix regressions before handoff. Verify with disposable PostgreSQL only:
```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock" TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./gradlew --offline :app:bootJar
RUN_BOOT_JAR_SMOKE=true ./gradlew --offline build test --rerun
npm --offline --prefix ratings-browser test
git diff --check
```
