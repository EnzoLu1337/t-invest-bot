# Plan 2 — T-Invest Data In + Telegram `/portfolio` Implementation Plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Read accounts, portfolio, operations and instruments from T-Invest (read-only), persist a daily portfolio
snapshot with consistency checks, and answer `/portfolio` and `/help` in Telegram for the owner's chat only.

**Architecture:** A read-only `BrokerPort` in `domain` is implemented by a new `broker-tinvest` module on top of the
T-Invest gRPC contract jar and plain grpc-java stubs. A new pure `analytics` module holds the portfolio consistency
check. A new Spring-free `digest` module holds the collect step (`PortfolioSync`) and the portfolio renderer. A new
`telegram` module has a small Bot API client (Spring `RestClient`, long polling) and command handling. `app` wires
everything, adds a daily snapshot job and configuration from environment variables.

**Tech Stack:** Kotlin 2.3.21, Spring Boot 4.1.2, `ru.tinkoff.piapi:java-sdk-grpc-contract:1.51`, grpc-java (version
from the Boot BOM: grpc-bom 1.84.1, protobuf-java 4.36.2), kotlinx.serialization, Spring `RestClient`, JUnit Jupiter 6 +
Kotest assertions, grpc in-process server for adapter tests, `MockRestServiceServer` for the Telegram client,
Testcontainers PostgreSQL 17.

**Spec:** `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` (§5 modules, §8.1 collect, §13.1 commands,
§16 runs, §17 errors, §23 security). Previous plan: `docs/superpowers/plans/2026-10-29-plan-1-foundation.md`.

## Global Constraints

- Root package `ru.enzolu.invest`; module packages `ru.enzolu.invest.<module>.<area>`.
- Kotlin version equals the Boot-managed one (`2.3.21` for Boot `4.1.2`); JDK toolchain `25`.
- `domain` and `analytics` have no Spring, JPA, gRPC or serialization dependencies; `digest` and `broker-tinvest` have no Spring dependencies.
- Dependency rules (spec §5): `analytics` → `domain`; `broker-tinvest`, `storage` → `domain`; `digest` → `domain`, `analytics`; `telegram` → `domain`, `digest`; only `app` depends on adapters (`storage`, `broker-tinvest`).
- Money: `BigDecimal` only, never `Double`; `Money` scale 9, `HALF_EVEN`. Fractions are `Ratio`.
- Time: `Instant` / `timestamptz`; trading dates are Moscow dates (`Instant.moscowDate()`).
- Liquibase: formatted SQL changesets under `storage/src/main/resources/db/changelog/changes/`, author `invest`, one change per file, each with `--rollback`; never edit applied changesets.
- `spring.jpa.hibernate.ddl-auto=validate`.
- Security (spec §23, verbatim intent): the T-Invest token is read-only in stage 1 and `BrokerPort` has no trading methods; secrets come only from environment variables (`.env`, git-ignored; `.env.example` committed); the bot serves only `TELEGRAM_CHAT_ID`, other chats are ignored and logged; tokens are never logged — exceptions that may contain a token are masked.
- Never overwrite an existing `.env`.
- Do not use the T-Invest SDK core (`ru.tinkoff.piapi:java-sdk-core`, package `ru.ttech.piapi.core`): it adds Sentry error reporting to an external host and Jackson 3.0.3. Use the contract jar with grpc-java.
- Bot output is Russian, Telegram HTML parse mode; every piece of non-markup text is escaped; messages are split at 4096 characters.
- AI-facing docs in English (`CLAUDE.md`, `.claude/rules/`, plans, comments); user-facing docs in Russian (`README.md`).
- Commit after every task with explicit paths (`git add <paths>`, never `-A`); messages in English, imperative mood.

## Spec deviations (controller rulings, recorded for the reviewer)

1. **SDK** — spec §4 names `java-sdk-core`. Version 1.51 is a rewrite (`ru.ttech.piapi.core`, no `InvestApi`) that
   bundles Sentry reporting to `error-hub.tbank.ru` and Jackson 3.0.3. Ruling: contract jar 1.51 + grpc-java, own
   channel with TLS and `authorization: Bearer` metadata. Cost if wrong: one adapter module to swap.
2. **Telegram library** — spec §4 defers the starter choice to planning; §19.5 asks to verify Boot 4 compatibility,
   which is unverified for `telegrambots` 9. Ruling: own client for `getUpdates` and `sendMessage` (two methods).
3. **Operations sync** — spec §16 says "incremental by cursor". The T-API cursor (`GetOperationsByCursor`) is a paging
   cursor ("element id to start the response from"); its ordering and stability across days are undocumented.
   T-API also documents `OperationItem.id` as "may change over time". Ruling: incremental by time window — from
   (newest stored operation time − 7 days) to now, paging with the cursor inside one sync, and the stored window is
   replaced (`OperationRepository.replaceSince`), not merged. The unused `account.operations_cursor` column is
   dropped. Cost if wrong: none for correctness; slightly more data per sync.
4. **Snapshot calendar** — the daily job runs Mon–Fri 19:05 MSK without the T-API trading calendar; holiday handling
   arrives with the digest run calendar (spec §16, plan 5). `/portfolio` also stores a snapshot for the current date.

## Unverified API facts (handled by design, confirm on the first live run)

- Bond `PortfolioPosition.current_price`: the proto says "current price per 1 instrument"; this plan treats it as money
  per bond (clean). If it is a percent of nominal, the consistency check reports a `TotalMismatch` on the first live
  run — then fix `PortfolioMapping.toPosition`.
  **Verified 2026-10-31:** RUB per bond (OFZ 26233: 567.98 with nominal 1000; no `TotalMismatch`).
- `OperationItem.payment` sign: treated as signed (negative for buys, fees, taxes), passed through unchanged.
  **Verified 2026-10-31:** executed buys, fees, outputs negative; sells, inputs, coupons, dividends positive.
  Canceled buys carry a positive payment, so consumers must use executed operations only.
  Bond trades carry `price` in points (currency `pt.`); the mapping drops that price.
- `total_amount_currencies` is the cash part of `total_amount_portfolio` when the portfolio is requested in RUB.
  **Verified 2026-10-31:** total and cash match the T-Bank app.

## Prerequisites (once per machine)

Docker runs through Colima. Testcontainers and `docker compose` need it running:

```bash
colima start
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

## File Structure

```
settings.gradle.kts                          modify: + analytics, broker-tinvest, digest, telegram
gradle/libs.versions.toml                    modify: + tinvestContract
buildSrc/src/main/kotlin/
  kotlin-jvm.gradle.kts                      modify: kotlin-reflect moves out
  spring-library.gradle.kts                  modify: kotlin-reflect moves in

domain/src/main/kotlin/ru/enzolu/invest/domain/
  portfolio/Quantity.kt                      create: normalizeQuantity(), requireNormalizedQuantity()
  portfolio/Portfolio.kt                     modify: Account without cursor; Position quantity check + KDoc
  operation/Operation.kt                     modify: quantity check
  port/Repositories.kt                       modify: no cursor method; OperationRepository.latestTs
  port/BrokerPort.kt                         create: BrokerPort, BrokerAccount, BrokerException

storage/src/main/resources/db/changelog/
  changes/005-account-drop-operations-cursor.sql   create
  changes/006-operation-unique-per-account.sql     create
  db.changelog-master.yaml                   modify
storage/src/main/kotlin/ru/enzolu/invest/storage/
  account/AccountEntity.kt, JpaAccountRepository.kt                 modify
  operation/OperationEntity.kt, OperationJpaRepository.kt, JpaOperationRepository.kt   modify
  json/JsonDtos.kt                           modify: normalize quantity on read

analytics/build.gradle.kts                   create
analytics/src/main/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistency.kt   create

broker-tinvest/build.gradle.kts              create
broker-tinvest/src/main/resources/tinvest/russian-trusted-root-ca.pem   create (downloaded, fingerprint-checked)
broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/
  TinvestTls.kt                              JDK trust anchors + Russian Trusted Root CA
  TinvestChannels.kt                         TLS channel + auth metadata interceptor
  GrpcRetry.kt                               3 retries with backoff on transient statuses
  ProtoMapping.kt                            Quotation/MoneyValue/Timestamp conversions
  PortfolioMapping.kt                        PortfolioPosition → Position
  OperationMapping.kt                        OperationItem → Operation, operation type table
  InstrumentMapping.kt                       Instrument/Share/Bond/Etf → domain Instrument
  TinvestBroker.kt                           BrokerPort implementation

digest/build.gradle.kts                      create
digest/src/main/kotlin/ru/enzolu/invest/digest/
  collect/PortfolioSync.kt                   AccountSync, PortfolioSync
  render/Html.kt                             escapeHtml
  render/RuFormat.kt                         Russian number/money formatting
  render/PortfolioRenderer.kt                Telegram HTML for /portfolio

telegram/build.gradle.kts                    create
telegram/src/main/kotlin/ru/enzolu/invest/telegram/
  api/TelegramApi.kt                         TelegramApi, DTOs, TelegramException
  api/RestTelegramApi.kt                     RestClient implementation
  api/SecretMasker.kt                        token masking
  MessageSplitter.kt                         4096-char splitting
  CommandRouter.kt                           /help, /portfolio, unknown, free text
  PortfolioCommand.kt                        live sync with stored-snapshot fallback
  TelegramPoller.kt                          long polling loop, chat whitelist, replies

app/build.gradle.kts                         modify
app/src/main/kotlin/ru/enzolu/invest/
  InvestApplication.kt                       modify: @EnableScheduling, @ConfigurationPropertiesScan
  config/InvestProperties.kt                 TinvestProperties, TelegramProperties
  config/BrokerConfig.kt, DigestConfig.kt, TelegramConfig.kt
  schedule/DailySnapshotJob.kt
app/src/main/resources/application.yml       modify
app/src/test/kotlin/ru/enzolu/invest/
  InvestApplicationTest.kt                   modify: test properties
  PortfolioSyncIntegrationTest.kt            create: fake broker + real PostgreSQL
  TelegramWiringTest.kt                      create: Telegram beans when enabled
  config/InvestPropertiesTest.kt             create: tokens never in toString()
.env.example, README.md, CLAUDE.md           modify
.claude/rules/testing.md                     modify
.claude/rules/tinvest.md, secrets.md         create
```

Task order: 1 quantities → 2 storage → 3 analytics → 4 broker foundation → 5 mapping → 6 `TinvestBroker` →
7 `PortfolioSync` → 8 rendering → 9 Telegram client → 10 bot commands → 11 app wiring → 12 docs → 13 verification.

---

### Task 1: Normalised instrument quantities

T-API quotations arrive with scale 9 (`10.000000000`), PostgreSQL returns `numeric(24,9)`, and `BigDecimal.equals`
compares scale. Fix it once in the domain: one canonical form, enforced by `Position` and `Operation`.

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Quantity.kt`
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt` (class `Position`)
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/operation/Operation.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationEntity.kt` (`toDomain`)
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/json/JsonDtos.kt` (`PositionJson.toDomain`)
- Test: `domain/src/test/kotlin/ru/enzolu/invest/domain/portfolio/QuantityTest.kt`

**Interfaces:**
- Produces: `fun BigDecimal.normalizeQuantity(): BigDecimal` (public, package `ru.enzolu.invest.domain.portfolio`);
  `Position` and `Operation` throw `IllegalArgumentException` for a quantity that is not normalised.

- [ ] **Step 1: Write the failing test**

`domain/src/test/kotlin/ru/enzolu/invest/domain/portfolio/QuantityTest.kt`:

```kotlin
package ru.enzolu.invest.domain.portfolio

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

class QuantityTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun position(quantity: BigDecimal) =
        Position(InstrumentUid("share-uid"), quantity, rub("100"), rub("10"), null, null, null)

    private fun operation(quantity: BigDecimal) = Operation(
        brokerOpId = "op-1", accountId = 1, parentBrokerOpId = null, ts = Instant.parse("2026-10-28T10:00:00Z"),
        type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
        instrumentUid = InstrumentUid("share-uid"), quantity = quantity, price = rub("10"), amount = rub("-100"),
    )

    @Test
    fun `normalizes trailing zeros and negative scale`() {
        BigDecimal("10.000000000").normalizeQuantity() shouldBe BigDecimal("10")
        BigDecimal("1E+1").normalizeQuantity() shouldBe BigDecimal("10")
        BigDecimal("0.500000000").normalizeQuantity() shouldBe BigDecimal("0.5")
        BigDecimal("0E-9").normalizeQuantity() shouldBe BigDecimal("0")
    }

    @Test
    fun `position accepts a normalized quantity`() {
        position(BigDecimal("45")).quantity shouldBe BigDecimal("45")
    }

    @Test
    fun `position rejects a quantity with trailing zeros`() {
        shouldThrow<IllegalArgumentException> { position(BigDecimal("45.000")) }
    }

    @Test
    fun `operation rejects a quantity with trailing zeros`() {
        shouldThrow<IllegalArgumentException> { operation(BigDecimal("10.000000000")) }
    }

    @Test
    fun `operation without quantity is allowed`() {
        operation(BigDecimal("1")).copy(quantity = null).quantity shouldBe null
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :domain:test --tests '*QuantityTest*'`
Expected: compilation FAILS with `Unresolved reference 'normalizeQuantity'`.

- [ ] **Step 3: Write the implementation**

`domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Quantity.kt`:

```kotlin
package ru.enzolu.invest.domain.portfolio

import java.math.BigDecimal

/**
 * Canonical form of an instrument quantity: no trailing zeros and never a negative scale (10, not 1E+1 or
 * 10.000000000). T-API quotations have scale 9 and PostgreSQL returns numeric(24,9); one canonical form keeps
 * equality of domain objects independent of the source.
 */
fun BigDecimal.normalizeQuantity(): BigDecimal {
    val stripped = stripTrailingZeros()
    return if (stripped.scale() < 0) stripped.setScale(0) else stripped
}

internal fun requireNormalizedQuantity(quantity: BigDecimal) {
    require(quantity == quantity.normalizeQuantity()) {
        "Quantity must be normalized with normalizeQuantity(): ${quantity.toPlainString()}"
    }
}
```

In `Portfolio.kt` replace the `Position` class (KDoc now states which values are per unit and which per position):

```kotlin
/**
 * One holding as reported by the broker, in the instrument's currency. [currentPrice] and [averagePrice] are per
 * unit; [marketValue] (quantity × current price, clean for bonds), [accruedInterest] and [expectedYield] are for
 * the whole position. [quantity] is normalized (see [normalizeQuantity]).
 */
data class Position(
    val instrumentUid: InstrumentUid,
    val quantity: BigDecimal,
    val marketValue: Money,
    val currentPrice: Money?,
    val averagePrice: Money?,
    val accruedInterest: Money?,
    val expectedYield: Money?,
) {
    init {
        requireNormalizedQuantity(quantity)
    }
}
```

In `Operation.kt` add the import `import ru.enzolu.invest.domain.portfolio.requireNormalizedQuantity` and a body to the
data class (after the closing parenthesis of the constructor):

```kotlin
) {
    init {
        quantity?.let(::requireNormalizedQuantity)
    }
}
```

In `OperationEntity.toDomain` replace
`quantity = quantity?.stripTrailingZeros()?.let { if (it.scale() < 0) it.setScale(0) else it },` with

```kotlin
        quantity = quantity?.normalizeQuantity(),
```

and add `import ru.enzolu.invest.domain.portfolio.normalizeQuantity`.

In `JsonDtos.kt` (`PositionJson.toDomain`) replace `quantity = BigDecimal(quantity),` with

```kotlin
    quantity = BigDecimal(quantity).normalizeQuantity(),
```

and add `import ru.enzolu.invest.domain.portfolio.normalizeQuantity`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :domain:test :storage:test`
Expected: PASS (all domain tests and storage integration tests, including `quantity ten round-trips without negative scale`).

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Quantity.kt \
  domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt \
  domain/src/main/kotlin/ru/enzolu/invest/domain/operation/Operation.kt \
  domain/src/test/kotlin/ru/enzolu/invest/domain/portfolio/QuantityTest.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationEntity.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/json/JsonDtos.kt
git commit -m "Normalize instrument quantities in the domain"
```

---

### Task 2: Storage changes for operation sync

Drops the unused operations cursor (ruling 3), makes operation ids unique per account (sandbox accounts arrive in
stage 2 and their ids are not guaranteed unique across accounts), orders `findSince` deterministically (a fee shares
its trade's timestamp) and adds `latestTs` for the sync window.

**Files:**
- Create: `storage/src/main/resources/db/changelog/changes/005-account-drop-operations-cursor.sql`
- Create: `storage/src/main/resources/db/changelog/changes/006-operation-unique-per-account.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt` (class `Account`)
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/Repositories.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/account/JpaAccountRepository.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationEntity.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationJpaRepository.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/operation/JpaOperationRepository.kt`
- Test: `storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt`,
  `OperationRepositoryTest.kt`, `PortfolioSnapshotRepositoryTest.kt` (same directory)

**Interfaces:**
- Produces: `Account(id: Long?, brokerAccountId: String, kind: AccountKind, name: String, active: Boolean)` (5 params);
  `AccountRepository` without `updateOperationsCursor`;
  `OperationRepository.latestTs(accountId: Long): Instant?`;
  `OperationRepository.replaceSince(accountId: Long, from: Instant, operations: List<Operation>)`;
  `OperationRepository.findSince` ordered by `ts`, then insertion order; `saveAll` idempotent by `(accountId, brokerOpId)`.

T-API documents `OperationItem.id` as "may change over time", so the sync cannot rely on upsert by id alone:
`replaceSince` deletes the account's stored operations with `ts >= from` and inserts the fresh window in one transaction.

- [ ] **Step 1: Update the tests first**

In all three test files replace every `Account(null, "...", AccountKind.X, "...", true, null)` with the same call
without the last argument, e.g. `Account(null, "2000123456", AccountKind.REAL, "Счёт", true)`. In
`AccountRepositoryTest` the helper becomes:

```kotlin
    private fun account(name: String = "Брокерский счёт", active: Boolean = true) =
        Account(null, "2000123456", AccountKind.REAL, name, active)
```

and the test `upsert updates an existing account and keeps the cursor` is replaced by:

```kotlin
    @Test
    fun `upsert updates name and active flag of an existing account`() {
        val saved = repository.upsert(account())

        repository.upsert(account(name = "Основной", active = false))
        entityManager.flush()
        entityManager.clear()

        repository.findByBrokerAccountId("2000123456") shouldBe saved.copy(name = "Основной", active = false)
    }
```

In `OperationRepositoryTest` add `import io.kotest.matchers.shouldBe` and these tests:

```kotlin
    @Test
    fun `the same broker operation id is stored separately per account`() {
        val first = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val second = accounts.upsert(Account(null, "2000999999", AccountKind.SANDBOX_SHADOW, "Тень", true)).id!!

        repository.saveAll(listOf(buy(first, OperationState.EXECUTED), buy(second, OperationState.PROGRESS)))

        val from = Instant.parse("2026-10-28T00:00:00Z")
        repository.findSince(first, from) shouldContainExactly listOf(buy(first, OperationState.EXECUTED))
        repository.findSince(second, from) shouldContainExactly listOf(buy(second, OperationState.PROGRESS))
    }

    @Test
    fun `findSince orders operations with equal time by insertion`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val trade = buy(accountId, OperationState.EXECUTED)
        val sameTimeFee = fee(accountId).copy(ts = trade.ts)

        repository.saveAll(listOf(trade, sameTimeFee))

        repository.findSince(accountId, trade.ts) shouldContainExactly listOf(trade, sameTimeFee)
    }

    @Test
    fun `latestTs returns the newest operation time or null`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.latestTs(accountId) shouldBe null

        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.latestTs(accountId) shouldBe fee(accountId).ts
    }

    @Test
    fun `replaceSince replaces the window and keeps older operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val old = buy(accountId, OperationState.EXECUTED).copy(brokerOpId = "op-old", ts = Instant.parse("2026-10-20T10:00:00Z"))
        repository.saveAll(listOf(old, buy(accountId, OperationState.PROGRESS)))
        val renamed = buy(accountId, OperationState.EXECUTED).copy(brokerOpId = "op-1-final")

        repository.replaceSince(accountId, Instant.parse("2026-10-25T00:00:00Z"), listOf(renamed, fee(accountId)))

        repository.findSince(accountId, Instant.EPOCH) shouldContainExactly listOf(old, renamed, fee(accountId))
    }

    @Test
    fun `replaceSince rejects operations before the window`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!

        shouldThrow<IllegalArgumentException> {
            repository.replaceSince(accountId, Instant.parse("2026-10-29T00:00:00Z"), listOf(buy(accountId, OperationState.EXECUTED)))
        }
    }
```

Also add `import io.kotest.assertions.throwables.shouldThrow`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :storage:test`
Expected: compilation FAILS (`Account` still takes 6 arguments, `latestTs` unresolved).

- [ ] **Step 3: Write the changesets**

`storage/src/main/resources/db/changelog/changes/005-account-drop-operations-cursor.sql`:

```sql
--liquibase formatted sql

--changeset invest:005-account-drop-operations-cursor
alter table account drop column operations_cursor;
--rollback alter table account add column operations_cursor text;
```

`storage/src/main/resources/db/changelog/changes/006-operation-unique-per-account.sql`:

```sql
--liquibase formatted sql

--changeset invest:006-operation-unique-per-account
alter table operation drop constraint operation_broker_op_id_key;
alter table operation add constraint operation_account_broker_op_key unique (account_id, broker_op_id);
--rollback alter table operation drop constraint operation_account_broker_op_key;
--rollback alter table operation add constraint operation_broker_op_id_key unique (broker_op_id);
```

Append to `db.changelog-master.yaml`:

```yaml
  - include:
      file: db/changelog/changes/005-account-drop-operations-cursor.sql
  - include:
      file: db/changelog/changes/006-operation-unique-per-account.sql
```

- [ ] **Step 4: Update domain and storage code**

`Portfolio.kt`, class `Account`:

```kotlin
data class Account(
    /** Database id; null until persisted. */
    val id: Long?,
    val brokerAccountId: String,
    val kind: AccountKind,
    val name: String,
    val active: Boolean,
)
```

`Repositories.kt`, replace `AccountRepository` and `OperationRepository`:

```kotlin
interface AccountRepository {
    /** Inserts or updates by brokerAccountId; returns the account with its database id. */
    fun upsert(account: Account): Account
    fun findByBrokerAccountId(brokerAccountId: String): Account?
    fun findAllActive(): List<Account>
}

interface OperationRepository {
    /** Inserts new operations and updates state/amount of known ones (idempotent by accountId + brokerOpId). */
    fun saveAll(operations: List<Operation>)

    /** Operations at or after [from], ordered by time, then by insertion order. */
    fun findSince(accountId: Long, from: Instant): List<Operation>

    /** Time of the newest stored operation of the account; null when there is none. */
    fun latestTs(accountId: Long): Instant?

    /**
     * Replaces all stored operations of the account with `ts >= from` by [operations], in one transaction.
     * T-API operation ids may change over time, so a sync window is replaced rather than merged.
     */
    fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>)
}
```

`AccountEntity.kt`: delete the `operationsCursor` property with its `@Column(name = "operations_cursor")`
annotation and change `toDomain`:

```kotlin
    fun toDomain() = Account(id, brokerAccountId, AccountKind.valueOf(kind), name, active)
```

`JpaAccountRepository.kt`: delete the `operationsCursor = account.operationsCursor,` argument in `upsert` and delete
the whole `updateOperationsCursor` method.

`OperationEntity.kt`: the `brokerOpId` column annotation becomes
`@Column(name = "broker_op_id", nullable = false) var brokerOpId: String,` (uniqueness is now per account).

`OperationJpaRepository.kt`: rename the finder and add `findLatestTs`; in the native upsert change the conflict
target line to `on conflict (account_id, broker_op_id) do update set`:

```kotlin
    fun findAllByAccountIdAndTsGreaterThanEqualOrderByTsAscIdAsc(accountId: Long, from: Instant): List<OperationEntity>

    @Query("select max(o.ts) from OperationEntity o where o.accountId = :accountId")
    fun findLatestTs(accountId: Long): Instant?

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from OperationEntity o where o.accountId = :accountId and o.ts >= :from")
    fun deleteSince(accountId: Long, from: Instant): Int
```

`JpaOperationRepository.kt`:

```kotlin
    @Transactional(readOnly = true)
    override fun findSince(accountId: Long, from: Instant): List<Operation> =
        jpa.findAllByAccountIdAndTsGreaterThanEqualOrderByTsAscIdAsc(accountId, from).map { it.toDomain() }

    @Transactional(readOnly = true)
    override fun latestTs(accountId: Long): Instant? = jpa.findLatestTs(accountId)

    override fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>) {
        require(operations.all { it.accountId == accountId && it.ts >= from }) {
            "Operations must belong to account $accountId and start at $from or later"
        }
        jpa.deleteSince(accountId, from)
        saveAll(operations)
    }
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :storage:test :app:test`
Expected: PASS. (`findSince orders operations with equal time by insertion` may also have passed before the change —
PostgreSQL often returns insertion order; the test documents the contract.)

- [ ] **Step 6: Commit**

```bash
git add storage/src/main/resources/db/changelog/changes/005-account-drop-operations-cursor.sql \
  storage/src/main/resources/db/changelog/changes/006-operation-unique-per-account.sql \
  storage/src/main/resources/db/changelog/db.changelog-master.yaml \
  domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt \
  domain/src/main/kotlin/ru/enzolu/invest/domain/port/Repositories.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/account/JpaAccountRepository.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationEntity.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationJpaRepository.kt \
  storage/src/main/kotlin/ru/enzolu/invest/storage/operation/JpaOperationRepository.kt \
  storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt \
  storage/src/test/kotlin/ru/enzolu/invest/storage/OperationRepositoryTest.kt \
  storage/src/test/kotlin/ru/enzolu/invest/storage/PortfolioSnapshotRepositoryTest.kt
git commit -m "Drop operations cursor, scope operation ids per account, add operation sync window"
```

---

### Task 3: `analytics` module with the portfolio consistency check

Spec §8.1 step 3: positions value + cash ≈ portfolio total (tolerance 0.5 %); every held instrument resolved. Also
moves `kotlin-reflect` from the `kotlin-jvm` convention to `spring-library` (pure modules do not need it).

**Files:**
- Modify: `settings.gradle.kts`
- Modify: `buildSrc/src/main/kotlin/kotlin-jvm.gradle.kts`, `buildSrc/src/main/kotlin/spring-library.gradle.kts`
- Create: `analytics/build.gradle.kts`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistency.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistencyTest.kt`

**Interfaces:**
- Consumes: `PortfolioSnapshot`, `Position`, `Instrument`, `InstrumentUid`, `Money`, `Ratio` from `domain`.
- Produces (package `ru.enzolu.invest.analytics.consistency`):
  `sealed interface ConsistencyProblem` with `data class UnresolvedInstrument(val uid: InstrumentUid)` and
  `data class TotalMismatch(val computed: Money, val reported: Money, val deviation: Ratio)`;
  `data class ConsistencyReport(val problems: List<ConsistencyProblem>, val totalChecked: Boolean)` with `val ok: Boolean`;
  `object PortfolioConsistency { val TOLERANCE: Ratio; fun check(snapshot: PortfolioSnapshot, instruments: Map<InstrumentUid, Instrument>): ConsistencyReport }`.

- [ ] **Step 1: Create the module and move kotlin-reflect**

`settings.gradle.kts`: add `include(":analytics")` after `include(":domain")`.

`analytics/build.gradle.kts`:

```kotlin
plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":domain"))
}
```

`kotlin-jvm.gradle.kts`: delete the line `implementation(kotlin("reflect"))`.

`spring-library.gradle.kts`: the `dependencies` block becomes:

```kotlin
dependencies {
    // Spring Data and Boot configuration binding need kotlin-reflect at runtime; tests pull it transitively,
    // so only the boot jar fails without it.
    implementation(kotlin("reflect"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
```

- [ ] **Step 2: Write the failing test**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistencyTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.consistency

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioConsistencyTest {

    private val sber = InstrumentUid("sber-uid")
    private val bond = InstrumentUid("bond-uid")

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun instrument(uid: InstrumentUid) = Instrument(
        uid = uid, figi = "FIGI-$uid", ticker = "T-$uid", classCode = "TQBR", isin = null, type = InstrumentType.SHARE,
        name = "Name $uid", sector = null, lot = 1, currency = CurrencyCode.RUB, nominal = null, flags = emptySet(),
        emitterId = null, updatedAt = Instant.parse("2026-10-29T10:00:00Z"),
    )

    private fun position(uid: InstrumentUid, value: Money, accrued: Money? = null) =
        Position(uid, BigDecimal("10"), value, null, null, accrued, null)

    private fun snapshot(total: String, cash: String, vararg positions: Position) = PortfolioSnapshot(
        accountId = 1, tradingDate = LocalDate.parse("2026-10-29"), takenAt = Instant.parse("2026-10-29T16:05:00Z"),
        totalValue = rub(total), cash = rub(cash), positions = positions.toList(),
    )

    private val known = mapOf(sber to instrument(sber), bond to instrument(bond))

    @Test
    fun `positions with accrued interest plus cash matching the total are consistent`() {
        val report = PortfolioConsistency.check(
            snapshot("100000", "10000", position(sber, rub("60000")), position(bond, rub("29900"), rub("100"))),
            known,
        )

        report shouldBe ConsistencyReport(emptyList(), totalChecked = true)
        report.ok shouldBe true
    }

    @Test
    fun `a deviation within half a percent is accepted`() {
        PortfolioConsistency.check(snapshot("100000", "10000", position(sber, rub("89600"))), known).ok shouldBe true
    }

    @Test
    fun `a deviation above half a percent is a total mismatch`() {
        val report = PortfolioConsistency.check(snapshot("100000", "10000", position(sber, rub("89000"))), known)

        report.problems shouldBe listOf(TotalMismatch(rub("99000"), rub("100000"), Ratio.ofPercent("1")))
    }

    @Test
    fun `a position without a known instrument is reported`() {
        val unknown = InstrumentUid("futures-uid")

        val report = PortfolioConsistency.check(
            snapshot("100000", "10000", position(sber, rub("80000")), position(unknown, rub("10000"))),
            known,
        )

        report.problems shouldBe listOf(UnresolvedInstrument(unknown))
    }

    @Test
    fun `the total check is skipped when a position is in a foreign currency`() {
        val usd = position(sber, Money.of("100", CurrencyCode.USD))

        PortfolioConsistency.check(snapshot("100000", "10000", usd), known) shouldBe
            ConsistencyReport(emptyList(), totalChecked = false)
    }

    @Test
    fun `an empty account with zero total is consistent`() {
        PortfolioConsistency.check(snapshot("0", "0"), known).ok shouldBe true
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :analytics:test`
Expected: compilation FAILS with `Unresolved reference 'PortfolioConsistency'`.

- [ ] **Step 4: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistency.kt`:

```kotlin
package ru.enzolu.invest.analytics.consistency

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

sealed interface ConsistencyProblem

/** A held instrument is missing from the instrument catalogue (unknown uid or unsupported type). */
data class UnresolvedInstrument(val uid: InstrumentUid) : ConsistencyProblem

/** Positions (with accrued interest) plus cash differ from the broker total by more than the tolerance. */
data class TotalMismatch(val computed: Money, val reported: Money, val deviation: Ratio) : ConsistencyProblem

data class ConsistencyReport(
    val problems: List<ConsistencyProblem>,
    /** False when the total check could not run: positions in foreign currencies need FX rates (plan 3). */
    val totalChecked: Boolean,
) {
    val ok: Boolean get() = problems.isEmpty()
}

/** Spec §8.1 step 3 consistency checks of a broker portfolio snapshot. */
object PortfolioConsistency {

    val TOLERANCE: Ratio = Ratio.ofPercent("0.5")

    fun check(snapshot: PortfolioSnapshot, instruments: Map<InstrumentUid, Instrument>): ConsistencyReport {
        val problems = mutableListOf<ConsistencyProblem>()
        snapshot.positions
            .filter { it.instrumentUid !in instruments }
            .forEach { problems += UnresolvedInstrument(it.instrumentUid) }

        val base = snapshot.totalValue.currency
        val totalChecked = snapshot.positions.all {
            it.marketValue.currency == base && (it.accruedInterest?.currency ?: base) == base
        }
        if (totalChecked) {
            val computed = snapshot.positions.fold(snapshot.cash) { sum, position ->
                sum + position.marketValue + (position.accruedInterest ?: Money.zero(base))
            }
            val deviation = deviation(computed, snapshot.totalValue)
            if (deviation > TOLERANCE) problems += TotalMismatch(computed, snapshot.totalValue, deviation)
        }
        return ConsistencyReport(problems, totalChecked)
    }

    private fun deviation(computed: Money, reported: Money): Ratio = when {
        !reported.isZero() -> Ratio(Ratio.of(computed - reported, reported).value.abs())
        computed.isZero() -> Ratio.ZERO
        else -> Ratio(BigDecimal.ONE)
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :analytics:test :domain:test :storage:test :app:test`
Expected: PASS (the kotlin-reflect move must not break storage or app tests).

- [ ] **Step 6: Commit**

```bash
git add settings.gradle.kts buildSrc/src/main/kotlin/kotlin-jvm.gradle.kts \
  buildSrc/src/main/kotlin/spring-library.gradle.kts analytics/build.gradle.kts \
  analytics/src/main/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistency.kt \
  analytics/src/test/kotlin/ru/enzolu/invest/analytics/consistency/PortfolioConsistencyTest.kt
git commit -m "Add analytics module with portfolio consistency check"
```

---

### Task 4: `BrokerPort` and the `broker-tinvest` foundation

The read-only port in `domain`, plus everything the adapter needs before it makes a call: TLS trust for `*.tbank.ru`,
the auth metadata interceptor, retries on transient gRPC statuses and conversions of T-API value types.

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`
- Modify: `settings.gradle.kts`, `gradle/libs.versions.toml`
- Create: `broker-tinvest/build.gradle.kts`
- Create: `broker-tinvest/src/main/resources/tinvest/russian-trusted-root-ca.pem`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestTls.kt`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestChannels.kt`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/GrpcRetry.kt`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/ProtoMapping.kt`
- Test: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/` — `TinvestTlsTest.kt`, `TinvestChannelsTest.kt`,
  `GrpcRetryTest.kt`, `ProtoMappingTest.kt`, helpers `InProcessTinvest.kt`, `ProtoFixtures.kt`

**Interfaces:**
- Produces in `ru.enzolu.invest.domain.port`:
  `interface BrokerPort { fun accounts(): List<BrokerAccount>; fun portfolio(account: Account): PortfolioSnapshot; fun operations(account: Account, from: Instant, to: Instant): List<Operation>; fun instrument(uid: InstrumentUid): Instrument? }`,
  `data class BrokerAccount(val brokerAccountId: String, val name: String, val openedAt: Instant?)`,
  `class BrokerException(message: String, cause: Throwable? = null) : RuntimeException`.
- Produces in `ru.enzolu.invest.broker.tinvest`:
  `object TinvestChannels { const val PRODUCTION_TARGET: String; fun create(target: String, token: String, appName: String = ...): ManagedChannel; fun authInterceptor(token: String, appName: String = ...): ClientInterceptor }`;
  `internal object TinvestTls { fun trustManagers(): Array<TrustManager> }`;
  `class GrpcRetry(retries: Int = 3, initialDelay: Duration = 1s, sleeper: (Duration) -> Unit) { fun <T> call(block: () -> T): T }`;
  internal extensions `Quotation.toDecimal()`, `MoneyValue.toDecimal()`, `MoneyValue.toMoneyOrNull()`, `MoneyValue.toMoney()`,
  `Timestamp.toInstant()`, `Instant.toTimestamp()`.
- Test helpers produced for Tasks 5–6: `class InProcessTinvest(vararg services: BindableService) : AutoCloseable` with
  `val channel: ManagedChannel` and `val headers: List<Metadata>`; `fun moneyValue(amount: String, currency: String = "rub"): MoneyValue`,
  `fun quotation(amount: String): Quotation`, `fun timestamp(iso: String): Timestamp`.

- [ ] **Step 1: Add the port**

`domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`:

```kotlin
package ru.enzolu.invest.domain.port

import java.time.Instant
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/**
 * Read-only broker access. Stage 1 has no trading methods by design (spec §23); do not add any.
 * Implementations throw [BrokerException] when the broker stays unavailable after retries.
 */
interface BrokerPort {
    /** Open accounts the token can read. */
    fun accounts(): List<BrokerAccount>

    /** Current portfolio of a persisted account valued in RUB; the trading date is the Moscow date of the request. */
    fun portfolio(account: Account): PortfolioSnapshot

    /** All operations of a persisted account with time in [from, to), any state, oldest first. */
    fun operations(account: Account, from: Instant, to: Instant): List<Operation>

    /** Instrument details; null when the broker does not know the uid or its type is not modelled (futures, options). */
    fun instrument(uid: InstrumentUid): Instrument?
}

data class BrokerAccount(val brokerAccountId: String, val name: String, val openedAt: Instant?)

class BrokerException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
```

Run: `./gradlew :domain:compileKotlin` — Expected: BUILD SUCCESSFUL.

- [ ] **Step 2: Create the module**

`settings.gradle.kts`: add `include(":broker-tinvest")` after `include(":storage")`.

`gradle/libs.versions.toml`: under `[versions]` add `tinvestContract = "1.51"`; under `[libraries]` add

```toml
# T-Invest API gRPC contract (generated stubs only; the SDK core is deliberately not used).
tinvestContract = { module = "ru.tinkoff.piapi:java-sdk-grpc-contract", version.ref = "tinvestContract" }
```

`broker-tinvest/build.gradle.kts`:

```kotlin
plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":domain"))
    // ManagedChannel appears in the public API (app creates the channel bean).
    api("io.grpc:grpc-api")
    implementation(libs.tinvestContract)
    // grpc and protobuf versions come from the Spring Boot BOM (grpc-bom, protobuf-java).
    implementation("io.grpc:grpc-netty-shaded")
    implementation("io.grpc:grpc-stub")
    implementation("io.grpc:grpc-protobuf")

    testImplementation("io.grpc:grpc-inprocess")
}
```

Run: `./gradlew :broker-tinvest:dependencies --configuration runtimeClasspath | grep -E 'grpc-netty-shaded|protobuf-java:|java-sdk-grpc-contract'`
Expected: `java-sdk-grpc-contract:1.51`, `grpc-netty-shaded` resolved to the BOM version (1.84.x) and `protobuf-java` 4.36.x.
No `ru.tinkoff.piapi:java-sdk-core`, no `io.sentry`.

- [ ] **Step 3: Add the Russian Trusted Root CA**

`*.tbank.ru` certificates chain to "Russian Trusted Root CA", which is not in JDK `cacerts`. Download it from the
Gosuslugi distribution point into a fresh directory and check the fingerprint before copying it into the repo:

```bash
CA_DIR=$(mktemp -d)
curl -fsS https://gu-st.ru/content/Other/doc/russian_trusted_root_ca.cer -o "$CA_DIR/root.cer"
openssl x509 -in "$CA_DIR/root.cer" -noout -subject -enddate -fingerprint -sha256
```

Expected output contains `CN=Russian Trusted Root CA`, `notAfter=Feb 27 21:04:15 2032 GMT` and
`sha256 Fingerprint=D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31`.
**Stop and report if the fingerprint differs.** Then:

```bash
mkdir -p broker-tinvest/src/main/resources/tinvest
openssl x509 -in "$CA_DIR/root.cer" -out broker-tinvest/src/main/resources/tinvest/russian-trusted-root-ca.pem
```

- [ ] **Step 4: Write the failing tests**

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/ProtoFixtures.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import java.math.BigDecimal
import java.time.Instant
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

fun moneyValue(amount: String, currency: String = "rub"): MoneyValue {
    val (units, nano) = split(BigDecimal(amount))
    return MoneyValue.newBuilder().setUnits(units).setNano(nano).setCurrency(currency).build()
}

fun quotation(amount: String): Quotation {
    val (units, nano) = split(BigDecimal(amount))
    return Quotation.newBuilder().setUnits(units).setNano(nano).build()
}

fun timestamp(iso: String): Timestamp = Instant.parse(iso).let {
    Timestamp.newBuilder().setSeconds(it.epochSecond).setNanos(it.nano).build()
}

/** T-API encoding: integer units plus nanos with the same sign. */
private fun split(value: BigDecimal): Pair<Long, Int> {
    val units = value.toBigInteger().toLong()
    val nano = value.subtract(BigDecimal.valueOf(units)).movePointRight(9).intValueExact()
    return units to nano
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/InProcessTinvest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder

/** In-process gRPC server with fake T-API services; the client channel sends the same auth metadata as production. */
class InProcessTinvest(vararg services: BindableService) : AutoCloseable {

    private val received = mutableListOf<Metadata>()
    val headers: List<Metadata> get() = received

    private val capture = object : ServerInterceptor {
        override fun <ReqT, RespT> interceptCall(
            call: ServerCall<ReqT, RespT>,
            headers: Metadata,
            next: ServerCallHandler<ReqT, RespT>,
        ): ServerCall.Listener<ReqT> {
            received += headers
            return next.startCall(call, headers)
        }
    }

    private val name = InProcessServerBuilder.generateName()

    private val server = InProcessServerBuilder.forName(name).directExecutor()
        .apply { services.forEach { addService(ServerInterceptors.intercept(it, capture)) } }
        .build()
        .start()

    val channel: ManagedChannel = InProcessChannelBuilder.forName(name).directExecutor()
        .intercept(TinvestChannels.authInterceptor("test-token", "test-app"))
        .build()

    override fun close() {
        channel.shutdownNow()
        server.shutdownNow()
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/ProtoMappingTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

class ProtoMappingTest {

    @Test
    fun `quotation units and nanos become an exact decimal`() {
        Quotation.newBuilder().setUnits(114).setNano(250_000_000).build().toDecimal() shouldBe BigDecimal("114.250000000")
        Quotation.newBuilder().setUnits(-1).setNano(-500_000_000).build().toDecimal() shouldBe BigDecimal("-1.500000000")
    }

    @Test
    fun `money value with a currency becomes Money`() {
        moneyValue("1500.75", "rub").toMoneyOrNull() shouldBe Money.of("1500.75", CurrencyCode.RUB)
    }

    @Test
    fun `money value without a currency is absent`() {
        MoneyValue.getDefaultInstance().toMoneyOrNull() shouldBe null
    }

    @Test
    fun `timestamps round-trip with nanoseconds`() {
        val instant = Instant.parse("2026-10-29T16:05:00.123456789Z")

        instant.toTimestamp().toInstant() shouldBe instant
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/GrpcRetryTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Duration
import org.junit.jupiter.api.Test

class GrpcRetryTest {

    private val sleeps = mutableListOf<Duration>()
    private val retry = GrpcRetry(sleeper = { sleeps += it })

    @Test
    fun `retries transient failures with doubling delays`() {
        var calls = 0

        val result = retry.call { if (++calls < 3) throw Status.UNAVAILABLE.asRuntimeException() else "ok" }

        result shouldBe "ok"
        calls shouldBe 3
        sleeps shouldBe listOf(Duration.ofSeconds(1), Duration.ofSeconds(2))
    }

    @Test
    fun `gives up after three retries`() {
        var calls = 0

        shouldThrow<StatusRuntimeException> {
            retry.call<String> { calls++; throw Status.UNAVAILABLE.asRuntimeException() }
        }
        calls shouldBe 4
    }

    @Test
    fun `does not retry permanent failures`() {
        var calls = 0

        shouldThrow<StatusRuntimeException> {
            retry.call<String> { calls++; throw Status.UNAUTHENTICATED.asRuntimeException() }
        }
        calls shouldBe 1
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestTlsTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.security.MessageDigest
import java.util.HexFormat
import javax.net.ssl.X509TrustManager
import org.junit.jupiter.api.Test

class TinvestTlsTest {

    private val issuers = TinvestTls.trustManagers().filterIsInstance<X509TrustManager>().single().acceptedIssuers.toList()

    @Test
    fun `trusts the Russian Trusted Root CA with the published fingerprint`() {
        val root = issuers.first { it.subjectX500Principal.name.contains("CN=Russian Trusted Root CA") }

        HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(root.encoded)) shouldBe
            "D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31"
    }

    @Test
    fun `keeps the JDK default trust anchors`() {
        issuers.size shouldBeGreaterThan 50
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestChannelsTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Metadata
import io.grpc.stub.StreamObserver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetAccountsResponse
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

class TinvestChannelsTest {

    private val users = object : UsersServiceGrpc.UsersServiceImplBase() {
        override fun getAccounts(request: GetAccountsRequest, responseObserver: StreamObserver<GetAccountsResponse>) {
            responseObserver.onNext(GetAccountsResponse.getDefaultInstance())
            responseObserver.onCompleted()
        }
    }

    @Test
    fun `calls carry the bearer token and the app name`() {
        InProcessTinvest(users).use { server ->
            UsersServiceGrpc.newBlockingStub(server.channel).getAccounts(GetAccountsRequest.getDefaultInstance())

            val headers = server.headers.single()
            headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)) shouldBe "Bearer test-token"
            headers.get(Metadata.Key.of("x-app-name", Metadata.ASCII_STRING_MARSHALLER)) shouldBe "test-app"
        }
    }

    @Test
    fun `a blank token is rejected before any connection`() {
        val error = shouldThrow<IllegalArgumentException> { TinvestChannels.create(TinvestChannels.PRODUCTION_TARGET, " ") }

        error.message shouldBe "TINVEST_TOKEN is not set"
    }
}
```

- [ ] **Step 5: Run tests to verify they fail**

Run: `./gradlew :broker-tinvest:test`
Expected: compilation FAILS (`TinvestChannels`, `GrpcRetry`, `TinvestTls`, `toDecimal` unresolved).

- [ ] **Step 6: Write the implementation**

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestTls.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Trust for `*.tbank.ru`: JDK default anchors plus the bundled Russian Trusted Root CA (absent from JDK cacerts). */
internal object TinvestTls {

    private const val ROOT_CA = "/tinvest/russian-trusted-root-ca.pem"

    fun trustManagers(): Array<TrustManager> {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        defaultTrustManager().acceptedIssuers.forEachIndexed { i, cert -> keyStore.setCertificateEntry("jdk-$i", cert) }
        val pem = requireNotNull(TinvestTls::class.java.getResourceAsStream(ROOT_CA)) { "Missing resource $ROOT_CA" }
        pem.use { stream ->
            CertificateFactory.getInstance("X.509").generateCertificates(stream)
                .forEachIndexed { i, cert -> keyStore.setCertificateEntry("russian-trusted-root-$i", cert) }
        }
        return trustManagerFactory().apply { init(keyStore) }.trustManagers
    }

    private fun defaultTrustManager(): X509TrustManager =
        trustManagerFactory().apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    private fun trustManagerFactory(): TrustManagerFactory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
}
```

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestChannels.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.ClientInterceptor
import io.grpc.Grpc
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.TlsChannelCredentials
import io.grpc.stub.MetadataUtils

object TinvestChannels {

    const val PRODUCTION_TARGET = "invest-public-api.tbank.ru:443"

    private const val DEFAULT_APP_NAME = "enzolu.invest"
    private const val MAX_INBOUND_MESSAGE_BYTES = 16 * 1024 * 1024
    private val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    private val APP_NAME: Metadata.Key<String> = Metadata.Key.of("x-app-name", Metadata.ASCII_STRING_MARSHALLER)

    /** TLS channel to T-Invest. The token travels only in call metadata and is never part of a message or URL. */
    fun create(target: String, token: String, appName: String = DEFAULT_APP_NAME): ManagedChannel {
        require(token.isNotBlank()) { "TINVEST_TOKEN is not set" }
        val credentials = TlsChannelCredentials.newBuilder().trustManager(*TinvestTls.trustManagers()).build()
        return Grpc.newChannelBuilder(target, credentials)
            .intercept(authInterceptor(token, appName))
            .maxInboundMessageSize(MAX_INBOUND_MESSAGE_BYTES)
            .build()
    }

    fun authInterceptor(token: String, appName: String = DEFAULT_APP_NAME): ClientInterceptor =
        MetadataUtils.newAttachHeadersInterceptor(
            Metadata().apply {
                put(AUTHORIZATION, "Bearer $token")
                put(APP_NAME, appName)
            },
        )
}
```

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/GrpcRetry.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.time.Duration

/** Spec §17: T-API calls are retried 3 times with backoff on transient statuses; other statuses fail at once. */
class GrpcRetry(
    private val retries: Int = 3,
    private val initialDelay: Duration = Duration.ofSeconds(1),
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) {
    fun <T> call(block: () -> T): T {
        var delay = initialDelay
        repeat(retries) {
            try {
                return block()
            } catch (e: StatusRuntimeException) {
                if (e.status.code !in RETRYABLE) throw e
                sleeper(delay)
                delay = delay.multipliedBy(2)
            }
        }
        return block()
    }

    private companion object {
        val RETRYABLE = setOf(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.RESOURCE_EXHAUSTED)
    }
}
```

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/ProtoMapping.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

/** T-API decimals are integer units plus nanos (1e-9) carrying the same sign. */
internal fun Quotation.toDecimal(): BigDecimal = decimal(units, nano)

internal fun MoneyValue.toDecimal(): BigDecimal = decimal(units, nano)

/** Null when the broker left the value unset: an unset MoneyValue has an empty currency. */
internal fun MoneyValue.toMoneyOrNull(): Money? =
    if (currency.isBlank()) null else Money(toDecimal(), CurrencyCode.of(currency))

internal fun MoneyValue.toMoney(): Money = requireNotNull(toMoneyOrNull()) { "T-API money value without currency" }

internal fun Timestamp.toInstant(): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())

internal fun Instant.toTimestamp(): Timestamp = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()

private fun decimal(units: Long, nano: Int): BigDecimal = BigDecimal.valueOf(units).add(BigDecimal.valueOf(nano.toLong(), 9))
```

- [ ] **Step 7: Run tests to verify they pass**

Run: `./gradlew :broker-tinvest:test :domain:test`
Expected: PASS (ProtoMappingTest 4, GrpcRetryTest 3, TinvestTlsTest 2, TinvestChannelsTest 2).

- [ ] **Step 8: Commit**

```bash
git add settings.gradle.kts gradle/libs.versions.toml broker-tinvest/build.gradle.kts \
  broker-tinvest/src/main/resources/tinvest/russian-trusted-root-ca.pem \
  broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest \
  domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt
git commit -m "Add read-only BrokerPort and T-Invest gRPC channel foundation"
```

---

### Task 5: T-API → domain mapping

Pure mapping functions from contract messages to domain types, tested on hand-built messages. No RPC here.

**Files:**
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMapping.kt`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/OperationMapping.kt`
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMapping.kt`
- Test: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMappingTest.kt`,
  `OperationMappingTest.kt`, `InstrumentMappingTest.kt`

**Interfaces:**
- Consumes: `toDecimal()`, `toMoneyOrNull()`, `toMoney()`, `toInstant()` (Task 4); test helpers `moneyValue`, `quotation`,
  `timestamp` (Task 4); `normalizeQuantity()` (Task 1).
- Produces (all `internal`, package `ru.enzolu.invest.broker.tinvest`):
  `PortfolioResponse.toSnapshot(accountId: Long, takenAt: Instant): PortfolioSnapshot`;
  `PortfolioPosition.toPosition(): Position`;
  `OperationItem.toOperation(accountId: Long): Operation`;
  `object OperationTypes { fun map(type: ProtoOperationType): OperationType }`;
  `ProtoInstrumentType.toDomainType(): InstrumentType?`;
  `ProtoInstrument.toDomain(type: InstrumentType, sector: String?, nominal: Money?, flags: Set<BondFlag>, updatedAt: Instant): Instrument`;
  `Bond.bondFlags(): Set<BondFlag>`; `Bond.currentNominal(): Money`.
  Here `ProtoOperationType`, `ProtoInstrumentType`, `ProtoInstrument` are import aliases of
  `ru.tinkoff.piapi.contract.v1.OperationType`, `.InstrumentType`, `.Instrument`.

Mapping rules (from the contract proto comments):
- Portfolio is requested in RUB; `total_amount_portfolio` → `totalValue`, `total_amount_currencies` → `cash`; an unset
  total (empty account) → zero RUB. Positions with `instrument_type == "currency"` are cash and are excluded.
- `Position.marketValue = quantity × current_price`; `accruedInterest = quantity × current_nkd` (null when unset or
  zero); `expectedYield` is the position's `expected_yield` in the price currency.
- Operations: `payment` → signed `amount` unchanged; `quantity == 0` → null; unset or zero `price` → null; blank
  `parent_operation_id` / `instrument_uid` → null; `rawType` is the proto enum name (`UNRECOGNIZED:<number>` for
  values unknown to contract 1.51); state `EXECUTED`/`CANCELED` map 1:1, anything else → `PROGRESS`.

- [ ] **Step 1: Write the failing tests**

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMappingTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.tinkoff.piapi.contract.v1.PortfolioPosition
import ru.tinkoff.piapi.contract.v1.PortfolioResponse

class PortfolioMappingTest {

    private val takenAt = Instant.parse("2026-10-29T16:05:00Z")

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val cashPosition = PortfolioPosition.newBuilder()
        .setInstrumentType("currency").setInstrumentUid("rub-uid").setQuantity(quotation("10000"))
        .setCurrentPrice(moneyValue("1")).build()

    private val share = PortfolioPosition.newBuilder()
        .setInstrumentType("share").setInstrumentUid("sber-uid").setQuantity(quotation("100.000000000"))
        .setCurrentPrice(moneyValue("300.5")).setAveragePositionPrice(moneyValue("280.12"))
        .setExpectedYield(quotation("2038")).build()

    private val bond = PortfolioPosition.newBuilder()
        .setInstrumentType("bond").setInstrumentUid("bond-uid").setQuantity(quotation("10"))
        .setCurrentPrice(moneyValue("980")).setAveragePositionPrice(moneyValue("990"))
        .setCurrentNkd(moneyValue("12.34")).setExpectedYield(quotation("-100")).build()

    @Test
    fun `portfolio maps totals, cash and non-currency positions`() {
        val response = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(moneyValue("49973.4")).setTotalAmountCurrencies(moneyValue("10000"))
            .addPositions(cashPosition).addPositions(share).addPositions(bond)
            .build()

        response.toSnapshot(7, takenAt) shouldBe PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-10-29"),
            takenAt = takenAt,
            totalValue = rub("49973.4"),
            cash = rub("10000"),
            positions = listOf(
                Position(InstrumentUid("sber-uid"), BigDecimal("100"), rub("30050"), rub("300.5"), rub("280.12"), null, rub("2038")),
                Position(InstrumentUid("bond-uid"), BigDecimal("10"), rub("9800"), rub("980"), rub("990"), rub("123.4"), rub("-100")),
            ),
        )
    }

    @Test
    fun `an empty account has zero totals`() {
        val snapshot = PortfolioResponse.getDefaultInstance().toSnapshot(7, takenAt)

        snapshot.totalValue shouldBe rub("0")
        snapshot.cash shouldBe rub("0")
        snapshot.positions shouldBe emptyList()
    }

    @Test
    fun `a position without a current price has zero market value`() {
        val position = share.toBuilder().clearCurrentPrice().build().toPosition()

        position.marketValue shouldBe rub("0")
        position.currentPrice shouldBe null
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/OperationMappingTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState as ProtoOperationState
import ru.tinkoff.piapi.contract.v1.OperationType as ProtoOperationType

class OperationMappingTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val buy = OperationItem.newBuilder()
        .setId("op-1").setDate(timestamp("2026-10-28T10:00:00Z"))
        .setType(ProtoOperationType.OPERATION_TYPE_BUY).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
        .setInstrumentUid("sber-uid").setQuantity(5).setPrice(moneyValue("293.4")).setPayment(moneyValue("-1467"))
        .build()

    @Test
    fun `a buy maps to a domain operation with signed amount`() {
        buy.toOperation(3) shouldBe Operation(
            brokerOpId = "op-1", accountId = 3, parentBrokerOpId = null, ts = Instant.parse("2026-10-28T10:00:00Z"),
            type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
            instrumentUid = InstrumentUid("sber-uid"), quantity = BigDecimal("5"), price = rub("293.4"), amount = rub("-1467"),
        )
    }

    @Test
    fun `a fee keeps its parent and has no quantity or price`() {
        val fee = OperationItem.newBuilder()
            .setId("op-2").setParentOperationId("op-1").setDate(timestamp("2026-10-28T10:00:00Z"))
            .setType(ProtoOperationType.OPERATION_TYPE_BROKER_FEE).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
            .setInstrumentUid("sber-uid").setPayment(moneyValue("-0.59"))
            .build()

        val operation = fee.toOperation(3)

        operation.parentBrokerOpId shouldBe "op-1"
        operation.type shouldBe OperationType.BROKER_FEE
        operation.quantity shouldBe null
        operation.price shouldBe null
        operation.amount shouldBe rub("-0.59")
    }

    @Test
    fun `an operation without instrument has a null uid`() {
        val input = OperationItem.newBuilder().setId("op-3").setDate(timestamp("2026-10-01T09:00:00Z"))
            .setType(ProtoOperationType.OPERATION_TYPE_INPUT).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
            .setPayment(moneyValue("50000")).build()

        input.toOperation(3).instrumentUid shouldBe null
    }

    @Test
    fun `progress and unspecified states map to PROGRESS`() {
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_PROGRESS).build().toOperation(3).state shouldBe
            OperationState.PROGRESS
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_UNSPECIFIED).build().toOperation(3).state shouldBe
            OperationState.PROGRESS
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_CANCELED).build().toOperation(3).state shouldBe
            OperationState.CANCELED
    }

    @Test
    fun `operation types map to domain types`() {
        mapOf(
            ProtoOperationType.OPERATION_TYPE_BUY_CARD to OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_DELIVERY_BUY to OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_SELL_MARGIN to OperationType.SELL,
            ProtoOperationType.OPERATION_TYPE_COUPON to OperationType.COUPON,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND to OperationType.DIVIDEND,
            ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT to OperationType.AMORTIZATION,
            ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT_FULL to OperationType.REPAYMENT,
            ProtoOperationType.OPERATION_TYPE_BROKER_FEE to OperationType.BROKER_FEE,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX to OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_TAX_PROGRESSIVE to OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_INPUT_SWIFT to OperationType.INPUT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT to OperationType.OUTPUT,
            ProtoOperationType.OPERATION_TYPE_SERVICE_FEE to OperationType.OTHER,
            ProtoOperationType.OPERATION_TYPE_DIV_EXT to OperationType.OTHER,
        ).forEach { (proto, domain) -> OperationTypes.map(proto) shouldBe domain }
    }

    @Test
    fun `a type unknown to the contract becomes OTHER with its number kept`() {
        val operation = buy.toBuilder().setTypeValue(9999).build().toOperation(3)

        operation.type shouldBe OperationType.OTHER
        operation.rawType shouldBe "UNRECOGNIZED:9999"
    }
}
```

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMappingTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType

class InstrumentMappingTest {

    private val now = Instant.parse("2026-10-29T16:05:00Z")

    private val ofz = ProtoInstrument.newBuilder()
        .setUid("bond-uid").setFigi("BBG00ZZ00000").setTicker("SU26244RMFS2").setClassCode("TQOB")
        .setIsin("RU000A1060J0").setName("ОФЗ 26244").setLot(1).setCurrency("rub")
        .setInstrumentKind(ProtoInstrumentType.INSTRUMENT_TYPE_BOND).build()

    @Test
    fun `base instrument fields map with type, sector, nominal and flags`() {
        ofz.toDomain(InstrumentType.BOND, "government", Money.of("1000", CurrencyCode.RUB), setOf(BondFlag.AMORTIZING), now) shouldBe
            Instrument(
                uid = InstrumentUid("bond-uid"), figi = "BBG00ZZ00000", ticker = "SU26244RMFS2", classCode = "TQOB",
                isin = "RU000A1060J0", type = InstrumentType.BOND, name = "ОФЗ 26244", sector = "government", lot = 1,
                currency = CurrencyCode.RUB, nominal = Money.of("1000", CurrencyCode.RUB), flags = setOf(BondFlag.AMORTIZING),
                emitterId = null, updatedAt = now,
            )
    }

    @Test
    fun `blank isin and sector become null`() {
        val instrument = ofz.toBuilder().setIsin("").setInstrumentKind(ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY).build()
            .toDomain(InstrumentType.CURRENCY, "", null, emptySet(), now)

        instrument.isin shouldBe null
        instrument.sector shouldBe null
    }

    @Test
    fun `bond flags and current nominal`() {
        val bond = Bond.newBuilder()
            .setFloatingCouponFlag(true).setAmortizationFlag(true).setPerpetualFlag(false).setSubordinatedFlag(true)
            .setNominal(moneyValue("700")).setInitialNominal(moneyValue("1000"))
            .build()

        bond.bondFlags() shouldBe setOf(BondFlag.FLOATING, BondFlag.AMORTIZING, BondFlag.SUBORDINATED)
        bond.currentNominal() shouldBe Money.of("700", CurrencyCode.RUB)
        bond.toBuilder().clearNominal().build().currentNominal() shouldBe Money.of("1000", CurrencyCode.RUB)
    }

    @Test
    fun `only modelled instrument kinds map to a domain type`() {
        ProtoInstrumentType.INSTRUMENT_TYPE_SHARE.toDomainType() shouldBe InstrumentType.SHARE
        ProtoInstrumentType.INSTRUMENT_TYPE_BOND.toDomainType() shouldBe InstrumentType.BOND
        ProtoInstrumentType.INSTRUMENT_TYPE_ETF.toDomainType() shouldBe InstrumentType.ETF
        ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY.toDomainType() shouldBe InstrumentType.CURRENCY
        ProtoInstrumentType.INSTRUMENT_TYPE_FUTURES.toDomainType() shouldBe null
        ProtoInstrumentType.INSTRUMENT_TYPE_OPTION.toDomainType() shouldBe null
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :broker-tinvest:test`
Expected: compilation FAILS (`toSnapshot`, `toOperation`, `OperationTypes`, `toDomain`, `bondFlags` unresolved).

- [ ] **Step 3: Write the implementation**

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMapping.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.portfolio.normalizeQuantity
import ru.enzolu.invest.domain.time.moscowDate
import ru.tinkoff.piapi.contract.v1.PortfolioPosition
import ru.tinkoff.piapi.contract.v1.PortfolioResponse

/** Currency holdings are cash: they are part of total_amount_currencies, not positions. */
private const val CURRENCY_INSTRUMENT_TYPE = "currency"

/** Maps a portfolio requested in RUB. */
internal fun PortfolioResponse.toSnapshot(accountId: Long, takenAt: Instant): PortfolioSnapshot {
    val zero = Money.zero(CurrencyCode.RUB)
    return PortfolioSnapshot(
        accountId = accountId,
        tradingDate = takenAt.moscowDate(),
        takenAt = takenAt,
        totalValue = totalAmountPortfolio.toMoneyOrNull() ?: zero,
        cash = totalAmountCurrencies.toMoneyOrNull() ?: zero,
        positions = positionsList.filter { it.instrumentType != CURRENCY_INSTRUMENT_TYPE }.map { it.toPosition() },
    )
}

internal fun PortfolioPosition.toPosition(): Position {
    val pieces = quantity.toDecimal().normalizeQuantity()
    val price = currentPrice.toMoneyOrNull()
    val average = averagePositionPrice.toMoneyOrNull()
    val currency = price?.currency ?: average?.currency ?: CurrencyCode.RUB
    return Position(
        instrumentUid = InstrumentUid(instrumentUid),
        quantity = pieces,
        marketValue = price?.times(pieces) ?: Money.zero(currency),
        currentPrice = price,
        averagePrice = average,
        accruedInterest = currentNkd.toMoneyOrNull()?.takeUnless { it.isZero() }?.times(pieces),
        expectedYield = Money(expectedYield.toDecimal(), currency),
    )
}
```

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/OperationMapping.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState as ProtoOperationState
import ru.tinkoff.piapi.contract.v1.OperationType as ProtoOperationType

internal fun OperationItem.toOperation(accountId: Long): Operation = Operation(
    brokerOpId = id,
    accountId = accountId,
    parentBrokerOpId = parentOperationId.ifBlank { null },
    ts = date.toInstant(),
    type = OperationTypes.map(type),
    rawType = if (type == ProtoOperationType.UNRECOGNIZED) "UNRECOGNIZED:$typeValue" else type.name,
    state = when (state) {
        ProtoOperationState.OPERATION_STATE_EXECUTED -> OperationState.EXECUTED
        ProtoOperationState.OPERATION_STATE_CANCELED -> OperationState.CANCELED
        else -> OperationState.PROGRESS
    },
    instrumentUid = instrumentUid.ifBlank { null }?.let(::InstrumentUid),
    quantity = quantity.takeIf { it > 0 }?.let { BigDecimal.valueOf(it) },
    price = price.toMoneyOrNull()?.takeUnless { it.isZero() },
    amount = payment.toMoneyOrNull() ?: Money.zero(CurrencyCode.RUB),
)

/** T-API operation types folded into the domain set; everything not listed is OTHER with the raw type kept. */
internal object OperationTypes {

    private val mapping: Map<ProtoOperationType, OperationType> = buildMap {
        fun map(domain: OperationType, vararg proto: ProtoOperationType) = proto.forEach { put(it, domain) }

        map(
            OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_BUY, ProtoOperationType.OPERATION_TYPE_BUY_CARD,
            ProtoOperationType.OPERATION_TYPE_BUY_MARGIN, ProtoOperationType.OPERATION_TYPE_DELIVERY_BUY,
        )
        map(
            OperationType.SELL,
            ProtoOperationType.OPERATION_TYPE_SELL, ProtoOperationType.OPERATION_TYPE_SELL_CARD,
            ProtoOperationType.OPERATION_TYPE_SELL_MARGIN, ProtoOperationType.OPERATION_TYPE_DELIVERY_SELL,
        )
        map(OperationType.COUPON, ProtoOperationType.OPERATION_TYPE_COUPON)
        map(OperationType.DIVIDEND, ProtoOperationType.OPERATION_TYPE_DIVIDEND)
        map(OperationType.AMORTIZATION, ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT)
        map(OperationType.REPAYMENT, ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT_FULL)
        map(OperationType.BROKER_FEE, ProtoOperationType.OPERATION_TYPE_BROKER_FEE)
        map(
            OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_TAX, ProtoOperationType.OPERATION_TYPE_BOND_TAX,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX, ProtoOperationType.OPERATION_TYPE_BENEFIT_TAX,
            ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION, ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION_COUPON,
            ProtoOperationType.OPERATION_TYPE_TAX_PROGRESSIVE, ProtoOperationType.OPERATION_TYPE_BOND_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_BENEFIT_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO, ProtoOperationType.OPERATION_TYPE_TAX_REPO_HOLD,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_REFUND, ProtoOperationType.OPERATION_TYPE_TAX_REPO_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_HOLD_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_REFUND_PROGRESSIVE,
        )
        map(
            OperationType.INPUT,
            ProtoOperationType.OPERATION_TYPE_INPUT, ProtoOperationType.OPERATION_TYPE_INPUT_SWIFT,
            ProtoOperationType.OPERATION_TYPE_INPUT_ACQUIRING,
        )
        map(
            OperationType.OUTPUT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT, ProtoOperationType.OPERATION_TYPE_OUTPUT_SWIFT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT_ACQUIRING,
        )
    }

    fun map(type: ProtoOperationType): OperationType = mapping[type] ?: OperationType.OTHER
}
```

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMapping.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import java.time.Instant
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType

/** Instrument kinds the bot models; futures, options, structured products and others are not modelled. */
internal fun ProtoInstrumentType.toDomainType(): InstrumentType? = when (this) {
    ProtoInstrumentType.INSTRUMENT_TYPE_SHARE -> InstrumentType.SHARE
    ProtoInstrumentType.INSTRUMENT_TYPE_BOND -> InstrumentType.BOND
    ProtoInstrumentType.INSTRUMENT_TYPE_ETF -> InstrumentType.ETF
    ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY -> InstrumentType.CURRENCY
    else -> null
}

internal fun ProtoInstrument.toDomain(
    type: InstrumentType,
    sector: String?,
    nominal: Money?,
    flags: Set<BondFlag>,
    updatedAt: Instant,
): Instrument = Instrument(
    uid = InstrumentUid(uid),
    figi = figi,
    ticker = ticker,
    classCode = classCode,
    isin = isin.ifBlank { null },
    type = type,
    name = name,
    sector = sector?.ifBlank { null },
    lot = lot,
    currency = CurrencyCode.of(currency),
    nominal = nominal,
    flags = flags,
    emitterId = null,
    updatedAt = updatedAt,
)

internal fun Bond.bondFlags(): Set<BondFlag> = buildSet {
    if (floatingCouponFlag) add(BondFlag.FLOATING)
    if (amortizationFlag) add(BondFlag.AMORTIZING)
    if (perpetualFlag) add(BondFlag.PERPETUAL)
    if (subordinatedFlag) add(BondFlag.SUBORDINATED)
}

/** Current nominal (reduced by amortization); falls back to the initial nominal when T-API leaves it unset. */
internal fun Bond.currentNominal(): Money = nominal.toMoneyOrNull() ?: initialNominal.toMoney()
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :broker-tinvest:test`
Expected: PASS (all tests from Tasks 4 and 5).

- [ ] **Step 5: Commit**

```bash
git add broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMapping.kt \
  broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/OperationMapping.kt \
  broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMapping.kt \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/PortfolioMappingTest.kt \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/OperationMappingTest.kt \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMappingTest.kt
git commit -m "Map T-Invest portfolio, operations and instruments to domain types"
```

---

### Task 6: `TinvestBroker` — the `BrokerPort` adapter

RPC orchestration on top of the Task 5 mappers: request building, cursor paging, deadlines, retries, `NOT_FOUND`
handling and translation of gRPC failures into `BrokerException`. Tested against in-process fake services.

**Files:**
- Create: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt`
- Test: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/FakeTinvestServices.kt`
- Test: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt`

**Interfaces:**
- Consumes: `BrokerPort`, `BrokerAccount`, `BrokerException` (Task 4); `GrpcRetry`, `InProcessTinvest`, proto helpers
  (Task 4); mappers (Task 5).
- Produces: `class TinvestBroker(channel: io.grpc.Channel, clock: java.time.Clock, retry: GrpcRetry = GrpcRetry()) : BrokerPort`.

Behaviour:
- `accounts()` requests `ACCOUNT_STATUS_OPEN` and drops accounts with `ACCOUNT_ACCESS_LEVEL_NO_ACCESS`.
- `portfolio(account)` requests the portfolio in RUB; `takenAt = clock.instant()`.
- `operations(account, from, to)` pages `GetOperationsByCursor` (limit 1000, `without_trades = true`, commissions
  included) until `has_next` is false; result sorted by time, oldest first.
- `instrument(uid)` calls `GetInstrumentBy` (id type UID), then `ShareBy` / `EtfBy` / `BondBy` for sector, nominal and
  flags; `NOT_FOUND` or a kind that is not modelled → `null`.
- Every call has a 30 s deadline and goes through `GrpcRetry`; a remaining `StatusRuntimeException` becomes
  `BrokerException("T-Invest <CODE>: <description>")`. A persisted account (`id != null`) is required.

- [ ] **Step 1: Write the fake services**

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/FakeTinvestServices.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.grpc.stub.StreamObserver
import ru.tinkoff.piapi.contract.v1.Account as ProtoAccount
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.BondResponse
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetAccountsResponse
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorRequest
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorResponse
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentRequest
import ru.tinkoff.piapi.contract.v1.InstrumentResponse
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.OperationsServiceGrpc
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.PortfolioResponse
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.ShareResponse
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

private fun <T> StreamObserver<T>.reply(value: T) {
    onNext(value)
    onCompleted()
}

class FakeUsers : UsersServiceGrpc.UsersServiceImplBase() {
    val requests = mutableListOf<GetAccountsRequest>()
    var accounts: List<ProtoAccount> = emptyList()

    override fun getAccounts(request: GetAccountsRequest, responseObserver: StreamObserver<GetAccountsResponse>) {
        requests += request
        responseObserver.reply(GetAccountsResponse.newBuilder().addAllAccounts(accounts).build())
    }
}

class FakeOperations : OperationsServiceGrpc.OperationsServiceImplBase() {
    val portfolioRequests = mutableListOf<PortfolioRequest>()
    var portfolio: PortfolioResponse = PortfolioResponse.getDefaultInstance()
    /** Statuses returned by the next portfolio calls before the real answer. */
    val portfolioFailures = ArrayDeque<Status>()

    val operationRequests = mutableListOf<GetOperationsByCursorRequest>()
    /** Pages keyed by the request cursor; the first page has the key "". */
    var pages: Map<String, GetOperationsByCursorResponse> = emptyMap()

    override fun getPortfolio(request: PortfolioRequest, responseObserver: StreamObserver<PortfolioResponse>) {
        portfolioRequests += request
        val failure = portfolioFailures.removeFirstOrNull()
        if (failure != null) responseObserver.onError(failure.asRuntimeException()) else responseObserver.reply(portfolio)
    }

    override fun getOperationsByCursor(
        request: GetOperationsByCursorRequest,
        responseObserver: StreamObserver<GetOperationsByCursorResponse>,
    ) {
        operationRequests += request
        responseObserver.reply(pages.getValue(request.cursor))
    }
}

class FakeInstruments : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
    var instruments: Map<String, ProtoInstrument> = emptyMap()
    var shares: Map<String, Share> = emptyMap()
    var bonds: Map<String, Bond> = emptyMap()

    override fun getInstrumentBy(request: InstrumentRequest, responseObserver: StreamObserver<InstrumentResponse>) {
        val instrument = instruments[request.id]
            ?: return responseObserver.onError(Status.NOT_FOUND.withDescription("50002").asRuntimeException())
        responseObserver.reply(InstrumentResponse.newBuilder().setInstrument(instrument).build())
    }

    override fun shareBy(request: InstrumentRequest, responseObserver: StreamObserver<ShareResponse>) {
        responseObserver.reply(ShareResponse.newBuilder().setInstrument(shares.getValue(request.id)).build())
    }

    override fun bondBy(request: InstrumentRequest, responseObserver: StreamObserver<BondResponse>) {
        responseObserver.reply(BondResponse.newBuilder().setInstrument(bonds.getValue(request.id)).build())
    }
}
```

- [ ] **Step 2: Write the failing test**

`broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.Account as ProtoAccount
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorResponse
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState
import ru.tinkoff.piapi.contract.v1.OperationType
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.PortfolioResponse
import ru.tinkoff.piapi.contract.v1.Share

class TinvestBrokerTest {

    private val now = Instant.parse("2026-10-29T16:05:00Z")
    private val users = FakeUsers()
    private val operations = FakeOperations()
    private val instruments = FakeInstruments()
    private val server = InProcessTinvest(users, operations, instruments)
    private val broker = TinvestBroker(server.channel, Clock.fixed(now, ZoneOffset.UTC), GrpcRetry(sleeper = {}))
    private val account = Account(7, "2000123456", AccountKind.REAL, "Брокерский счёт", true)

    @AfterEach
    fun close() = server.close()

    @Test
    fun `accounts requests open accounts and skips those without access`() {
        users.accounts = listOf(
            ProtoAccount.newBuilder().setId("2000123456").setName("Брокерский счёт")
                .setOpenedDate(timestamp("2024-01-10T00:00:00Z"))
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("2000999999").setName("Чужой")
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS).build(),
        )

        broker.accounts() shouldBe listOf(BrokerAccount("2000123456", "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))
        users.requests.single().status shouldBe AccountStatus.ACCOUNT_STATUS_OPEN
    }

    @Test
    fun `portfolio is requested in rubles for the broker account id`() {
        operations.portfolio = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(moneyValue("1000")).setTotalAmountCurrencies(moneyValue("1000")).build()

        val snapshot = broker.portfolio(account)

        snapshot.accountId shouldBe 7
        snapshot.takenAt shouldBe now
        snapshot.totalValue shouldBe Money.of("1000", CurrencyCode.RUB)
        operations.portfolioRequests.single().accountId shouldBe "2000123456"
        operations.portfolioRequests.single().currency shouldBe PortfolioRequest.CurrencyRequest.RUB
    }

    @Test
    fun `transient failures are retried`() {
        operations.portfolioFailures += listOf(Status.UNAVAILABLE, Status.UNAVAILABLE)

        broker.portfolio(account)

        operations.portfolioRequests.size shouldBe 3
    }

    @Test
    fun `permanent failures become BrokerException`() {
        operations.portfolioFailures += Status.UNAUTHENTICATED.withDescription("40003")

        val error = shouldThrow<BrokerException> { broker.portfolio(account) }

        error.message shouldBe "T-Invest UNAUTHENTICATED: 40003"
        operations.portfolioRequests.size shouldBe 1
    }

    @Test
    fun `operations are paged with the cursor and returned oldest first`() {
        fun item(id: String, ts: String) = OperationItem.newBuilder().setId(id).setDate(timestamp(ts))
            .setType(OperationType.OPERATION_TYPE_COUPON).setState(OperationState.OPERATION_STATE_EXECUTED)
            .setPayment(moneyValue("10")).build()
        operations.pages = mapOf(
            "" to GetOperationsByCursorResponse.newBuilder().setHasNext(true).setNextCursor("c2")
                .addItems(item("op-new", "2026-10-28T10:00:00Z")).build(),
            "c2" to GetOperationsByCursorResponse.newBuilder().setHasNext(false)
                .addItems(item("op-old", "2026-10-01T10:00:00Z")).build(),
        )
        val from = Instant.parse("2024-01-10T00:00:00Z")

        broker.operations(account, from, now).map { it.brokerOpId } shouldBe listOf("op-old", "op-new")

        val (first, second) = operations.operationRequests
        first.accountId shouldBe "2000123456"
        first.hasCursor() shouldBe false
        first.from shouldBe timestamp("2024-01-10T00:00:00Z")
        first.to shouldBe timestamp("2026-10-29T16:05:00Z")
        first.limit shouldBe 1000
        first.withoutTrades shouldBe true
        second.cursor shouldBe "c2"
    }

    @Test
    fun `a share instrument gets its sector from ShareBy`() {
        instruments.instruments = mapOf("sber-uid" to baseInstrument("sber-uid", ProtoInstrumentType.INSTRUMENT_TYPE_SHARE))
        instruments.shares = mapOf("sber-uid" to Share.newBuilder().setSector("financial").build())

        val instrument = broker.instrument(InstrumentUid("sber-uid"))!!

        instrument.type shouldBe InstrumentType.SHARE
        instrument.sector shouldBe "financial"
        instrument.updatedAt shouldBe now
    }

    @Test
    fun `a bond instrument gets nominal and flags from BondBy`() {
        instruments.instruments = mapOf("bond-uid" to baseInstrument("bond-uid", ProtoInstrumentType.INSTRUMENT_TYPE_BOND))
        instruments.bonds = mapOf(
            "bond-uid" to Bond.newBuilder().setSector("government").setAmortizationFlag(true)
                .setNominal(moneyValue("1000")).build(),
        )

        val instrument = broker.instrument(InstrumentUid("bond-uid"))!!

        instrument.nominal shouldBe Money.of("1000", CurrencyCode.RUB)
        instrument.flags shouldBe setOf(BondFlag.AMORTIZING)
    }

    @Test
    fun `unknown uids and unmodelled kinds give null`() {
        instruments.instruments = mapOf("fut-uid" to baseInstrument("fut-uid", ProtoInstrumentType.INSTRUMENT_TYPE_FUTURES))

        broker.instrument(InstrumentUid("missing-uid")) shouldBe null
        broker.instrument(InstrumentUid("fut-uid")) shouldBe null
    }

    @Test
    fun `an unpersisted account is rejected`() {
        val error = shouldThrow<IllegalArgumentException> { broker.portfolio(account.copy(id = null)) }

        error.message!! shouldContain "2000123456"
    }

    private fun baseInstrument(uid: String, kind: ProtoInstrumentType) = ProtoInstrument.newBuilder()
        .setUid(uid).setFigi("FIGI-$uid").setTicker("T-$uid").setClassCode("TQBR").setName("Name $uid")
        .setLot(1).setCurrency("rub").setInstrumentKind(kind).build()
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :broker-tinvest:test --tests '*TinvestBrokerTest*'`
Expected: compilation FAILS with `Unresolved reference 'TinvestBroker'`.

- [ ] **Step 4: Write the implementation**

`broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt`:

```kotlin
package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.AbstractStub
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorRequest
import ru.tinkoff.piapi.contract.v1.InstrumentIdType
import ru.tinkoff.piapi.contract.v1.InstrumentRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationsServiceGrpc
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

/** Read-only T-Invest adapter. Only query RPCs are used; the class has no order or trading calls. */
class TinvestBroker(
    channel: Channel,
    private val clock: Clock,
    private val retry: GrpcRetry = GrpcRetry(),
) : BrokerPort {

    private val users = UsersServiceGrpc.newBlockingStub(channel)
    private val operationsApi = OperationsServiceGrpc.newBlockingStub(channel)
    private val instrumentsApi = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun accounts(): List<BrokerAccount> {
        val request = GetAccountsRequest.newBuilder().setStatus(AccountStatus.ACCOUNT_STATUS_OPEN).build()
        return call { users.deadline().getAccounts(request) }
            .accountsList
            .filter { it.accessLevel != AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS }
            .map { BrokerAccount(it.id, it.name, if (it.hasOpenedDate()) it.openedDate.toInstant() else null) }
    }

    override fun portfolio(account: Account): PortfolioSnapshot {
        val accountId = account.persistedId()
        val request = PortfolioRequest.newBuilder()
            .setAccountId(account.brokerAccountId)
            .setCurrency(PortfolioRequest.CurrencyRequest.RUB)
            .build()
        val response = call { operationsApi.deadline().getPortfolio(request) }
        return response.toSnapshot(accountId, clock.instant())
    }

    override fun operations(account: Account, from: Instant, to: Instant): List<Operation> {
        val accountId = account.persistedId()
        val items = mutableListOf<OperationItem>()
        var cursor = ""
        do {
            val request = GetOperationsByCursorRequest.newBuilder()
                .setAccountId(account.brokerAccountId)
                .setFrom(from.toTimestamp())
                .setTo(to.toTimestamp())
                .setLimit(PAGE_SIZE)
                .setWithoutTrades(true)
                .also { if (cursor.isNotEmpty()) it.setCursor(cursor) }
                .build()
            val page = call { operationsApi.deadline().getOperationsByCursor(request) }
            items += page.itemsList
            check(!page.hasNext || page.nextCursor.isNotEmpty()) { "T-Invest returned has_next without next_cursor" }
            cursor = page.nextCursor
        } while (page.hasNext)
        return items.map { it.toOperation(accountId) }.sortedBy { it.ts }
    }

    override fun instrument(uid: InstrumentUid): Instrument? {
        val request = InstrumentRequest.newBuilder()
            .setIdType(InstrumentIdType.INSTRUMENT_ID_TYPE_UID)
            .setId(uid.value)
            .build()
        val base = callOrNull { instrumentsApi.deadline().getInstrumentBy(request) }?.instrument ?: return null
        val type = base.instrumentKind.toDomainType() ?: return null
        val now = clock.instant()
        return when (type) {
            InstrumentType.SHARE -> callOrNull { instrumentsApi.deadline().shareBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, null, emptySet(), now) }
            InstrumentType.ETF -> callOrNull { instrumentsApi.deadline().etfBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, null, emptySet(), now) }
            InstrumentType.BOND -> callOrNull { instrumentsApi.deadline().bondBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, it.currentNominal(), it.bondFlags(), now) }
            InstrumentType.CURRENCY -> base.toDomain(type, null, null, emptySet(), now)
        }
    }

    private fun <S : AbstractStub<S>> S.deadline(): S = withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS)

    private fun <T> call(block: () -> T): T = try {
        retry.call(block)
    } catch (e: StatusRuntimeException) {
        throw e.toBrokerException()
    }

    private fun <T> callOrNull(block: () -> T): T? = try {
        retry.call(block)
    } catch (e: StatusRuntimeException) {
        if (e.status.code == Status.Code.NOT_FOUND) null else throw e.toBrokerException()
    }

    private fun StatusRuntimeException.toBrokerException() =
        BrokerException(listOfNotNull("T-Invest ${status.code}", status.description).joinToString(": "), this)

    private fun Account.persistedId(): Long = requireNotNull(id) { "Account $brokerAccountId is not persisted" }

    private companion object {
        const val DEADLINE_SECONDS = 30L
        const val PAGE_SIZE = 1000
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :broker-tinvest:test`
Expected: PASS (all broker-tinvest tests).

- [ ] **Step 6: Commit**

```bash
git add broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/FakeTinvestServices.kt \
  broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt
git commit -m "Add TinvestBroker read-only adapter"
```

---

### Task 7: `digest` module — `PortfolioSync`

Spec §8.1 for T-Invest data: sync accounts, persist the portfolio snapshot and the operations window immediately,
resolve held instruments into the catalogue, run the consistency check. One sync at a time (the daily job and
`/portfolio` may overlap; account and instrument upserts assume a single writer).

**Files:**
- Modify: `settings.gradle.kts`
- Create: `digest/build.gradle.kts`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/collect/PortfolioSync.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/Fakes.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt`

**Interfaces:**
- Consumes: `BrokerPort`, `BrokerAccount`, `BrokerException` (Task 4); repository ports incl.
  `OperationRepository.latestTs` / `replaceSince` (Task 2); `PortfolioConsistency`, `ConsistencyReport`,
  `UnresolvedInstrument` (Task 3).
- Produces (package `ru.enzolu.invest.digest.collect`):
  `data class AccountSync(val account: Account, val snapshot: PortfolioSnapshot, val consistency: ConsistencyReport, val instruments: Map<InstrumentUid, Instrument>, val savedOperations: Int)`;
  `class PortfolioSync(broker: BrokerPort, accounts: AccountRepository, instruments: InstrumentRepository, snapshots: PortfolioSnapshotRepository, operations: OperationRepository, clock: Clock)`
  with `fun syncAll(): List<AccountSync>` (throws `BrokerException` when T-Invest is unavailable) and
  `fun latestStored(): List<AccountSync>` (no broker calls; `savedOperations = 0`);
  constants `PortfolioSync.OPERATIONS_OVERLAP = 7 days`, `INSTRUMENT_TTL = 7 days`, `HISTORY_START = 2015-01-01T00:00:00Z`.
- Test fakes produced here are local to `digest` tests.

- [ ] **Step 1: Create the module**

`settings.gradle.kts`: add `include(":digest")` after `include(":broker-tinvest")`.

`digest/build.gradle.kts`:

```kotlin
plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":analytics"))
    implementation("org.slf4j:slf4j-api")
}
```

- [ ] **Step 2: Write the fakes**

`digest/src/test/kotlin/ru/enzolu/invest/digest/collect/Fakes.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

val SBER = InstrumentUid("sber-uid")
val OP_TS: Instant = Instant.parse("2026-10-28T10:00:00Z")

fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

fun sberInstrument(updatedAt: Instant, name: String = "Сбербанк") = Instrument(
    uid = SBER, figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR", isin = "RU0009029540",
    type = InstrumentType.SHARE, name = name, sector = "financial", lot = 1, currency = CurrencyCode.RUB,
    nominal = null, flags = emptySet(), emitterId = null, updatedAt = updatedAt,
)

/** One account with one SBER position worth 90 000 ₽ plus 10 000 ₽ cash, and one buy operation. */
class FakeBroker(private val now: Instant) : BrokerPort {
    var accounts = listOf(BrokerAccount("2000123456", "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))
    var failInstruments = false
    val operationRequests = mutableListOf<Pair<Instant, Instant>>()
    val instrumentRequests = mutableListOf<InstrumentUid>()

    override fun accounts() = accounts

    override fun portfolio(account: Account) = PortfolioSnapshot(
        accountId = account.id!!, tradingDate = now.moscowDate(), takenAt = now,
        totalValue = rub("100000"), cash = rub("10000"),
        positions = listOf(Position(SBER, BigDecimal("300"), rub("90000"), rub("300"), rub("280"), null, rub("6000"))),
    )

    override fun operations(account: Account, from: Instant, to: Instant): List<Operation> {
        operationRequests += from to to
        return listOf(
            Operation(
                brokerOpId = "op-1", accountId = account.id!!, parentBrokerOpId = null, ts = OP_TS,
                type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
                instrumentUid = SBER, quantity = BigDecimal("300"), price = rub("280"), amount = rub("-84000"),
            ),
        ).filter { it.ts >= from && it.ts < to }
    }

    override fun instrument(uid: InstrumentUid): Instrument? {
        instrumentRequests += uid
        if (failInstruments) throw BrokerException("T-Invest UNAVAILABLE")
        return if (uid == SBER) sberInstrument(now) else null
    }
}

class InMemoryAccounts : AccountRepository {
    private val rows = mutableListOf<Account>()

    override fun upsert(account: Account): Account {
        val index = rows.indexOfFirst { it.brokerAccountId == account.brokerAccountId }
        return if (index >= 0) {
            account.copy(id = rows[index].id).also { rows[index] = it }
        } else {
            account.copy(id = rows.size + 1L).also { rows += it }
        }
    }

    override fun findByBrokerAccountId(brokerAccountId: String) = rows.firstOrNull { it.brokerAccountId == brokerAccountId }

    override fun findAllActive() = rows.filter { it.active }
}

class InMemoryInstruments : InstrumentRepository {
    private val rows = mutableMapOf<InstrumentUid, Instrument>()

    override fun upsert(instrument: Instrument) {
        rows[instrument.uid] = instrument
    }

    override fun findByUid(uid: InstrumentUid) = rows[uid]

    override fun findByUids(uids: Collection<InstrumentUid>) = uids.mapNotNull { rows[it] }
}

class InMemorySnapshots : PortfolioSnapshotRepository {
    private val rows = mutableMapOf<Pair<Long, LocalDate>, PortfolioSnapshot>()

    override fun save(snapshot: PortfolioSnapshot) {
        rows[snapshot.accountId to snapshot.tradingDate] = snapshot
    }

    override fun findLatest(accountId: Long) = rows.values.filter { it.accountId == accountId }.maxByOrNull { it.tradingDate }

    override fun findRange(accountId: Long, from: LocalDate, to: LocalDate) =
        rows.values.filter { it.accountId == accountId && it.tradingDate in from..to }.sortedBy { it.tradingDate }
}

class InMemoryOperations : OperationRepository {
    private val rows = mutableListOf<Operation>()

    override fun saveAll(operations: List<Operation>) {
        operations.forEach { op ->
            rows.removeIf { it.accountId == op.accountId && it.brokerOpId == op.brokerOpId }
            rows += op
        }
    }

    override fun findSince(accountId: Long, from: Instant) =
        rows.filter { it.accountId == accountId && it.ts >= from }.sortedBy { it.ts }

    override fun latestTs(accountId: Long) = rows.filter { it.accountId == accountId }.maxOfOrNull { it.ts }

    override fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>) {
        rows.removeIf { it.accountId == accountId && it.ts >= from }
        saveAll(operations)
    }
}
```

- [ ] **Step 3: Write the failing test**

`digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class PortfolioSyncTest {

    private val now = Instant.parse("2026-10-29T16:05:00Z")
    private val broker = FakeBroker(now)
    private val accounts = InMemoryAccounts()
    private val instruments = InMemoryInstruments()
    private val snapshots = InMemorySnapshots()
    private val operations = InMemoryOperations()
    private val sync = PortfolioSync(broker, accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `first sync stores account, snapshot, operations and instruments`() {
        val result = sync.syncAll().single()

        result.account shouldBe Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true)
        snapshots.findLatest(1) shouldBe result.snapshot
        operations.findSince(1, Instant.EPOCH).map { it.brokerOpId } shouldBe listOf("op-1")
        result.savedOperations shouldBe 1
        broker.operationRequests.single() shouldBe (Instant.parse("2024-01-10T00:00:00Z") to now)
        instruments.findByUid(SBER) shouldBe sberInstrument(now)
        result.instruments shouldBe mapOf(SBER to sberInstrument(now))
        result.consistency.ok shouldBe true
    }

    @Test
    fun `an account without opening date syncs operations from the history start`() {
        broker.accounts = listOf(BrokerAccount("2000123456", "Брокерский счёт", null))

        sync.syncAll()

        broker.operationRequests.single().first shouldBe PortfolioSync.HISTORY_START
    }

    @Test
    fun `next sync requests operations from a week before the newest stored one`() {
        sync.syncAll()
        sync.syncAll()

        broker.operationRequests[1] shouldBe (OP_TS.minus(Duration.ofDays(7)) to now)
        operations.findSince(1, Instant.EPOCH).size shouldBe 1
    }

    @Test
    fun `fresh instruments are not fetched again`() {
        sync.syncAll()
        broker.instrumentRequests.clear()

        sync.syncAll()

        broker.instrumentRequests shouldBe emptyList()
    }

    @Test
    fun `stale instruments are refreshed`() {
        instruments.upsert(sberInstrument(now.minus(Duration.ofDays(8)), name = "Старое имя"))

        sync.syncAll()

        instruments.findByUid(SBER)!!.name shouldBe "Сбербанк"
    }

    @Test
    fun `a stale instrument is kept when the refresh fails`() {
        val stale = sberInstrument(now.minus(Duration.ofDays(8)), name = "Старое имя")
        instruments.upsert(stale)
        broker.failInstruments = true

        val result = sync.syncAll().single()

        result.instruments shouldBe mapOf(SBER to stale)
        result.consistency.ok shouldBe true
    }

    @Test
    fun `snapshot is stored even when instruments cannot be fetched`() {
        broker.failInstruments = true

        val result = sync.syncAll().single()

        snapshots.findLatest(1) shouldBe result.snapshot
        result.consistency.problems shouldContain UnresolvedInstrument(SBER)
    }

    @Test
    fun `real accounts missing at the broker are deactivated`() {
        accounts.upsert(Account(null, "2000999999", AccountKind.REAL, "Закрытый", true))

        sync.syncAll()

        accounts.findByBrokerAccountId("2000999999")!!.active shouldBe false
    }

    @Test
    fun `broker failures propagate`() {
        val failing = PortfolioSync(
            object : BrokerPort by broker {
                override fun accounts(): List<BrokerAccount> = throw BrokerException("T-Invest UNAVAILABLE")
            },
            accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC),
        )

        shouldThrow<BrokerException> { failing.syncAll() }
    }

    @Test
    fun `latestStored returns stored snapshots with resolved instruments`() {
        val synced = sync.syncAll().single()

        val stored = sync.latestStored().single()

        stored shouldBe synced.copy(savedOperations = 0)
    }

    @Test
    fun `latestStored skips accounts without snapshots`() {
        accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Брокерский счёт", true))

        sync.latestStored() shouldBe emptyList<AccountSync>()
    }
}
```

- [ ] **Step 4: Run test to verify it fails**

Run: `./gradlew :digest:test`
Expected: compilation FAILS with `Unresolved reference 'PortfolioSync'`.

- [ ] **Step 5: Write the implementation**

`digest/src/main/kotlin/ru/enzolu/invest/digest/collect/PortfolioSync.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** Result of syncing (or reading back) one account. */
data class AccountSync(
    val account: Account,
    val snapshot: PortfolioSnapshot,
    val consistency: ConsistencyReport,
    /** Catalogue entries of the snapshot's positions that could be resolved. */
    val instruments: Map<InstrumentUid, Instrument>,
    val savedOperations: Int,
)

/**
 * Spec §8.1 for T-Invest data: accounts, portfolio snapshot, operations, instruments, consistency check.
 * The snapshot and operations are persisted before instruments are resolved, so later failures do not lose them.
 * Syncs are serialized: repository upserts of accounts and instruments assume a single writer.
 */
class PortfolioSync(
    private val broker: BrokerPort,
    private val accounts: AccountRepository,
    private val instruments: InstrumentRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val clock: Clock,
) {
    private val lock = ReentrantLock()

    /** Syncs every open broker account; throws [BrokerException] when T-Invest is unavailable. */
    fun syncAll(): List<AccountSync> = lock.withLock {
        val now = clock.instant()
        val remote = broker.accounts()
        deactivateMissing(remote)
        remote.map { syncAccount(it, now) }
    }

    /** Latest stored snapshot of every active account, without calling the broker. */
    fun latestStored(): List<AccountSync> = accounts.findAllActive().mapNotNull { account ->
        val snapshot = snapshots.findLatest(account.persistedId()) ?: return@mapNotNull null
        val known = instruments.findByUids(snapshot.positions.map { it.instrumentUid }).associateBy { it.uid }
        AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, savedOperations = 0)
    }

    private fun deactivateMissing(remote: List<BrokerAccount>) {
        val remoteIds = remote.map { it.brokerAccountId }.toSet()
        accounts.findAllActive()
            .filter { it.kind == AccountKind.REAL && it.brokerAccountId !in remoteIds }
            .forEach { accounts.upsert(it.copy(active = false)) }
    }

    private fun syncAccount(remote: BrokerAccount, now: Instant): AccountSync {
        val account = accounts.upsert(Account(null, remote.brokerAccountId, AccountKind.REAL, remote.name, active = true))
        val accountId = account.persistedId()

        val snapshot = broker.portfolio(account)
        snapshots.save(snapshot)

        val from = operations.latestTs(accountId)?.minus(OPERATIONS_OVERLAP) ?: remote.openedAt ?: HISTORY_START
        val window = broker.operations(account, from, now)
        operations.replaceSince(accountId, from, window)

        val uids = snapshot.positions.map { it.instrumentUid } + window.mapNotNull { it.instrumentUid }
        val known = resolve(uids.toSet(), now)
        val held = snapshot.positions.mapNotNull { known[it.instrumentUid] }.associateBy { it.uid }
        return AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, held), held, window.size)
    }

    /** Catalogue entries for [uids]: fresh stored ones as is, others fetched; a failed refresh keeps the stored entry. */
    private fun resolve(uids: Set<InstrumentUid>, now: Instant): Map<InstrumentUid, Instrument> {
        val stored = instruments.findByUids(uids).associateBy { it.uid }
        return uids.mapNotNull { uid ->
            val cached = stored[uid]
            if (cached != null && Duration.between(cached.updatedAt, now) < INSTRUMENT_TTL) {
                cached
            } else {
                fetch(uid)?.also(instruments::upsert) ?: cached
            }
        }.associateBy { it.uid }
    }

    private fun fetch(uid: InstrumentUid): Instrument? = try {
        broker.instrument(uid)
    } catch (e: BrokerException) {
        log.warn("Instrument {} not fetched: {}", uid, e.message)
        null
    }

    private fun Account.persistedId(): Long = requireNotNull(id) { "Account $brokerAccountId is not persisted" }

    companion object {
        private val log = LoggerFactory.getLogger(PortfolioSync::class.java)

        /** Re-read window: PROGRESS operations settle later and T-API operation ids may change. */
        val OPERATIONS_OVERLAP: Duration = Duration.ofDays(7)

        /** Bond nominals change on amortization; catalogue entries are refreshed weekly. */
        val INSTRUMENT_TTL: Duration = Duration.ofDays(7)

        /** History start when the broker does not report the account opening date. */
        val HISTORY_START: Instant = Instant.parse("2015-01-01T00:00:00Z")
    }
}
```

- [ ] **Step 6: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS (11 tests).

- [ ] **Step 7: Commit**

```bash
git add settings.gradle.kts digest/build.gradle.kts \
  digest/src/main/kotlin/ru/enzolu/invest/digest/collect/PortfolioSync.kt \
  digest/src/test/kotlin/ru/enzolu/invest/digest/collect/Fakes.kt \
  digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt
git commit -m "Add digest module with portfolio sync"
```

---

### Task 8: Portfolio rendering (Telegram HTML, Russian)

Code-rendered portfolio text for `/portfolio` (spec §8.6: tables are rendered by code; text is escaped; only
code-generated markup). Every tag opens and closes on one line, so the Telegram splitter (Task 9) can cut at line breaks.

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/Html.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioRenderer.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/RuFormatTest.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioRendererTest.kt`

**Interfaces:**
- Consumes: `AccountSync` (Task 7); `ConsistencyReport`, `UnresolvedInstrument`, `TotalMismatch`, `PortfolioConsistency` (Task 3).
- Produces (package `ru.enzolu.invest.digest.render`): `fun escapeHtml(text: String): String`;
  `internal object RuFormat { fun money(money: Money): String; fun quantity(quantity: BigDecimal): String; fun percent(ratio: Ratio): String }`;
  `class PortfolioRenderer { fun render(syncs: List<AccountSync>, stale: Boolean): String }`.

Format (grouping separator is a no-break space U+00A0, shown as `_` in the tests):

```
<b>Портфель</b>
[T-Invest недоступен — показан последний сохранённый снимок.]      ← only when stale

<b>{account name}</b> · 29.10.2026 19:05 МСК
Всего: 49 973,40 ₽ · деньги: 10 000,00 ₽
• SBER Сбербанк — 100 шт · 30 050,00 ₽ · 60,1 %                    ← base-currency positions by value, desc
• SU26244RMFS2 ОФЗ 26244 — 10 шт · 9 800,00 ₽ + НКД 123,40 ₽ · 19,9 %
• usd-uid — 1 шт · 100,00 $                                        ← foreign currency: no weight; unknown: uid
⚠️ … problem lines …
Итог не сверен: есть позиции в валюте, нужны курсы ЦБ.               ← when totalChecked == false
```

Weight = (market value + accrued interest) / account total.

- [ ] **Step 1: Write the failing tests**

`digest/src/test/kotlin/ru/enzolu/invest/digest/render/RuFormatTest.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

class RuFormatTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    @Test
    fun `money has two decimals, grouping and a currency sign`() {
        RuFormat.money(Money.of("1234567.891", CurrencyCode.RUB)) shouldBe nb("1_234_567,89 ₽")
        RuFormat.money(Money.of("-0.5", CurrencyCode.USD)) shouldBe "-0,50 $"
        RuFormat.money(Money.of("10", CurrencyCode.CNY)) shouldBe "10,00 CNY"
    }

    @Test
    fun `quantity drops trailing zeros`() {
        RuFormat.quantity(BigDecimal("1500.5")) shouldBe nb("1_500,5")
        RuFormat.quantity(BigDecimal("100")) shouldBe "100"
    }

    @Test
    fun `percent has one decimal`() {
        RuFormat.percent(Ratio.ofPercent("12.345")) shouldBe "12,3 %"
    }

    @Test
    fun `html special characters are escaped`() {
        escapeHtml("<a & b>") shouldBe "&lt;a &amp; b&gt;"
    }
}
```

`digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioRendererTest.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioRendererTest {

    private val renderer = PortfolioRenderer()
    private val sber = InstrumentUid("sber-uid")
    private val ofz = InstrumentUid("bond-uid")

    private fun nb(text: String) = text.replace('_', ' ')

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun instrument(uid: InstrumentUid, ticker: String, name: String, type: InstrumentType) = Instrument(
        uid = uid, figi = "FIGI-$uid", ticker = ticker, classCode = "TQBR", isin = null, type = type, name = name,
        sector = null, lot = 1, currency = CurrencyCode.RUB, nominal = if (type == InstrumentType.BOND) rub("1000") else null,
        flags = emptySet(), emitterId = null, updatedAt = Instant.parse("2026-10-29T10:00:00Z"),
    )

    private val instruments = mapOf(
        sber to instrument(sber, "SBER", "Сбербанк", InstrumentType.SHARE),
        ofz to instrument(ofz, "SU26244RMFS2", "ОФЗ 26244", InstrumentType.BOND),
    )

    private val bondPosition = Position(ofz, BigDecimal("10"), rub("9800"), rub("980"), null, rub("123.4"), null)
    private val sharePosition = Position(sber, BigDecimal("100"), rub("30050"), rub("300.5"), null, null, null)

    private fun sync(total: String, positions: List<Position>, known: Map<InstrumentUid, Instrument> = instruments): AccountSync {
        val snapshot = PortfolioSnapshot(
            accountId = 1, tradingDate = LocalDate.parse("2026-10-29"), takenAt = Instant.parse("2026-10-29T16:05:00Z"),
            totalValue = rub(total), cash = rub("10000"), positions = positions,
        )
        return AccountSync(
            account = Account(1, "2000123456", AccountKind.REAL, "Брокерский <счёт>", true),
            snapshot = snapshot,
            consistency = PortfolioConsistency.check(snapshot, known),
            instruments = known,
            savedOperations = 0,
        )
    }

    @Test
    fun `renders a consistent account with positions sorted by value`() {
        renderer.render(listOf(sync("49973.4", listOf(bondPosition, sharePosition))), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский &lt;счёт&gt;</b> · 29.10.2026 19:05 МСК
            Всего: 49_973,40 ₽ · деньги: 10_000,00 ₽
            • SBER Сбербанк — 100 шт · 30_050,00 ₽ · 60,1 %
            • SU26244RMFS2 ОФЗ 26244 — 10 шт · 9_800,00 ₽ + НКД 123,40 ₽ · 19,9 %
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a total mismatch`() {
        renderer.render(listOf(sync("100000", listOf(bondPosition, sharePosition))), stale = false) shouldContain nb(
            "⚠️ Сумма позиций и денег 49_973,40 ₽ расходится с итогом брокера 100_000,00 ₽ на 50,0 %.",
        )
    }

    @Test
    fun `foreign and unknown positions have no weight and are flagged`() {
        val usd = Position(InstrumentUid("usd-uid"), BigDecimal("1"), Money.of("100", CurrencyCode.USD), null, null, null, null)

        val text = renderer.render(listOf(sync("20000", listOf(usd))), stale = false)

        text shouldContain "• usd-uid — 1 шт · 100,00 $\n"
        text shouldContain "⚠️ Инструмент не найден в справочнике T-Invest: usd-uid."
        text shouldContain "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
    }

    @Test
    fun `stale and empty output says so`() {
        renderer.render(emptyList(), stale = true) shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.
        """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test`
Expected: compilation FAILS (`RuFormat`, `escapeHtml`, `PortfolioRenderer` unresolved).

- [ ] **Step 3: Write the implementation**

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/Html.kt`:

```kotlin
package ru.enzolu.invest.digest.render

/** Escapes text for Telegram HTML parse mode: outside tags only `<`, `>` and `&` must be escaped. */
fun escapeHtml(text: String): String = buildString(text.length) {
    text.forEach { c ->
        when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            else -> append(c)
        }
    }
}
```

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

/** Russian number formatting for bot output: comma decimals, no-break space grouping. Display rounding only. */
internal object RuFormat {

    private const val NO_BREAK_SPACE = ' '

    fun money(money: Money): String = "${decimal(money.amount, 2)} ${currencySign(money.currency)}"

    fun quantity(quantity: BigDecimal): String = format("#,##0.#########", quantity)

    fun percent(ratio: Ratio): String = "${decimal(ratio.toPercent(), 1)} %"

    private fun decimal(value: BigDecimal, scale: Int): String =
        format("#,##0." + "0".repeat(scale), value.setScale(scale, RoundingMode.HALF_EVEN))

    /** DecimalFormat is not thread-safe, so one instance per call. */
    private fun format(pattern: String, value: BigDecimal): String {
        val symbols = DecimalFormatSymbols(Locale.ROOT).apply {
            groupingSeparator = NO_BREAK_SPACE
            decimalSeparator = ','
        }
        return DecimalFormat(pattern, symbols).apply { roundingMode = RoundingMode.HALF_EVEN }.format(value)
    }

    private fun currencySign(currency: CurrencyCode): String = when (currency) {
        CurrencyCode.RUB -> "₽"
        CurrencyCode.USD -> "$"
        CurrencyCode("EUR") -> "€"
        else -> currency.code
    }
}
```

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioRenderer.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.consistency.ConsistencyProblem
import ru.enzolu.invest.analytics.consistency.TotalMismatch
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

/** `/portfolio` text in Telegram HTML. Every tag stays within one line (the message splitter cuts at line breaks). */
class PortfolioRenderer {

    fun render(syncs: List<AccountSync>, stale: Boolean): String = buildString {
        append("<b>Портфель</b>")
        if (stale) append("\nT-Invest недоступен — показан последний сохранённый снимок.")
        if (syncs.isEmpty()) append("\nСчетов нет.")
        syncs.forEach { append("\n\n").append(account(it)) }
    }

    private fun account(sync: AccountSync): String {
        val snapshot = sync.snapshot
        val total = snapshot.totalValue
        val lines = mutableListOf(
            "<b>${escapeHtml(sync.account.name)}</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "Всего: ${RuFormat.money(total)} · деньги: ${RuFormat.money(snapshot.cash)}",
        )
        val (inBase, foreign) = snapshot.positions.partition { it.marketValue.currency == total.currency }
        (inBase.sortedByDescending { value(it).amount } + foreign)
            .forEach { lines += position(it, sync.instruments[it.instrumentUid], total) }
        sync.consistency.problems.forEach { lines += problem(it) }
        if (!sync.consistency.totalChecked) lines += "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
        return lines.joinToString("\n")
    }

    private fun position(position: Position, instrument: Instrument?, total: Money): String {
        val label = instrument?.let { "${escapeHtml(it.ticker)} ${escapeHtml(it.name)}" }
            ?: escapeHtml(position.instrumentUid.value)
        val accrued = position.accruedInterest?.let { " + НКД ${RuFormat.money(it)}" } ?: ""
        val weight = if (position.marketValue.currency == total.currency && !total.isZero()) {
            " · ${RuFormat.percent(Ratio.of(value(position), total))}"
        } else {
            ""
        }
        return "• $label — ${RuFormat.quantity(position.quantity)} шт · ${RuFormat.money(position.marketValue)}$accrued$weight"
    }

    private fun problem(problem: ConsistencyProblem): String = when (problem) {
        is UnresolvedInstrument -> "⚠️ Инструмент не найден в справочнике T-Invest: ${escapeHtml(problem.uid.value)}."
        is TotalMismatch -> "⚠️ Сумма позиций и денег ${RuFormat.money(problem.computed)} расходится " +
            "с итогом брокера ${RuFormat.money(problem.reported)} на ${RuFormat.percent(problem.deviation)}."
    }

    private fun value(position: Position): Money =
        position.accruedInterest?.let { position.marketValue + it } ?: position.marketValue

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS (Task 7 and Task 8 tests).

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/render \
  digest/src/test/kotlin/ru/enzolu/invest/digest/render
git commit -m "Render portfolio as Telegram HTML in Russian"
```

---

### Task 9: Telegram Bot API client

Two Bot API methods over Spring `RestClient`: `getUpdates` (long polling) and `sendMessage` (HTML). JSON is
(de)serialized with kotlinx.serialization from/to `String` bodies, so no HTTP message converter configuration matters.
The bot token is part of the URL (`/bot<token>/<method>`); every exception leaving the client has it masked and
carries no cause (causes print their own messages with the URL).

**Files:**
- Modify: `settings.gradle.kts`
- Create: `telegram/build.gradle.kts`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/TelegramApi.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/SecretMasker.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/RestTelegramApi.kt`
- Test: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/api/RestTelegramApiTest.kt`

**Interfaces:**
- Consumes: nothing from earlier tasks except the `digest` dependency (used in Task 10).
- Produces (package `ru.enzolu.invest.telegram.api`):
  `@Serializable data class Update(updateId: Long, message: Message? = null)`,
  `@Serializable data class Message(messageId: Long, chat: Chat, text: String? = null)`,
  `@Serializable data class Chat(id: Long)`;
  `interface TelegramApi { fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update>; fun sendMessage(chatId: Long, html: String) }`;
  `class TelegramException(message: String) : RuntimeException(message)`;
  `class RestTelegramApi(builder: RestClient.Builder, baseUrl: String, token: String, sleeper: (Duration) -> Unit = { Thread.sleep(it) }) : TelegramApi`;
  `internal fun maskSecret(text: String, secret: String): String`.

Behaviour:
- `getUpdates` posts `{"offset":…,"timeout":…,"allowed_updates":["message"]}` (`offset` omitted when null).
- `sendMessage` posts `{"chat_id":…,"text":…,"parse_mode":"HTML","link_preview_options":{"is_disabled":true}}`.
- A response with `"ok":false` throws `TelegramException("Telegram <method> failed: <error_code> <description>")`.
- HTTP 429 on `sendMessage` with `parameters.retry_after` sleeps that many seconds (capped at 60) and retries, at most
  3 retries; after that it throws. `getUpdates` never retries (the poller backs off, Task 10).
- Transport errors (`RestClientException`) become `TelegramException("Telegram <method> failed: <masked message>")`.

- [ ] **Step 1: Create the module**

`settings.gradle.kts`: add `include(":telegram")` after `include(":digest")`.

`telegram/build.gradle.kts`:

```kotlin
plugins {
    id("buildsrc.convention.spring-library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":digest"))
    // RestClient.Builder is part of RestTelegramApi's constructor.
    api("org.springframework:spring-web")
    implementation(libs.kotlinxSerializationJson)
    implementation("org.slf4j:slf4j-api")
}
```

`spring-test` (`MockRestServiceServer`) comes with `spring-boot-starter-test` from the `spring-library` convention.

- [ ] **Step 2: Write the failing test**

`telegram/src/test/kotlin/ru/enzolu/invest/telegram/api/RestTelegramApiTest.kt`:

```kotlin
package ru.enzolu.invest.telegram.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.IOException
import java.time.Duration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class RestTelegramApiTest {

    private val token = "123456:SECRET-token"
    private val base = "https://api.telegram.org/bot$token"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val sleeps = mutableListOf<Duration>()
    private val api = RestTelegramApi(builder, "https://api.telegram.org", token) { sleeps += it }

    @AfterEach
    fun verify() = server.verify()

    private fun json(body: String) = withSuccess(body, MediaType.APPLICATION_JSON)

    private fun tooManyRequests() = withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
        .body("""{"ok":false,"error_code":429,"description":"Too Many Requests: retry after 2","parameters":{"retry_after":2}}""")

    @Test
    fun `getUpdates long-polls and parses messages`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("""{"offset":42,"timeout":50,"allowed_updates":["message"]}"""))
            .andRespond(json(
                """
                {"ok":true,"result":[
                  {"update_id":42,"message":{"message_id":7,"date":1,"chat":{"id":1001,"type":"private"},"text":"/portfolio"}},
                  {"update_id":43,"edited_message":{"message_id":8,"date":1,"chat":{"id":1001,"type":"private"},"text":"x"}}
                ]}
                """,
            ))

        api.getUpdates(offset = 42, timeoutSeconds = 50) shouldContainExactly listOf(
            Update(42, Message(7, Chat(1001), "/portfolio")),
            Update(43, null),
        )
    }

    @Test
    fun `getUpdates without offset omits it`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(content().json("""{"timeout":0,"allowed_updates":["message"]}""", JsonCompareMode.STRICT))
            .andRespond(json("""{"ok":true,"result":[]}"""))

        api.getUpdates(offset = null, timeoutSeconds = 0) shouldBe emptyList()
    }

    @Test
    fun `sendMessage posts HTML without link previews`() {
        server.expect(requestTo("$base/sendMessage"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json(
                """{"chat_id":1001,"text":"<b>Портфель</b>","parse_mode":"HTML","link_preview_options":{"is_disabled":true}}""",
                JsonCompareMode.STRICT,
            ))
            .andRespond(json("""{"ok":true,"result":{"message_id":9,"date":1,"chat":{"id":1001,"type":"private"}}}"""))

        api.sendMessage(1001, "<b>Портфель</b>")
    }

    @Test
    fun `sendMessage waits retry_after on 429 and retries`() {
        server.expect(ExpectedCount.twice(), requestTo("$base/sendMessage")).andRespond(tooManyRequests())
        server.expect(requestTo("$base/sendMessage")).andRespond(json("""{"ok":true,"result":{}}"""))

        api.sendMessage(1001, "text")

        sleeps shouldContainExactly listOf(Duration.ofSeconds(2), Duration.ofSeconds(2))
    }

    @Test
    fun `sendMessage gives up after three retries`() {
        server.expect(ExpectedCount.times(4), requestTo("$base/sendMessage")).andRespond(tooManyRequests())

        val error = shouldThrow<TelegramException> { api.sendMessage(1001, "text") }

        error.message shouldBe "Telegram sendMessage failed: 429 Too Many Requests: retry after 2"
    }

    @Test
    fun `api errors are reported with code and description`() {
        server.expect(requestTo("$base/sendMessage")).andRespond(
            withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("""{"ok":false,"error_code":400,"description":"Bad Request: can't parse entities"}"""),
        )

        val error = shouldThrow<TelegramException> { api.sendMessage(1001, "<b>") }

        error.message shouldBe "Telegram sendMessage failed: 400 Bad Request: can't parse entities"
    }

    @Test
    fun `transport errors never contain the token`() {
        server.expect(requestTo("$base/getUpdates")).andRespond(withException(IOException("connect to $base/getUpdates failed")))

        val error = shouldThrow<TelegramException> { api.getUpdates(offset = null, timeoutSeconds = 50) }

        error.message shouldContain "Telegram getUpdates failed"
        error.message shouldNotContain token
        error.cause shouldBe null
    }

    @Test
    fun `maskSecret replaces every occurrence and ignores a blank secret`() {
        maskSecret("a $token b $token", token) shouldBe "a *** b ***"
        maskSecret("text", "") shouldBe "text"
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :telegram:test`
Expected: compilation FAILS (`RestTelegramApi`, `Update`, `maskSecret` unresolved).

- [ ] **Step 4: Write the implementation**

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/TelegramApi.kt`:

```kotlin
package ru.enzolu.invest.telegram.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The two Bot API methods the bot uses. Implementations never put the bot token into exception messages. */
interface TelegramApi {
    /** Long-polls for new messages; returns an empty list when [timeoutSeconds] elapse without updates. */
    fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update>

    /** Sends one message in HTML parse mode; [html] must fit Telegram's 4096-character limit. */
    fun sendMessage(chatId: Long, html: String)
}

class TelegramException(message: String) : RuntimeException(message)

/** Only `message` updates are requested; other update kinds arrive with [message] = null. */
@Serializable
data class Update(@SerialName("update_id") val updateId: Long, val message: Message? = null)

@Serializable
data class Message(@SerialName("message_id") val messageId: Long, val chat: Chat, val text: String? = null)

@Serializable
data class Chat(val id: Long)
```

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/SecretMasker.kt`:

```kotlin
package ru.enzolu.invest.telegram.api

/** Replaces every occurrence of [secret] in [text]; used for exception messages that may contain request URLs. */
internal fun maskSecret(text: String, secret: String): String =
    if (secret.isBlank()) text else text.replace(secret, "***")
```

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/api/RestTelegramApi.kt`:

```kotlin
package ru.enzolu.invest.telegram.api

import java.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

/**
 * Bot API client. The [builder] must carry a request factory whose read timeout exceeds the long-poll timeout;
 * tests bind `MockRestServiceServer` to it instead.
 */
class RestTelegramApi(
    builder: RestClient.Builder,
    baseUrl: String,
    private val token: String,
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) : TelegramApi {

    init {
        require(token.isNotBlank()) { "TELEGRAM_BOT_TOKEN is not set" }
    }

    private val client = builder.baseUrl("${baseUrl.trimEnd('/')}/bot$token").build()

    override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
        val request = buildJsonObject {
            if (offset != null) put("offset", offset)
            put("timeout", timeoutSeconds)
            putJsonArray("allowed_updates") { add("message") }
        }
        return call("getUpdates", request, ListSerializer(Update.serializer())).result ?: emptyList()
    }

    override fun sendMessage(chatId: Long, html: String) {
        val request = buildJsonObject {
            put("chat_id", chatId)
            put("text", html)
            put("parse_mode", "HTML")
            putJsonObject("link_preview_options") { put("is_disabled", true) }
        }
        var retries = 0
        while (true) {
            val response = call("sendMessage", request, JsonElement.serializer(), throwOnError = false)
            if (response.ok) return
            val retryAfter = response.parameters?.retryAfter
            if (response.errorCode != TOO_MANY_REQUESTS || retryAfter == null || retries == MAX_RETRIES) {
                throw response.failure("sendMessage")
            }
            retries++
            sleeper(Duration.ofSeconds(retryAfter.coerceIn(1, MAX_RETRY_AFTER_SECONDS)))
        }
    }

    private fun <T> call(
        method: String,
        request: JsonObject,
        resultSerializer: KSerializer<T>,
        throwOnError: Boolean = true,
    ): ApiResponse<T> {
        val body = try {
            client.post().uri("/{method}", method)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request.toString())
                // exchange() reads 4xx/5xx bodies too: Telegram reports errors as {"ok":false,...}.
                .exchange { _, response -> response.bodyTo(String::class.java) }
        } catch (e: RestClientException) {
            throw TelegramException("Telegram $method failed: ${maskSecret(e.message ?: e.javaClass.simpleName, token)}")
        }
        val response = try {
            JSON.decodeFromString(ApiResponse.serializer(resultSerializer), body ?: "")
        } catch (e: IllegalArgumentException) {
            // kotlinx SerializationException is an IllegalArgumentException; the body never contains the token.
            throw TelegramException("Telegram $method failed: unreadable response (${e.message})")
        }
        if (throwOnError && !response.ok) throw response.failure(method)
        return response
    }

    @Serializable
    private data class ApiResponse<T>(
        val ok: Boolean,
        val result: T? = null,
        @SerialName("error_code") val errorCode: Int? = null,
        val description: String? = null,
        val parameters: ResponseParameters? = null,
    ) {
        fun failure(method: String) = TelegramException("Telegram $method failed: $errorCode $description")
    }

    @Serializable
    private data class ResponseParameters(@SerialName("retry_after") val retryAfter: Long? = null)

    private companion object {
        const val TOO_MANY_REQUESTS = 429
        const val MAX_RETRIES = 3
        const val MAX_RETRY_AFTER_SECONDS = 60L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
```

Notes for the implementer:
- `ApiResponse.serializer(resultSerializer)` is the generated factory for a generic `@Serializable` class.
- If `exchange { … }` does not resolve to `RestClient.RequestHeadersSpec.exchange(ExchangeFunction<T>)` because of
  overloads, write `.exchange<String?>({ _, response -> response.bodyTo(String::class.java) }, true)`.
- The `failure` message for transport errors keeps the exception message (useful: "Connection refused", timeouts) but
  never the token; the test `transport errors never contain the token` guards it.

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :telegram:test`
Expected: PASS (8 tests).

- [ ] **Step 6: Commit**

```bash
git add settings.gradle.kts telegram/build.gradle.kts telegram/src
git commit -m "Add Telegram Bot API client with long polling and token masking"
```

---

### Task 10: Bot commands and long-polling loop

`/portfolio` and `/help` (spec §13.1); free text gets a fixed reply until the assistant arrives (plan 4). The bot
serves only `TELEGRAM_CHAT_ID`: messages from other chats are ignored and logged by chat id (never their text).

**Files:**
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/MessageSplitter.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/PortfolioCommand.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/TelegramPoller.kt`
- Test: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/MessageSplitterTest.kt`
- Test: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt`
- Test: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/TelegramPollerTest.kt`

**Interfaces:**
- Consumes: `TelegramApi`, `Update`, `Message`, `Chat`, `TelegramException` (Task 9); `AccountSync` (Task 7);
  `PortfolioRenderer`, `escapeHtml` (Task 8); `BrokerException` (Task 4).
- Produces (package `ru.enzolu.invest.telegram`):
  `fun splitMessage(text: String, limit: Int = TELEGRAM_MESSAGE_LIMIT): List<String>`, `const val TELEGRAM_MESSAGE_LIMIT = 4096`;
  `class PortfolioCommand(live: () -> List<AccountSync>, stored: () -> List<AccountSync>, renderer: PortfolioRenderer = PortfolioRenderer()) { fun run(): String }`;
  `class CommandRouter(portfolio: PortfolioCommand) { fun handle(text: String): String }`;
  `class TelegramPoller(api: TelegramApi, handler: (String) -> String, allowedChatId: Long, pollTimeoutSeconds: Int = 50, sleeper: (Duration) -> Unit = { Thread.sleep(it) }) : AutoCloseable`
  with `fun pollOnce(offset: Long?): Long?`, `internal fun runLoop()`, `fun start()`, `override fun close()`.
  App passes `router::handle` as `handler`.

`PortfolioCommand` takes functions (app passes `sync::syncAll` and `sync::latestStored`) so tests need no fakes of
`PortfolioSync`'s repositories.

Poller rules:
- The offset advances past every received update before it is handled, so a failing message is not re-run forever.
- Command failures reply with a short Russian error and are logged with the stack trace; send failures are logged
  and do not stop the loop.
- `getUpdates` failures back off 2, 4, 8, … seconds, capped at 60 s; a successful poll resets the backoff.

- [ ] **Step 1: Write the failing tests**

`telegram/src/test/kotlin/ru/enzolu/invest/telegram/MessageSplitterTest.kt`:

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MessageSplitterTest {

    @Test
    fun `short text is one message`() {
        splitMessage("a\nb", limit = 10) shouldContainExactly listOf("a\nb")
    }

    @Test
    fun `splits at line breaks without losing lines`() {
        splitMessage("aaaa\nbbbb\ncccc", limit = 9) shouldContainExactly listOf("aaaa\nbbbb", "cccc")
    }

    @Test
    fun `hard-cuts a line longer than the limit`() {
        splitMessage("abcdefg", limit = 3) shouldContainExactly listOf("abc", "def", "g")
    }

    @Test
    fun `never splits a surrogate pair`() {
        val parts = splitMessage("ab😀cd", limit = 3)

        parts shouldContainExactly listOf("ab", "😀c", "d")
        parts.joinToString("") shouldBe "ab😀cd"
    }

    @Test
    fun `blank lines between blocks survive`() {
        splitMessage("aaa\n\nbbb", limit = 4) shouldContainExactly listOf("aaa\n", "bbb")
    }
}
```

`telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt`:

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.port.BrokerException

class CommandRouterTest {

    private var liveCalls = 0
    private var live: () -> List<AccountSync> = { liveCalls++; emptyList() }
    private val router = CommandRouter(PortfolioCommand({ live() }, { emptyList() }))

    @Test
    fun `help lists the commands`() {
        router.handle("/help") shouldContain "/portfolio"
        router.handle("/start") shouldBe router.handle("/help")
    }

    @Test
    fun `portfolio syncs live`() {
        router.handle("/portfolio") shouldBe "<b>Портфель</b>\nСчетов нет."
        liveCalls shouldBe 1
    }

    @Test
    fun `command with bot suffix and arguments is recognised`() {
        router.handle("/portfolio@enzolu_invest_bot now") shouldStartWith "<b>Портфель</b>"
    }

    @Test
    fun `portfolio falls back to the stored snapshot with the reason`() {
        live = { throw BrokerException("T-Invest UNAVAILABLE: <down>") }

        router.handle("/portfolio") shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.

            Причина: T-Invest UNAVAILABLE: &lt;down&gt;
        """.trimIndent()
    }

    @Test
    fun `unknown command and free text get fixed replies`() {
        router.handle("/digest") shouldBe "Неизвестная команда. Список команд: /help"
        router.handle("Как дела у Сбера?") shouldBe
            "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
```


`telegram/src/test/kotlin/ru/enzolu/invest/telegram/TelegramPollerTest.kt`:

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
import org.junit.jupiter.api.Test
import ru.enzolu.invest.telegram.api.Chat
import ru.enzolu.invest.telegram.api.Message
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.TelegramException
import ru.enzolu.invest.telegram.api.Update

class TelegramPollerTest {

    private val owner = 1001L

    private class FakeApi : TelegramApi {
        val batches = ArrayDeque<() -> List<Update>>()
        val offsets = mutableListOf<Long?>()
        val sent = mutableListOf<Pair<Long, String>>()
        var failSend = false

        override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
            offsets += offset
            return batches.removeFirst()()
        }

        override fun sendMessage(chatId: Long, html: String) {
            if (failSend) throw TelegramException("Telegram sendMessage failed: 500 Internal")
            sent += chatId to html
        }
    }

    private val api = FakeApi()
    private val handled = mutableListOf<String>()
    private val sleeps = mutableListOf<Duration>()

    private fun poller(handler: (String) -> String = { handled += it; "ответ на $it" }) =
        TelegramPoller(api, handler, owner) { sleeps += it }

    private fun update(id: Long, chatId: Long, text: String?) = Update(id, Message(id, Chat(chatId), text))

    @Test
    fun `replies to the owner, skips non-text messages and advances the offset`() {
        api.batches += { listOf(update(10, owner, "/help"), update(11, owner, null)) }

        poller().pollOnce(offset = null) shouldBe 12

        api.offsets shouldContainExactly listOf(null)
        api.sent shouldContainExactly listOf(owner to "ответ на /help")
    }

    @Test
    fun `ignores other chats`() {
        api.batches += { listOf(update(10, 666, "/help")) }

        poller().pollOnce(offset = 5) shouldBe 11

        handled shouldBe emptyList()
        api.sent shouldBe emptyList()
    }

    @Test
    fun `empty poll keeps the offset`() {
        api.batches += { emptyList() }

        poller().pollOnce(offset = 7) shouldBe 7
    }

    @Test
    fun `command failure replies with an error and the offset still advances`() {
        api.batches += { listOf(update(10, owner, "/portfolio")) }

        poller { error("database is down") }.pollOnce(offset = null) shouldBe 11

        api.sent shouldContainExactly listOf(owner to "Не удалось выполнить команду: внутренняя ошибка, подробности в логах.")
    }

    @Test
    fun `send failure does not stop the batch`() {
        api.failSend = true
        api.batches += { listOf(update(10, owner, "/help"), update(11, owner, "/portfolio")) }

        poller().pollOnce(offset = null) shouldBe 12

        handled shouldContainExactly listOf("/help", "/portfolio")
    }

    @Test
    fun `long replies are sent as several messages in order`() {
        val reply = (1..1000).joinToString("\n") { "строка $it" }
        api.batches += { listOf(update(10, owner, "/portfolio")) }

        poller { reply }.pollOnce(offset = null)

        api.sent.size shouldBe splitMessage(reply).size
        api.sent.joinToString("\n") { it.second } shouldBe reply
    }

    @Test
    fun `failed polls back off exponentially up to a minute and reset after success`() {
        val poller = poller()
        repeat(7) { api.batches += { throw TelegramException("Telegram getUpdates failed: Connection refused") } }
        api.batches += { emptyList() }
        api.batches += { throw TelegramException("Telegram getUpdates failed: Connection refused") }
        api.batches += { poller.close(); emptyList() }

        poller.runLoop()

        sleeps shouldContainExactly listOf(2L, 4L, 8L, 16L, 32L, 60L, 60L, 2L).map(Duration::ofSeconds)
    }
}
```

`long replies are sent as several messages in order`: the reply is 1000 short lines (~11 000 characters), so it
splits into three parts; joining the parts with `\n` restores it because `splitMessage` cuts at line breaks and drops
only the break it cut at.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :telegram:test`
Expected: compilation FAILS (`splitMessage`, `CommandRouter`, `PortfolioCommand`, `TelegramPoller` unresolved).

- [ ] **Step 3: Write the implementation**

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/MessageSplitter.kt`:

```kotlin
package ru.enzolu.invest.telegram

const val TELEGRAM_MESSAGE_LIMIT = 4096

/**
 * Splits [text] into parts of at most [limit] UTF-16 chars, cutting at the last line break that fits (the break itself
 * is dropped). A single line longer than [limit] is hard-cut, never inside a surrogate pair. Rendered HTML keeps every
 * tag within one line, so line cuts never break markup.
 */
fun splitMessage(text: String, limit: Int = TELEGRAM_MESSAGE_LIMIT): List<String> {
    require(limit >= 2) { "Limit too small: $limit" }
    val parts = mutableListOf<String>()
    var rest = text
    while (rest.length > limit) {
        val lineBreak = rest.lastIndexOf('\n', limit)
        if (lineBreak > 0) {
            parts += rest.substring(0, lineBreak)
            rest = rest.substring(lineBreak + 1)
        } else {
            val cut = if (Character.isHighSurrogate(rest[limit - 1])) limit - 1 else limit
            parts += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
    }
    parts += rest
    return parts
}
```

Check against the tests: `"aaaa\nbbbb\ncccc"`, limit 9 → `lastIndexOf('\n', 9)` = 9 → `"aaaa\nbbbb"` + `"cccc"`;
`"aaa\n\nbbb"`, limit 4 → break at 4 → `"aaa\n"` + `"bbb"`; `"ab😀cd"`, limit 3 → `rest[2]` is a high surrogate →
`"ab"`, then `"😀c"`, `"d"`.

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/PortfolioCommand.kt`:

```kotlin
package ru.enzolu.invest.telegram

import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.port.BrokerException

/** `/portfolio`: live sync (which also stores today's snapshot); the last stored snapshot when T-Invest fails. */
class PortfolioCommand(
    private val live: () -> List<AccountSync>,
    private val stored: () -> List<AccountSync>,
    private val renderer: PortfolioRenderer = PortfolioRenderer(),
) {
    fun run(): String = try {
        renderer.render(live(), stale = false)
    } catch (e: BrokerException) {
        log.warn("Live portfolio sync failed, showing stored snapshot: {}", e.message)
        renderer.render(stored(), stale = true) + "\n\nПричина: ${escapeHtml(e.message ?: "неизвестна")}"
    }

    private companion object {
        val log = LoggerFactory.getLogger(PortfolioCommand::class.java)
    }
}
```

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt`:

```kotlin
package ru.enzolu.invest.telegram

/** Maps an incoming text to an HTML reply. Commands may carry a `@botname` suffix and arguments. */
class CommandRouter(private val portfolio: PortfolioCommand) {

    fun handle(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return FREE_TEXT
        return when (trimmed.substringBefore(' ').substringBefore('@').lowercase()) {
            "/start", "/help" -> HELP
            "/portfolio" -> portfolio.run()
            else -> UNKNOWN
        }
    }

    private companion object {
        val HELP = """
            <b>Команды</b>
            /portfolio — портфель по данным T-Invest (сохраняет снимок дня)
            /help — эта справка
        """.trimIndent()
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
```

`telegram/src/main/kotlin/ru/enzolu/invest/telegram/TelegramPoller.kt`:

```kotlin
package ru.enzolu.invest.telegram

import java.time.Duration
import org.slf4j.LoggerFactory
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.Update

/**
 * Long-polling loop on its own daemon thread. Serves only [allowedChatId]; other chats are ignored (logged by id,
 * never by text). Handles one update at a time, so commands never run concurrently.
 */
class TelegramPoller(
    private val api: TelegramApi,
    private val handler: (String) -> String,
    private val allowedChatId: Long,
    private val pollTimeoutSeconds: Int = 50,
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) : AutoCloseable {

    @Volatile
    private var running = false

    @Volatile
    private var thread: Thread? = null

    fun start() {
        check(thread == null) { "Poller already started" }
        running = true
        thread = Thread(::runLoop, "telegram-poller").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        running = false
        thread?.interrupt()
    }

    /** Polls until [close]; transport failures back off 2, 4, 8 … 60 s. */
    internal fun runLoop() {
        running = true
        var offset: Long? = null
        var failures = 0
        while (running) {
            try {
                offset = pollOnce(offset)
                failures = 0
            } catch (e: InterruptedException) {
                return
            } catch (e: RuntimeException) {
                failures++
                // TelegramException messages are already token-free; no stack trace for routine network failures.
                log.warn("Telegram poll failed ({} in a row): {}", failures, e.message)
                try {
                    sleeper(backoff(failures))
                } catch (e: InterruptedException) {
                    return
                }
            }
        }
    }

    /** Fetches and handles one batch; returns the offset for the next call. */
    fun pollOnce(offset: Long?): Long? {
        var next = offset
        api.getUpdates(offset, pollTimeoutSeconds).forEach { update ->
            next = update.updateId + 1
            handle(update)
        }
        return next
    }

    private fun handle(update: Update) {
        val message = update.message ?: return
        val text = message.text ?: return
        if (message.chat.id != allowedChatId) {
            log.warn("Ignored message from chat {}", message.chat.id)
            return
        }
        val reply = try {
            handler(text)
        } catch (e: Exception) {
            log.error("Command failed", e)
            COMMAND_FAILED
        }
        try {
            splitMessage(reply).forEach { api.sendMessage(message.chat.id, it) }
        } catch (e: RuntimeException) {
            log.warn("Reply not sent: {}", e.message)
        }
    }

    private fun backoff(failures: Int): Duration =
        Duration.ofSeconds(minOf(MAX_BACKOFF_SECONDS, 1L shl minOf(failures, 6)))

    private companion object {
        val log = LoggerFactory.getLogger(TelegramPoller::class.java)
        const val MAX_BACKOFF_SECONDS = 60L
        const val COMMAND_FAILED = "Не удалось выполнить команду: внутренняя ошибка, подробности в логах."
    }
}
```

`runLoop` sets `running = true` itself so tests can call it on the test thread; `close()` from inside a fake call
stops it after the current iteration. `InterruptedException` is checked in Java but Kotlin catches it like any other
exception; `Thread.sleep` in the default sleeper throws it on `close()`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :telegram:test`
Expected: PASS (Task 9 and Task 10 tests).

- [ ] **Step 5: Commit**

```bash
git add telegram/src
git commit -m "Add /portfolio and /help commands with a long-polling loop for the owner chat"
```

---

### Task 11: App wiring, configuration and the daily snapshot job

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/InvestApplication.kt`
- Modify: `app/src/main/resources/application.yml`
- Create: `app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/config/BrokerConfig.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/schedule/DailySnapshotJob.kt`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`
- Test: `app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt`
- Test: `app/src/test/kotlin/ru/enzolu/invest/PortfolioSyncIntegrationTest.kt`
- Test: `app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt`

**Interfaces:**
- Consumes: `TinvestChannels`, `TinvestBroker` (Tasks 4, 6); `PortfolioSync`, `AccountSync` (Task 7);
  `PortfolioRenderer` (Task 8); `RestTelegramApi`, `TelegramApi` (Task 9); `PortfolioCommand`, `CommandRouter`,
  `TelegramPoller` (Task 10); storage repository beans (plan 1, Task 2).
- Produces: `TinvestProperties(token, target)`, `TelegramProperties(enabled, botToken, chatId, baseUrl)`;
  `DailySnapshotJob.run()`; environment variables `TINVEST_TOKEN`, `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`,
  `TELEGRAM_ENABLED` (Task 12 documents them).

Startup rules:
- Blank `TINVEST_TOKEN` fails startup ("TINVEST_TOKEN is not set", from `TinvestChannels.create`).
- With Telegram enabled (default), blank `TELEGRAM_BOT_TOKEN` or `TELEGRAM_CHAT_ID` fails startup.
- `TELEGRAM_ENABLED=false` skips every Telegram bean (tests, or running without a bot).
- Property classes override `toString()` so tokens never appear in logs or failure analyses.
- The gRPC channel connects lazily; nothing calls T-Invest at startup.

- [ ] **Step 1: Write the failing tests**

`app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt`:

```kotlin
package ru.enzolu.invest.config

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class InvestPropertiesTest {

    @Test
    fun `toString never shows tokens`() {
        TinvestProperties(token = "t.SECRET").toString() shouldNotContain "SECRET"
        TelegramProperties(botToken = "123:SECRET", chatId = 42).toString().let {
            it shouldNotContain "SECRET"
            it shouldContain "chatId=42"
        }
    }
}
```

`app/src/test/kotlin/ru/enzolu/invest/PortfolioSyncIntegrationTest.kt`:

```kotlin
package ru.enzolu.invest

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.schedule.DailySnapshotJob
import ru.enzolu.invest.storage.PostgresTestcontainer

/** Real Spring wiring and PostgreSQL, fake broker: the collect step end to end without T-Invest. */
@SpringBootTest(properties = ["invest.tinvest.token=test-token", "invest.telegram.enabled=false"])
@Import(PostgresTestcontainer::class, PortfolioSyncIntegrationTest.FakeBrokerConfig::class)
class PortfolioSyncIntegrationTest @Autowired constructor(
    private val job: DailySnapshotJob,
    private val sync: PortfolioSync,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
) {

    @TestConfiguration(proxyBeanMethods = false)
    class FakeBrokerConfig {
        @Bean
        @Primary
        fun fakeBroker(): BrokerPort = FakeBroker()
    }

    class FakeBroker : BrokerPort {
        override fun accounts() = listOf(BrokerAccount(BROKER_ACCOUNT, "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))

        override fun portfolio(account: Account): PortfolioSnapshot {
            val now = Instant.now()
            return PortfolioSnapshot(
                accountId = account.id!!, tradingDate = now.moscowDate(), takenAt = now,
                totalValue = rub("100000"), cash = rub("10000"),
                positions = listOf(Position(SBER, BigDecimal("300"), rub("90000"), rub("300"), rub("280"), null, rub("6000"))),
            )
        }

        override fun operations(account: Account, from: Instant, to: Instant): List<Operation> = listOf(
            Operation(
                brokerOpId = "op-1", accountId = account.id!!, parentBrokerOpId = null, ts = OP_TS,
                type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
                instrumentUid = SBER, quantity = BigDecimal("300"), price = rub("280"), amount = rub("-84000"),
            ),
        ).filter { it.ts >= from && it.ts < to }

        override fun instrument(uid: InstrumentUid): Instrument? = if (uid != SBER) null else Instrument(
            uid = SBER, figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR", isin = "RU0009029540",
            type = InstrumentType.SHARE, name = "Сбербанк", sector = "financial", lot = 10, currency = CurrencyCode.RUB,
            nominal = null, flags = emptySet(), emitterId = null, updatedAt = Instant.now(),
        )
    }

    @Test
    fun `daily job stores account, snapshot, operations and instruments, and a second sync is idempotent`() {
        job.run()
        val second = sync.syncAll().single { it.account.brokerAccountId == BROKER_ACCOUNT }

        val accountId = accounts.findByBrokerAccountId(BROKER_ACCOUNT)!!.id!!
        snapshots.findLatest(accountId)!!.positions.map { it.instrumentUid } shouldContainExactly listOf(SBER)
        operations.findSince(accountId, Instant.EPOCH).map { it.brokerOpId } shouldContainExactly listOf("op-1")
        instruments.findByUid(SBER)!!.ticker shouldBe "SBER"
        second.consistency.ok shouldBe true
        sync.latestStored().single { it.account.brokerAccountId == BROKER_ACCOUNT }.instruments.keys shouldBe setOf(SBER)
    }

    private companion object {
        const val BROKER_ACCOUNT = "2000999001"
        val SBER = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13")
        val OP_TS: Instant = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)

        fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    }
}
```

The test class is not `@Transactional`: each repository call commits on its own, as in production, so the
`replaceSince` delete-then-insert really runs twice against PostgreSQL. It uses its own broker account id and only
asserts on that account.

`app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt`:

```kotlin
package ru.enzolu.invest

import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.TelegramPoller

/** Telegram beans are created when enabled; the poller targets a closed port and just backs off. */
@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.bot-token=123456:test-token",
        "invest.telegram.chat-id=1001",
        "invest.telegram.base-url=http://127.0.0.1:9",
    ],
)
@Import(PostgresTestcontainer::class)
class TelegramWiringTest @Autowired constructor(private val context: ApplicationContext) {

    @Test
    fun `telegram poller is wired and started`() {
        context.getBean(TelegramPoller::class.java) shouldNotBe null
    }
}
```

`app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`: change the annotation line to

```kotlin
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["invest.tinvest.token=test-token", "invest.telegram.enabled=false"],
)
```

- [ ] **Step 2: Run tests to verify they fail**

Run (Colima running, env vars from Prerequisites exported): `./gradlew :app:test`
Expected: compilation FAILS (`TinvestProperties`, `DailySnapshotJob`, `TelegramPoller` unresolved in `app`).

- [ ] **Step 3: Write the implementation**

`app/build.gradle.kts` dependencies become:

```kotlin
dependencies {
    implementation(project(":storage"))
    implementation(project(":broker-tinvest"))
    implementation(project(":telegram"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation(testFixtures(project(":storage")))
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}
```

`app/src/main/kotlin/ru/enzolu/invest/InvestApplication.kt`:

```kotlin
package ru.enzolu.invest

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
class InvestApplication

fun main(args: Array<String>) {
    runApplication<InvestApplication>(*args)
}
```

`app/src/main/resources/application.yml`: append

```yaml
invest:
  tinvest:
    token: ${TINVEST_TOKEN:}
  telegram:
    enabled: ${TELEGRAM_ENABLED:true}
    bot-token: ${TELEGRAM_BOT_TOKEN:}
    chat-id: ${TELEGRAM_CHAT_ID:0}
```

`app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt`:

```kotlin
package ru.enzolu.invest.config

import org.springframework.boot.context.properties.ConfigurationProperties
import ru.enzolu.invest.broker.tinvest.TinvestChannels

/** T-Invest access. The token must be read-only in stage 1. */
@ConfigurationProperties("invest.tinvest")
data class TinvestProperties(
    val token: String = "",
    val target: String = TinvestChannels.PRODUCTION_TARGET,
) {
    override fun toString() = "TinvestProperties(target=$target, token=***)"
}

@ConfigurationProperties("invest.telegram")
data class TelegramProperties(
    val enabled: Boolean = true,
    val botToken: String = "",
    /** The only chat the bot serves; 0 means not configured. */
    val chatId: Long = 0,
    val baseUrl: String = "https://api.telegram.org",
) {
    override fun toString() = "TelegramProperties(enabled=$enabled, chatId=$chatId, baseUrl=$baseUrl, botToken=***)"
}
```

`app/src/main/kotlin/ru/enzolu/invest/config/BrokerConfig.kt`:

```kotlin
package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.broker.tinvest.TinvestBroker
import ru.enzolu.invest.broker.tinvest.TinvestChannels
import ru.enzolu.invest.domain.port.BrokerPort

@Configuration(proxyBeanMethods = false)
class BrokerConfig {

    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** Connects lazily on the first call; fails fast here only when the token is missing. */
    @Bean(destroyMethod = "shutdownNow")
    fun tinvestChannel(properties: TinvestProperties): ManagedChannel =
        TinvestChannels.create(properties.target, properties.token)

    @Bean
    fun broker(tinvestChannel: ManagedChannel, clock: Clock): BrokerPort = TinvestBroker(tinvestChannel, clock)
}
```

`app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`:

```kotlin
package ru.enzolu.invest.config

import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository

@Configuration(proxyBeanMethods = false)
class DigestConfig {

    @Bean
    fun portfolioSync(
        broker: BrokerPort,
        accounts: AccountRepository,
        instruments: InstrumentRepository,
        snapshots: PortfolioSnapshotRepository,
        operations: OperationRepository,
        clock: Clock,
    ) = PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)

    @Bean
    fun portfolioRenderer() = PortfolioRenderer()
}
```

`app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt`:

```kotlin
package ru.enzolu.invest.config

import java.net.http.HttpClient
import java.time.Duration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.PortfolioCommand
import ru.enzolu.invest.telegram.TelegramPoller
import ru.enzolu.invest.telegram.api.RestTelegramApi
import ru.enzolu.invest.telegram.api.TelegramApi

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = ["invest.telegram.enabled"], matchIfMissing = true)
class TelegramConfig {

    @Bean
    fun telegramApi(properties: TelegramProperties): TelegramApi {
        val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
        val requestFactory = JdkClientHttpRequestFactory(http).apply {
            // Must exceed the long-poll timeout, or every idle poll ends in a read timeout.
            setReadTimeout(Duration.ofSeconds(POLL_TIMEOUT_SECONDS + 20L))
        }
        return RestTelegramApi(RestClient.builder().requestFactory(requestFactory), properties.baseUrl, properties.botToken)
    }

    @Bean
    fun commandRouter(sync: PortfolioSync, renderer: PortfolioRenderer) =
        CommandRouter(PortfolioCommand(sync::syncAll, sync::latestStored, renderer))

    @Bean(initMethod = "start", destroyMethod = "close")
    fun telegramPoller(api: TelegramApi, router: CommandRouter, properties: TelegramProperties): TelegramPoller {
        require(properties.chatId != 0L) { "TELEGRAM_CHAT_ID is not set" }
        return TelegramPoller(api, router::handle, properties.chatId, POLL_TIMEOUT_SECONDS)
    }

    private companion object {
        const val POLL_TIMEOUT_SECONDS = 50
    }
}
```

`@ConditionalOnBooleanProperty` is new in Boot 3.5 and present in 4.x. If it does not resolve, use
`@ConditionalOnProperty(name = ["invest.telegram.enabled"], havingValue = "true", matchIfMissing = true)`.

`app/src/main/kotlin/ru/enzolu/invest/schedule/DailySnapshotJob.kt`:

```kotlin
package ru.enzolu.invest.schedule

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.BrokerException

/**
 * Stores the evening portfolio snapshot on weekdays (spec deviation 4: no T-API trading calendar yet).
 * Plan 3 replaces this with the digest run, which collects through the same [PortfolioSync].
 */
@Component
class DailySnapshotJob(private val sync: PortfolioSync) {

    @Scheduled(cron = "0 5 19 * * MON-FRI", zone = "Europe/Moscow")
    fun run() {
        val synced = try {
            sync.syncAll()
        } catch (e: BrokerException) {
            log.error("Daily snapshot failed: {}", e.message)
            return
        }
        synced.forEach {
            if (it.consistency.ok) {
                log.info("Snapshot stored for account {}: {} positions, {} operations synced",
                    it.account.id, it.snapshot.positions.size, it.savedOperations)
            } else {
                log.warn("Snapshot stored for account {} with consistency problems: {}", it.account.id, it.consistency.problems)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(DailySnapshotJob::class.java)
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:test`
Expected: PASS (`InvestApplicationTest`, `InvestPropertiesTest`, `PortfolioSyncIntegrationTest`, `TelegramWiringTest`).
`TelegramWiringTest` logs `Telegram poll failed (1 in a row): Telegram getUpdates failed: I/O error …` with
`bot***` in the URL — check the log once: the test token `123456:test-token` must not appear.

- [ ] **Step 5: Verify the boot jar starts in Docker**

Spec §22 and `.claude/rules/kotlin-spring.md`: dependency changes are only proven by the boot jar. Real tokens may
not exist yet, so start the container with a dummy T-Invest token and Telegram disabled (the gRPC channel is lazy;
nothing calls T-Invest at startup). `-e` overrides `.env` values for this container only. Do not edit `.env`.

```bash
./gradlew :app:bootJar
docker compose build app
docker compose run -d --name invest-smoke -e TINVEST_TOKEN=dummy -e TELEGRAM_ENABLED=false app
sleep 90
docker inspect --format '{{.State.Health.Status}}' invest-smoke
docker logs invest-smoke 2>&1 | grep -E "Started InvestApplication|ERROR|Exception" | head -20
docker rm -f invest-smoke && docker compose down
```

Expected: `healthy`; the log has `Started InvestApplication` and no `ERROR` or `Exception` lines.

- [ ] **Step 6: Commit**

```bash
git add app/build.gradle.kts app/src
git commit -m "Wire T-Invest broker, portfolio sync, Telegram bot and daily snapshot job"
```

---

### Task 12: Documentation, `.env.example` and project rules

**Files:**
- Modify: `.env.example`
- Modify: `README.md`
- Modify: `CLAUDE.md`
- Modify: `.claude/rules/testing.md`
- Create: `.claude/rules/tinvest.md`
- Create: `.claude/rules/secrets.md`

**Interfaces:**
- Consumes: environment variables from Task 11; module layout from Tasks 3–10.
- Produces: documentation only.

Never create or edit `.env` (it holds the owner's secrets and is git-ignored); only `.env.example` changes.

- [ ] **Step 1: `.env.example`**

Replace the file with:

```bash
# Copy to .env and fill in. .env is git-ignored.
DB_USER=invest
DB_PASSWORD=change-me

# T-Invest API token, READ-ONLY ("Только чтение"). Never use a full-access token in stage 1.
TINVEST_TOKEN=
# Telegram bot token from @BotFather and the only chat id the bot answers.
TELEGRAM_BOT_TOKEN=
TELEGRAM_CHAT_ID=
# false: start without the Telegram bot (portfolio sync and the daily snapshot still run).
TELEGRAM_ENABLED=true
```

- [ ] **Step 2: `README.md`**

Insert after the "Что нужно" section:

````markdown
## Токены и настройки

Все секреты лежат в `.env` (он не попадает в git). Шаблон — `.env.example`: `cp -n .env.example .env`.

1. **Токен T-Invest API — только чтение.** Приложение T-Bank Инвестиции или
   <https://www.tbank.ru/invest/settings/api/> → «Токены T-Invest API» → «Создать токен» → доступ
   «Только чтение», выбрать нужные счета. Токен показывается один раз — сразу вставьте его в `TINVEST_TOKEN`.
   Токен с полным доступом на этом этапе не нужен и не должен использоваться.
2. **Бот Telegram.** Напишите [@BotFather](https://t.me/BotFather) команду `/newbot`, задайте имя.
   Полученный токен — в `TELEGRAM_BOT_TOKEN`.
3. **Ваш chat id.** Напишите своему боту любое сообщение, затем (токен не попадёт в историю команд):

   ```bash
   read -rs TG && curl -s "https://api.telegram.org/bot$TG/getUpdates" | grep -o '"chat":{"id":[0-9-]*'
   ```

   Число после `"id":` — в `TELEGRAM_CHAT_ID`. Бот отвечает только этому чату, остальные игнорирует.

## Что умеет бот сейчас

- `/portfolio` — портфель по всем открытым счетам: стоимость, деньги, позиции с долями, проверка сходимости
  с итогом брокера. Заодно сохраняет снимок дня. Если T-Invest недоступен — показывает последний сохранённый снимок.
- `/help` — список команд.
- По будням в 19:05 МСК бот сам сохраняет снимок портфеля и синхронизирует операции.
````

In "Запуск на сервере", change the comment of the first command to `# заполнить пароли и токены (см. выше)`.

- [ ] **Step 3: `CLAUDE.md`**

Replace the Modules table and the "Planned modules" line with:

```markdown
| Module | Responsibility |
|---|---|
| `domain` | Pure Kotlin value types, model, ports (`BrokerPort`, repositories). No Spring. |
| `analytics` | Pure deterministic calculations (portfolio consistency check). No Spring. |
| `storage` | JPA adapters for repository ports, Liquibase changelogs, `PostgresTestcontainer` test fixture |
| `broker-tinvest` | Read-only `BrokerPort` over the T-Invest gRPC contract jar and grpc-java. No Spring. |
| `digest` | Collect step (`PortfolioSync`) and Telegram HTML rendering. No Spring. |
| `telegram` | Bot API client (`RestClient`, long polling), commands, owner-chat whitelist |
| `app` | The only Spring Boot application: wiring, configuration, scheduling, Docker |

Planned modules (spec §5): `market-data`, `llm`, `assistant`.
```

Add to "Commands":

```markdown
- The app needs `TINVEST_TOKEN` (read-only), `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` in `.env`;
  `TELEGRAM_ENABLED=false` starts it without the bot. Never create or overwrite `.env`.
```

- [ ] **Step 4: `.claude/rules/tinvest.md`**

```markdown
---
paths:
  - "broker-tinvest/**"
---

# T-Invest gRPC adapter

- Use the contract jar `ru.tinkoff.piapi:java-sdk-grpc-contract` with grpc-java from the Boot BOM. Do not add
  `java-sdk-core`: it bundles Sentry reporting to an external host and Jackson 3.0.x.
- Auth is metadata: `authorization: Bearer <token>` and `x-app-name`. Production target `invest-public-api.tbank.ru:443`.
- TLS trusts JDK anchors plus the bundled Russian Trusted Root CA (`tinvest/russian-trusted-root-ca.pem`,
  sha256 `D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31`).
- `BrokerPort` is read-only: no order, sandbox-pay-in or any write RPC in stage 1.
- `OperationItem.id` may change over time: operations sync replaces a time window, never merges by id alone.
- Positions with `instrument_type == "currency"` are cash, not holdings.
- Every call has a 30 s deadline; UNAVAILABLE, DEADLINE_EXCEEDED and RESOURCE_EXHAUSTED retry 3 times with backoff.
- Tests use the in-process gRPC server (`grpc-inprocess`) with fake services; never call the real API in tests.
- Unverified until checked on real data (plan 2 header): bond `current_price` unit, `payment` sign,
  `total_amount_currencies` as the cash part.
```

- [ ] **Step 5: `.claude/rules/secrets.md`**

```markdown
# Secrets

- Secrets come only from environment variables (`.env`, git-ignored). `.env.example` lists every variable with an
  empty value. Never create, overwrite or print `.env`.
- The T-Invest token is read-only in stage 1.
- Tokens never reach logs or exception messages: property classes override `toString()`; the Telegram client masks
  the bot token (it is part of the URL) and drops exception causes; log `e.message` of `TelegramException`, not the
  underlying `RestClientException`.
- Do not enable DEBUG logging for `org.springframework.web.client`, `jdk.httpclient` or `io.grpc` in deployed
  configuration: they log URLs and headers.
- The bot answers only `TELEGRAM_CHAT_ID`; other chats are logged by id, never by message text.
```

- [ ] **Step 6: `.claude/rules/testing.md`**

Replace the line `- HTTP adapters (later plans): WireMock with recorded real responses.` with:

```markdown
- HTTP adapters: `MockRestServiceServer` bound to the `RestClient.Builder` (Telegram); later HTTP sources
  (MOEX ISS, CBR) use WireMock with recorded real responses.
- gRPC adapters: in-process server with fake service implementations.
- App-level tests set `invest.tinvest.token=test-token` and `invest.telegram.enabled=false` unless they test
  Telegram wiring; nothing in tests calls T-Invest or Telegram.
```

- [ ] **Step 7: Commit**

```bash
git add .env.example README.md CLAUDE.md .claude/rules/testing.md .claude/rules/tinvest.md .claude/rules/secrets.md
git commit -m "Document tokens, bot commands, new modules and adapter rules"
```

---

### Task 13: Final verification

**Files:** none (verification only; fixes go into the task that owns the file).

- [ ] **Step 1: Full build**

Run (Colima running, env vars from Prerequisites exported): `./gradlew clean build`
Expected: `BUILD SUCCESSFUL`; all modules' tests pass.

- [ ] **Step 2: Dependency rules**

```bash
./gradlew :domain:dependencies :analytics:dependencies --configuration runtimeClasspath | grep -E "springframework|grpc|hibernate|serialization" || echo "clean"
./gradlew :digest:dependencies --configuration runtimeClasspath | grep -E "springframework|grpc|hibernate" || echo "clean"
```

Expected: `clean` for both (the Boot BOM platform line `spring-boot-dependencies` is allowed and filtered out if
present: it adds no artifacts).

- [ ] **Step 3: Secrets check**

```bash
git log -p main..HEAD | grep -nE "t\.[A-Za-z0-9_-]{60,}|[0-9]{8,10}:[A-Za-z0-9_-]{35}" || echo "no tokens"
git status --short
```

Expected: `no tokens`; `.env` is not listed.

- [ ] **Step 4: Live check with real tokens (owner)**

This step needs the owner's read-only T-Invest token, bot token and chat id in `.env`. Ask the owner to add them
(README "Токены и настройки"); do not handle the token values yourself. Then:

```bash
./gradlew :app:bootJar
docker compose up -d --build
docker compose ps
```

Expected: both services `healthy`. The owner sends `/portfolio` to the bot and compares totals, cash and positions
with the T-Bank app. Record the result for the three unverified API facts (bond price unit, `payment` sign, cash part)
in the plan's "Unverified API facts" section and in `.claude/rules/tinvest.md`; a mismatch becomes a fix task.
