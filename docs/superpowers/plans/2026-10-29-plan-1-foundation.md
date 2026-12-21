# Plan 1 — Foundation Implementation Plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the Gradle template with the project skeleton: convention plugins, the `domain` module with money/price value types and the portfolio model, the `storage` module with Liquibase migrations and JPA repository adapters, the bootable `app` module, Docker deployment and the project instruction files.

**Architecture:** Gradle multi-module build with convention plugins in `buildSrc`. `domain` is pure Kotlin (no Spring). `storage` implements repository ports declared in `domain` with Spring Data JPA; schema is owned by Liquibase (YAML master + formatted-SQL changesets). `app` is the only Spring Boot application and wires everything.

**Tech Stack:** Kotlin 2.3.21, JDK 25 toolchain, Gradle 9.6, Spring Boot 4.1.2 (BOM as a Gradle platform), Spring Data JPA / Hibernate 7, Liquibase 5, PostgreSQL 17, kotlinx.serialization 1.11, JUnit 5 (Boot-managed), Kotest assertions 6.2.6, Testcontainers 2.0.5.

**Spec:** `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` (sections §4, §5, §6.4, §15, §22, §23).

**Plan series** (each plan is written after the previous one is implemented):
1. **Foundation (this plan)**
2. Data in & first bot: T-Invest, MOEX ISS, CBR adapters; snapshot persistence; Telegram `/portfolio`
3. Analytics: metrics, XIRR/TWR, bond math, `policy.yaml`, pro-forma, FactSheet
4. Research: OmniRoute (search, extraction, cost), claim verification, instrument profile, `/cost`
5. Decision & digest: `DecisionSet`, validation, rendering, theses/recommendations, scheduler, `/digest`, `/why`
6. Assistant & ideas: Telegram agent, `/deep`, screening, watchlist, `/ideas`

## Global Constraints

- Root package: `ru.enzolu.invest`; module packages `ru.enzolu.invest.<module>` (e.g. `ru.enzolu.invest.domain.money`).
- Kotlin version must equal the Spring Boot-managed Kotlin version: `2.3.21` for Boot `4.1.2`.
- JDK toolchain `25` (already used by the template).
- `domain` has no Spring, JPA or serialization dependencies.
- Money: `BigDecimal` only, never `Double`; `Money` scale 9 (`numeric(24,9)` in DB), `HALF_EVEN`.
- Fractions (`Ratio`) and percentage points (`Pp`) are distinct types.
- Time: `Instant` / `timestamptz` (UTC); market dates in `Europe/Moscow`.
- Liquibase: master changelog `storage/src/main/resources/db/changelog/db.changelog-master.yaml`; changesets are formatted SQL under `db/changelog/changes/`, one table per file, author `invest`, each with a `--rollback`.
- Enums are stored as `text` with `check` constraints.
- `spring.jpa.hibernate.ddl-auto=validate` everywhere — Hibernate never changes the schema.
- jsonb columns are mapped as `String` with `@JdbcTypeCode(SqlTypes.JSON)`; JSON is produced by kotlinx.serialization DTOs in `storage` (no Jackson in mapping code).
- AI-facing docs in English (`CLAUDE.md`, `.claude/rules/`, plans, comments); user-facing docs in Russian (`README.md`).
- Commit after every task; messages in English, imperative mood.

## Prerequisites (once per machine)

Docker runs through Colima. Testcontainers and `docker compose` need it running:

```bash
colima start
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
docker info --format '{{.ServerVersion}}'   # must print a version
```

Put the two `export` lines into `~/.zshrc` so IDE-launched Gradle runs see them.

## File Structure

```
settings.gradle.kts                         modify: modules domain, storage, app
gradle/libs.versions.toml                   modify: versions and libraries
buildSrc/build.gradle.kts                   modify: plugin artifacts on the classpath
buildSrc/src/main/kotlin/
  kotlin-jvm.gradle.kts                     modify: Boot BOM platform + test deps
  spring-library.gradle.kts                 create: Kotlin Spring module convention
  spring-app.gradle.kts                     create: Spring Boot application convention
utils/                                      delete (template)
app/src/main/kotlin/App.kt                  delete (template)

domain/build.gradle.kts
domain/src/main/kotlin/ru/enzolu/invest/domain/
  money/Money.kt                            CurrencyCode, Money, Iterable<Money>.sum
  money/FxRate.kt                           FxRate
  money/Ratio.kt                            Ratio, Pp
  price/Prices.kt                           PriceBasis, Price, BondPrice
  time/MarketTime.kt                        MOSCOW zone, Instant.moscowDate()
  instrument/Instrument.kt                  InstrumentUid, InstrumentType, BondFlag, Instrument
  portfolio/Portfolio.kt                    AccountKind, Account, Position, PortfolioSnapshot
  operation/Operation.kt                    OperationType, OperationState, Operation
  port/Repositories.kt                      AccountRepository, InstrumentRepository,
                                            PortfolioSnapshotRepository, OperationRepository
domain/src/test/kotlin/ru/enzolu/invest/domain/...   unit tests

storage/build.gradle.kts
storage/src/main/resources/db/changelog/
  db.changelog-master.yaml
  changes/001-account.sql, 002-instrument.sql, 003-portfolio-snapshot.sql, 004-operation.sql
storage/src/main/kotlin/ru/enzolu/invest/storage/
  json/JsonDtos.kt                          kotlinx DTOs for jsonb columns + mappers
  account/AccountEntity.kt, AccountJpaRepository.kt, JpaAccountRepository.kt
  instrument/InstrumentEntity.kt, InstrumentJpaRepository.kt, JpaInstrumentRepository.kt
  snapshot/PortfolioSnapshotEntity.kt, PortfolioSnapshotJpaRepository.kt, JpaPortfolioSnapshotRepository.kt
  operation/OperationEntity.kt, OperationJpaRepository.kt, JpaOperationRepository.kt
storage/src/testFixtures/kotlin/ru/enzolu/invest/storage/PostgresTestcontainer.kt
storage/src/test/kotlin/ru/enzolu/invest/storage/...  StorageTestApplication + integration tests

app/build.gradle.kts                        rewrite
app/src/main/kotlin/ru/enzolu/invest/InvestApplication.kt
app/src/main/resources/application.yml
app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt
app/Dockerfile
docker-compose.yml, .env.example, .dockerignore

CLAUDE.md, .claude/rules/*.md, README.md
```

---

### Task 1: Build skeleton and money value types

**Files:**
- Delete: `utils/` (whole directory), `app/src/main/kotlin/App.kt`
- Modify: `settings.gradle.kts`, `gradle/libs.versions.toml`, `buildSrc/build.gradle.kts`, `buildSrc/src/main/kotlin/kotlin-jvm.gradle.kts`
- Create: `buildSrc/src/main/kotlin/spring-library.gradle.kts`, `buildSrc/src/main/kotlin/spring-app.gradle.kts`
- Create: `domain/build.gradle.kts`, `domain/src/main/kotlin/ru/enzolu/invest/domain/money/{Money.kt,FxRate.kt,Ratio.kt}`, `domain/src/main/kotlin/ru/enzolu/invest/domain/price/Prices.kt`
- Test: `domain/src/test/kotlin/ru/enzolu/invest/domain/money/{MoneyTest.kt,FxRateTest.kt,RatioTest.kt}`, `domain/src/test/kotlin/ru/enzolu/invest/domain/price/BondPriceTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - convention plugin ids `buildsrc.convention.kotlin-jvm`, `buildsrc.convention.spring-library`, `buildsrc.convention.spring-app`;
  - `CurrencyCode(code: String)` with `RUB`, `USD`, `CNY`, `of(raw: String)`;
  - `Money(amount: BigDecimal, currency: CurrencyCode)`: `plus`, `minus`, `times(BigDecimal)`, `times(Ratio)`, `unaryMinus`, `isZero()`, `isNegative()`, `compareTo`; `Money.of(amount: String, currency)`, `Money.zero(currency)`, `Money.SCALE = 9`; `Iterable<Money>.sum(currency: CurrencyCode): Money`;
  - `FxRate(from, to, rate: BigDecimal, asOf: Instant)`: `convert(money: Money): Money`;
  - `Ratio(value: BigDecimal)`: `plus`, `minus(Ratio): Pp`, `toPercent()`, `compareTo`; `Ratio.of(part: Money, whole: Money)`, `Ratio.ofPercent(percent: String)`, `Ratio.ZERO`;
  - `Pp(value: BigDecimal)`: `plus`, `minus`, `unaryMinus`, `compareTo`;
  - `PriceBasis { MAIN_SESSION_CLOSE, LAST_TRADE, BID, ASK }`, `Price(value: Money, basis, asOf)`, `BondPrice(percentOfNominal: BigDecimal, basis, asOf)` with `cleanValue(nominal: Money)` and `dirtyValue(nominal: Money, accruedInterest: Money)`.

- [ ] **Step 1: Delete the template modules**

```bash
rm -rf utils app/src/main/kotlin/App.kt
```

- [ ] **Step 2: Rewrite `settings.gradle.kts`**

```kotlin
dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositories {
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "invest"

include(":domain")
```

`storage` and `app` are added to `settings.gradle.kts` in Tasks 3 and 4; until then the old `app/build.gradle.kts` is not part of the build.

- [ ] **Step 3: Rewrite `gradle/libs.versions.toml`**

```toml
[versions]
# Must equal the Kotlin version managed by Spring Boot (spring-boot-dependencies kotlin.version).
kotlin = "2.3.21"
springBoot = "4.1.2"
kotest = "6.2.6"

[libraries]
kotlinGradlePlugin = { module = "org.jetbrains.kotlin:kotlin-gradle-plugin", version.ref = "kotlin" }
kotlinAllopen = { module = "org.jetbrains.kotlin:kotlin-allopen", version.ref = "kotlin" }
kotlinNoarg = { module = "org.jetbrains.kotlin:kotlin-noarg", version.ref = "kotlin" }
kotlinSerializationPlugin = { module = "org.jetbrains.kotlin:kotlin-serialization", version.ref = "kotlin" }
springBootGradlePlugin = { module = "org.springframework.boot:spring-boot-gradle-plugin", version.ref = "springBoot" }
springBootDependencies = { module = "org.springframework.boot:spring-boot-dependencies", version.ref = "springBoot" }
# Versions below are managed by the Spring Boot BOM.
kotlinxSerializationJson = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json" }
kotestAssertions = { module = "io.kotest:kotest-assertions-core-jvm", version.ref = "kotest" }
```

- [ ] **Step 4: Rewrite `buildSrc/build.gradle.kts`**

```kotlin
plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    // Plugin artifacts on the buildSrc classpath are applied without versions in build scripts.
    implementation(libs.kotlinGradlePlugin)
    implementation(libs.kotlinAllopen)
    implementation(libs.kotlinNoarg)
    implementation(libs.kotlinSerializationPlugin)
    implementation(libs.springBootGradlePlugin)
}
```

- [ ] **Step 5: Rewrite `buildSrc/src/main/kotlin/kotlin-jvm.gradle.kts`**

```kotlin
package buildsrc.convention

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    kotlin("jvm")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

kotlin {
    jvmToolchain(25)
}

dependencies {
    // The Spring Boot BOM aligns versions in every module, including pure-Kotlin ones; it adds no dependencies.
    implementation(platform(libs.findLibrary("springBootDependencies").get()))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(libs.findLibrary("kotestAssertions").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.PASSED, TestLogEvent.SKIPPED)
    }
}
```

- [ ] **Step 6: Create `buildSrc/src/main/kotlin/spring-library.gradle.kts`**

```kotlin
package buildsrc.convention

plugins {
    id("buildsrc.convention.kotlin-jvm")
    kotlin("plugin.spring")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

dependencies {
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
```

- [ ] **Step 7: Create `buildSrc/src/main/kotlin/spring-app.gradle.kts`**

```kotlin
package buildsrc.convention

plugins {
    id("buildsrc.convention.spring-library")
    id("org.springframework.boot")
}
```

- [ ] **Step 8: Create `domain/build.gradle.kts`**

```kotlin
plugins {
    id("buildsrc.convention.kotlin-jvm")
}
```

- [ ] **Step 9: Write the failing money tests**

`domain/src/test/kotlin/ru/enzolu/invest/domain/money/MoneyTest.kt`:

```kotlin
package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class MoneyTest {

    @Test
    fun `currency code is normalized to upper case`() {
        CurrencyCode.of("rub") shouldBe CurrencyCode.RUB
    }

    @Test
    fun `invalid currency code is rejected`() {
        shouldThrow<IllegalArgumentException> { CurrencyCode("RU") }
    }

    @Test
    fun `adds amounts of the same currency`() {
        Money.of("100.50", CurrencyCode.RUB) + Money.of("0.25", CurrencyCode.RUB) shouldBe
            Money.of("100.75", CurrencyCode.RUB)
    }

    @Test
    fun `rejects arithmetic across currencies`() {
        shouldThrow<IllegalArgumentException> {
            Money.of("1", CurrencyCode.RUB) + Money.of("1", CurrencyCode.USD)
        }
    }

    @Test
    fun `rejects comparison across currencies`() {
        shouldThrow<IllegalArgumentException> {
            Money.of("1", CurrencyCode.RUB) < Money.of("2", CurrencyCode.USD)
        }
    }

    @Test
    fun `equality ignores input scale`() {
        Money.of("1.0", CurrencyCode.RUB) shouldBe Money.of("1.00", CurrencyCode.RUB)
    }

    @Test
    fun `amount is kept with nine decimals using half-even rounding`() {
        Money.of("0.1234567885", CurrencyCode.RUB).amount shouldBe BigDecimal("0.123456788")
        Money.of("0.1234567895", CurrencyCode.RUB).amount shouldBe BigDecimal("0.123456790")
    }

    @Test
    fun `multiplies by a ratio`() {
        Money.of("200", CurrencyCode.RUB) * Ratio.ofPercent("17.5") shouldBe Money.of("35", CurrencyCode.RUB)
    }

    @Test
    fun `sum of an empty list is zero in the given currency`() {
        emptyList<Money>().sum(CurrencyCode.RUB) shouldBe Money.zero(CurrencyCode.RUB)
    }

    @Test
    fun `sum adds all amounts`() {
        listOf(Money.of("1", CurrencyCode.RUB), Money.of("2.5", CurrencyCode.RUB)).sum(CurrencyCode.RUB) shouldBe
            Money.of("3.5", CurrencyCode.RUB)
    }
}
```

`domain/src/test/kotlin/ru/enzolu/invest/domain/money/FxRateTest.kt`:

```kotlin
package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test

class FxRateTest {

    private val usdRub = FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80.5307"), Instant.parse("2026-10-28T12:00:00Z"))

    @Test
    fun `converts money from the source currency`() {
        usdRub.convert(Money.of("10", CurrencyCode.USD)) shouldBe Money.of("805.307", CurrencyCode.RUB)
    }

    @Test
    fun `rejects money in another currency`() {
        shouldThrow<IllegalArgumentException> { usdRub.convert(Money.of("10", CurrencyCode.CNY)) }
    }

    @Test
    fun `rejects non-positive rate`() {
        shouldThrow<IllegalArgumentException> {
            FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal.ZERO, Instant.EPOCH)
        }
    }
}
```

`domain/src/test/kotlin/ru/enzolu/invest/domain/money/RatioTest.kt`:

```kotlin
package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class RatioTest {

    @Test
    fun `ratio of two amounts`() {
        Ratio.of(Money.of("17.5", CurrencyCode.RUB), Money.of("100", CurrencyCode.RUB)) shouldBe Ratio(BigDecimal("0.175"))
    }

    @Test
    fun `ratio requires the same currency`() {
        shouldThrow<IllegalArgumentException> {
            Ratio.of(Money.of("1", CurrencyCode.USD), Money.of("100", CurrencyCode.RUB))
        }
    }

    @Test
    fun `ratio of a zero whole is rejected`() {
        shouldThrow<IllegalArgumentException> {
            Ratio.of(Money.of("1", CurrencyCode.RUB), Money.zero(CurrencyCode.RUB))
        }
    }

    @Test
    fun `difference of two ratios is in percentage points`() {
        Ratio.ofPercent("20") - Ratio.ofPercent("17.5") shouldBe Pp(BigDecimal("2.5"))
    }

    @Test
    fun `percent view of a ratio`() {
        Ratio(BigDecimal("0.273")).toPercent().compareTo(BigDecimal("27.3")) shouldBe 0
    }

    @Test
    fun `equality ignores input scale`() {
        Ratio(BigDecimal("0.1")) shouldBe Ratio(BigDecimal("0.100"))
        Pp(BigDecimal("1")) shouldBe Pp(BigDecimal("1.00"))
    }
}
```

`domain/src/test/kotlin/ru/enzolu/invest/domain/price/BondPriceTest.kt`:

```kotlin
package ru.enzolu.invest.domain.price

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class BondPriceTest {

    private val price = BondPrice(BigDecimal("98.5"), PriceBasis.LAST_TRADE, Instant.parse("2026-10-28T15:40:00Z"))
    private val nominal = Money.of("1000", CurrencyCode.RUB)

    @Test
    fun `clean value is percent of current nominal`() {
        price.cleanValue(nominal) shouldBe Money.of("985", CurrencyCode.RUB)
    }

    @Test
    fun `dirty value adds accrued interest`() {
        price.dirtyValue(nominal, Money.of("12.34", CurrencyCode.RUB)) shouldBe Money.of("997.34", CurrencyCode.RUB)
    }

    @Test
    fun `negative bond price is rejected`() {
        shouldThrow<IllegalArgumentException> { BondPrice(BigDecimal("-1"), PriceBasis.LAST_TRADE, Instant.EPOCH) }
    }

    @Test
    fun `negative share price is rejected`() {
        shouldThrow<IllegalArgumentException> {
            Price(Money.of("-1", CurrencyCode.RUB), PriceBasis.MAIN_SESSION_CLOSE, Instant.EPOCH)
        }
    }
}
```

- [ ] **Step 10: Run the tests to verify they fail**

Run: `./gradlew :domain:test`
Expected: FAIL — compilation errors `Unresolved reference: Money` (and the other types).

- [ ] **Step 11: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/money/Money.kt`**

```kotlin
package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Objects

@JvmInline
value class CurrencyCode(val code: String) {
    init {
        require(code.length == 3 && code.all { it in 'A'..'Z' }) { "Invalid currency code: '$code'" }
    }

    override fun toString(): String = code

    companion object {
        val RUB = CurrencyCode("RUB")
        val USD = CurrencyCode("USD")
        val CNY = CurrencyCode("CNY")

        fun of(raw: String): CurrencyCode = CurrencyCode(raw.trim().uppercase())
    }
}

/** Amount of money in one currency. Arithmetic across currencies is rejected; convert with [FxRate]. */
class Money(amount: BigDecimal, val currency: CurrencyCode) : Comparable<Money> {

    val amount: BigDecimal = amount.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount + other.amount, currency)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount - other.amount, currency)
    }

    operator fun times(factor: BigDecimal): Money = Money(amount * factor, currency)

    operator fun times(ratio: Ratio): Money = times(ratio.value)

    operator fun unaryMinus(): Money = Money(amount.negate(), currency)

    fun isZero(): Boolean = amount.signum() == 0

    fun isNegative(): Boolean = amount.signum() < 0

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return amount.compareTo(other.amount)
    }

    private fun requireSameCurrency(other: Money) {
        require(other.currency == currency) { "Currency mismatch: $currency vs ${other.currency}" }
    }

    override fun equals(other: Any?): Boolean =
        other is Money && other.currency == currency && other.amount == amount

    override fun hashCode(): Int = Objects.hash(amount, currency)

    override fun toString(): String = "${amount.toPlainString()} $currency"

    companion object {
        /** Matches T-API nano precision and the numeric(24,9) columns. */
        const val SCALE = 9

        fun of(amount: String, currency: CurrencyCode): Money = Money(BigDecimal(amount), currency)

        fun zero(currency: CurrencyCode): Money = Money(BigDecimal.ZERO, currency)
    }
}

fun Iterable<Money>.sum(currency: CurrencyCode): Money = fold(Money.zero(currency)) { acc, money -> acc + money }
```

- [ ] **Step 12: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/money/FxRate.kt`**

```kotlin
package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.time.Instant

/** Units of [to] per one unit of [from], valid at [asOf]. */
data class FxRate(val from: CurrencyCode, val to: CurrencyCode, val rate: BigDecimal, val asOf: Instant) {
    init {
        require(from != to) { "FX rate must convert between different currencies" }
        require(rate.signum() > 0) { "FX rate must be positive: $rate" }
    }

    fun convert(money: Money): Money {
        require(money.currency == from) { "Expected $from, got ${money.currency}" }
        return Money(money.amount * rate, to)
    }
}
```

- [ ] **Step 13: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/money/Ratio.kt`**

```kotlin
package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Objects

/** A fraction: 0.175 means 17.5 %. Differences of ratios are [Pp], never ratios. */
class Ratio(value: BigDecimal) : Comparable<Ratio> {

    val value: BigDecimal = value.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Ratio): Ratio = Ratio(value + other.value)

    operator fun minus(other: Ratio): Pp = Pp((value - other.value).movePointRight(2))

    fun toPercent(): BigDecimal = value.movePointRight(2)

    override fun compareTo(other: Ratio): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean = other is Ratio && other.value == value

    override fun hashCode(): Int = Objects.hash(value)

    override fun toString(): String = "${toPercent().stripTrailingZeros().toPlainString()}%"

    companion object {
        const val SCALE = 12
        val ZERO = Ratio(BigDecimal.ZERO)

        fun of(part: Money, whole: Money): Ratio {
            require(part.currency == whole.currency) { "Currency mismatch: ${part.currency} vs ${whole.currency}" }
            require(!whole.isZero()) { "Ratio of a zero whole" }
            return Ratio(part.amount.divide(whole.amount, SCALE, RoundingMode.HALF_EVEN))
        }

        fun ofPercent(percent: String): Ratio = Ratio(BigDecimal(percent).movePointLeft(2))
    }
}

/** Percentage points: the difference between two percentage-valued quantities. */
class Pp(value: BigDecimal) : Comparable<Pp> {

    val value: BigDecimal = value.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Pp): Pp = Pp(value + other.value)

    operator fun minus(other: Pp): Pp = Pp(value - other.value)

    operator fun unaryMinus(): Pp = Pp(value.negate())

    override fun compareTo(other: Pp): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean = other is Pp && other.value == value

    override fun hashCode(): Int = Objects.hash(value)

    override fun toString(): String = "${value.stripTrailingZeros().toPlainString()} pp"

    companion object {
        const val SCALE = 10
    }
}
```

- [ ] **Step 14: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/price/Prices.kt`**

```kotlin
package ru.enzolu.invest.domain.price

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.money.Money

enum class PriceBasis { MAIN_SESSION_CLOSE, LAST_TRADE, BID, ASK }

/** Price of one unit of a share, fund or currency. */
data class Price(val value: Money, val basis: PriceBasis, val asOf: Instant) {
    init {
        require(!value.isNegative()) { "Negative price: $value" }
    }
}

/** Bond price in percent of the current nominal (as quoted on MOEX and in T-API market data). */
data class BondPrice(val percentOfNominal: BigDecimal, val basis: PriceBasis, val asOf: Instant) {
    init {
        require(percentOfNominal.signum() >= 0) { "Negative bond price: $percentOfNominal" }
    }

    fun cleanValue(nominal: Money): Money = nominal * percentOfNominal.movePointLeft(2)

    fun dirtyValue(nominal: Money, accruedInterest: Money): Money = cleanValue(nominal) + accruedInterest
}
```

- [ ] **Step 15: Run the tests to verify they pass**

Run: `./gradlew :domain:test`
Expected: PASS, 23 tests.

- [ ] **Step 16: Run the whole build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL` (only `buildSrc` and `domain` are built).

- [ ] **Step 17: Commit**

```bash
git add -A
git commit -m "Replace template with multi-module skeleton and money value types"
```

---

### Task 2: Portfolio domain model and repository ports

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/time/MarketTime.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/Instrument.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/operation/Operation.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/Repositories.kt`
- Test: `domain/src/test/kotlin/ru/enzolu/invest/domain/time/MarketTimeTest.kt`, `domain/src/test/kotlin/ru/enzolu/invest/domain/instrument/InstrumentTest.kt`

**Interfaces:**
- Consumes: `Money`, `CurrencyCode` (Task 1).
- Produces:
  - `MOSCOW: ZoneId`, `fun Instant.moscowDate(): LocalDate`;
  - `InstrumentUid(value: String)`, `InstrumentType { SHARE, BOND, ETF, CURRENCY }`, `BondFlag { FLOATING, AMORTIZING, PERPETUAL, SUBORDINATED }`,
    `Instrument(uid, figi, ticker, classCode, isin: String?, type, name, sector: String?, lot: Int, currency: CurrencyCode, nominal: Money?, flags: Set<BondFlag>, emitterId: String?, updatedAt: Instant)`;
  - `AccountKind { REAL, SANDBOX_SHADOW, SANDBOX_AUTO }`, `Account(id: Long?, brokerAccountId, kind, name, active: Boolean, operationsCursor: String?)`;
  - `Position(instrumentUid, quantity: BigDecimal, marketValue: Money, currentPrice: Money?, averagePrice: Money?, accruedInterest: Money?, expectedYield: Money?)`;
  - `PortfolioSnapshot(accountId: Long, tradingDate: LocalDate, takenAt: Instant, totalValue: Money, cash: Money, positions: List<Position>)`;
  - `OperationType { BUY, SELL, COUPON, DIVIDEND, AMORTIZATION, REPAYMENT, BROKER_FEE, TAX, INPUT, OUTPUT, OTHER }`, `OperationState { EXECUTED, CANCELED, PROGRESS }`,
    `Operation(brokerOpId, accountId: Long, parentBrokerOpId: String?, ts: Instant, type, rawType: String, state, instrumentUid: InstrumentUid?, quantity: BigDecimal?, price: Money?, amount: Money)`;
  - ports `AccountRepository`, `InstrumentRepository`, `PortfolioSnapshotRepository`, `OperationRepository` (signatures in Step 7).

- [ ] **Step 1: Write the failing tests**

`domain/src/test/kotlin/ru/enzolu/invest/domain/time/MarketTimeTest.kt`:

```kotlin
package ru.enzolu.invest.domain.time

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test

class MarketTimeTest {

    @Test
    fun `late UTC evening is already the next day in Moscow`() {
        Instant.parse("2026-10-28T21:30:00Z").moscowDate() shouldBe LocalDate.parse("2026-10-29")
    }

    @Test
    fun `UTC afternoon is the same day in Moscow`() {
        Instant.parse("2026-10-28T16:15:00Z").moscowDate() shouldBe LocalDate.parse("2026-10-28")
    }
}
```

`domain/src/test/kotlin/ru/enzolu/invest/domain/instrument/InstrumentTest.kt`:

```kotlin
package ru.enzolu.invest.domain.instrument

import io.kotest.assertions.throwables.shouldThrow
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class InstrumentTest {

    private fun share(lot: Int = 10, nominal: Money? = null, type: InstrumentType = InstrumentType.SHARE) = Instrument(
        uid = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13"),
        figi = "BBG004730N88",
        ticker = "SBER",
        classCode = "TQBR",
        isin = "RU0009029540",
        type = type,
        name = "Сбербанк",
        sector = "financial",
        lot = lot,
        currency = CurrencyCode.RUB,
        nominal = nominal,
        flags = emptySet(),
        emitterId = "484",
        updatedAt = Instant.EPOCH,
    )

    @Test
    fun `blank uid is rejected`() {
        shouldThrow<IllegalArgumentException> { InstrumentUid(" ") }
    }

    @Test
    fun `lot must be positive`() {
        shouldThrow<IllegalArgumentException> { share(lot = 0) }
    }

    @Test
    fun `bond requires a nominal`() {
        shouldThrow<IllegalArgumentException> { share(type = InstrumentType.BOND, nominal = null) }
    }

    @Test
    fun `valid share is created`() {
        share()
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew :domain:test`
Expected: FAIL — `Unresolved reference: moscowDate`, `Unresolved reference: Instrument`.

- [ ] **Step 3: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/time/MarketTime.kt`**

```kotlin
package ru.enzolu.invest.domain.time

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Moscow Exchange time zone; all trading dates are Moscow dates. */
val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")

fun Instant.moscowDate(): LocalDate = atZone(MOSCOW).toLocalDate()
```

- [ ] **Step 4: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/Instrument.kt`**

```kotlin
package ru.enzolu.invest.domain.instrument

import java.time.Instant
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

/** T-Invest instrument_uid — the primary instrument identity; tickers are for display only. */
@JvmInline
value class InstrumentUid(val value: String) {
    init {
        require(value.isNotBlank()) { "Blank instrument uid" }
    }

    override fun toString(): String = value
}

enum class InstrumentType { SHARE, BOND, ETF, CURRENCY }

enum class BondFlag { FLOATING, AMORTIZING, PERPETUAL, SUBORDINATED }

data class Instrument(
    val uid: InstrumentUid,
    val figi: String,
    val ticker: String,
    val classCode: String,
    val isin: String?,
    val type: InstrumentType,
    val name: String,
    val sector: String?,
    val lot: Int,
    val currency: CurrencyCode,
    /** Current nominal for bonds; null for other types. */
    val nominal: Money?,
    val flags: Set<BondFlag>,
    /** MOEX ISS EMITTER_ID — groups instruments of one issuer. */
    val emitterId: String?,
    val updatedAt: Instant,
) {
    init {
        require(lot > 0) { "Lot must be positive: $lot" }
        require(type != InstrumentType.BOND || nominal != null) { "Bond $ticker has no nominal" }
    }
}
```

- [ ] **Step 5: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt`**

```kotlin
package ru.enzolu.invest.domain.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money

enum class AccountKind { REAL, SANDBOX_SHADOW, SANDBOX_AUTO }

data class Account(
    /** Database id; null until persisted. */
    val id: Long?,
    val brokerAccountId: String,
    val kind: AccountKind,
    val name: String,
    val active: Boolean,
    /** T-API operations cursor for incremental sync. */
    val operationsCursor: String?,
)

/** One holding as reported by the broker. Monetary values are in the instrument's currency. */
data class Position(
    val instrumentUid: InstrumentUid,
    val quantity: BigDecimal,
    val marketValue: Money,
    val currentPrice: Money?,
    val averagePrice: Money?,
    val accruedInterest: Money?,
    val expectedYield: Money?,
)

/** Portfolio state of one account on one trading date; at most one snapshot per account and date. */
data class PortfolioSnapshot(
    val accountId: Long,
    val tradingDate: LocalDate,
    val takenAt: Instant,
    /** Total value in the base currency (RUB) as reported by the broker. */
    val totalValue: Money,
    /** Cash in the base currency (RUB) as reported by the broker. */
    val cash: Money,
    val positions: List<Position>,
)
```

- [ ] **Step 6: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/operation/Operation.kt`**

```kotlin
package ru.enzolu.invest.domain.operation

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money

enum class OperationType { BUY, SELL, COUPON, DIVIDEND, AMORTIZATION, REPAYMENT, BROKER_FEE, TAX, INPUT, OUTPUT, OTHER }

enum class OperationState { EXECUTED, CANCELED, PROGRESS }

/**
 * Broker operation. Commissions are separate BROKER_FEE operations linked to the trade
 * through [parentBrokerOpId]. [rawType] keeps the original broker type for types mapped to OTHER.
 */
data class Operation(
    val brokerOpId: String,
    val accountId: Long,
    val parentBrokerOpId: String?,
    val ts: Instant,
    val type: OperationType,
    val rawType: String,
    val state: OperationState,
    val instrumentUid: InstrumentUid?,
    val quantity: BigDecimal?,
    val price: Money?,
    /** Signed cash effect: negative for outflows (buys, fees, taxes). */
    val amount: Money,
)
```

- [ ] **Step 7: Implement `domain/src/main/kotlin/ru/enzolu/invest/domain/port/Repositories.kt`**

```kotlin
package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

interface AccountRepository {
    /** Inserts or updates by brokerAccountId; returns the account with its database id. Keeps the stored cursor. */
    fun upsert(account: Account): Account
    fun findByBrokerAccountId(brokerAccountId: String): Account?
    fun findAllActive(): List<Account>
    fun updateOperationsCursor(accountId: Long, cursor: String?)
}

interface InstrumentRepository {
    fun upsert(instrument: Instrument)
    fun findByUid(uid: InstrumentUid): Instrument?
    fun findByUids(uids: Collection<InstrumentUid>): List<Instrument>
}

interface PortfolioSnapshotRepository {
    /** Inserts or replaces the snapshot for (accountId, tradingDate). */
    fun save(snapshot: PortfolioSnapshot)
    fun findLatest(accountId: Long): PortfolioSnapshot?
    fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot>
}

interface OperationRepository {
    /** Inserts new operations and updates state/amount of known ones (idempotent by brokerOpId). */
    fun saveAll(operations: List<Operation>)
    fun findSince(accountId: Long, from: Instant): List<Operation>
}
```

- [ ] **Step 8: Run the tests to verify they pass**

Run: `./gradlew :domain:test`
Expected: PASS, 29 tests.

- [ ] **Step 9: Commit**

```bash
git add -A
git commit -m "Add portfolio domain model and repository ports"
```

---

### Task 3: Storage — Liquibase schema and JPA repository adapters

**Files:**
- Create: `storage/build.gradle.kts`
- Create: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `storage/src/main/resources/db/changelog/changes/{001-account.sql,002-instrument.sql,003-portfolio-snapshot.sql,004-operation.sql}`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/json/JsonDtos.kt`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/account/{AccountEntity.kt,AccountJpaRepository.kt,JpaAccountRepository.kt}`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/{InstrumentEntity.kt,InstrumentJpaRepository.kt,JpaInstrumentRepository.kt}`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/snapshot/{PortfolioSnapshotEntity.kt,PortfolioSnapshotJpaRepository.kt,JpaPortfolioSnapshotRepository.kt}`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/operation/{OperationEntity.kt,OperationJpaRepository.kt,JpaOperationRepository.kt}`
- Create: `storage/src/testFixtures/kotlin/ru/enzolu/invest/storage/PostgresTestcontainer.kt`
- Test: `storage/src/test/kotlin/ru/enzolu/invest/storage/StorageTestApplication.kt`, `storage/src/test/resources/application.yml`, `storage/src/test/kotlin/ru/enzolu/invest/storage/{AccountRepositoryTest.kt,InstrumentRepositoryTest.kt,PortfolioSnapshotRepositoryTest.kt,OperationRepositoryTest.kt}`

**Interfaces:**
- Consumes: domain model and ports (Task 2).
- Produces: Spring beans `JpaAccountRepository : AccountRepository`, `JpaInstrumentRepository : InstrumentRepository`, `JpaPortfolioSnapshotRepository : PortfolioSnapshotRepository`, `JpaOperationRepository : OperationRepository` in package `ru.enzolu.invest.storage`; test fixture `PostgresTestcontainer` (`@TestConfiguration` with a `@ServiceConnection` `PostgreSQLContainer("postgres:17-alpine")` bean).

- [ ] **Step 0: Add the module to `settings.gradle.kts`**

Add after `include(":domain")`:

```kotlin
include(":storage")
```

- [ ] **Step 1: Check Docker**

Run: `docker info --format '{{.ServerVersion}}'`
Expected: a version number. If it fails, run the Prerequisites section first.

- [ ] **Step 2: Create `storage/build.gradle.kts`**

```kotlin
plugins {
    id("buildsrc.convention.spring-library")
    kotlin("plugin.jpa")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-test-fixtures`
}

allOpen {
    annotation("jakarta.persistence.Entity")
}

dependencies {
    api(project(":domain"))
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation(libs.kotlinxSerializationJson)
    runtimeOnly("org.postgresql:postgresql")

    testFixturesImplementation(platform(libs.springBootDependencies))
    testFixturesImplementation("org.springframework.boot:spring-boot-test")
    testFixturesImplementation("org.springframework.boot:spring-boot-testcontainers")
    testFixturesApi("org.testcontainers:testcontainers-postgresql")

    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}
```

- [ ] **Step 3: Create the Liquibase changelogs**

`storage/src/main/resources/db/changelog/db.changelog-master.yaml`:

```yaml
databaseChangeLog:
  - include:
      file: db/changelog/changes/001-account.sql
  - include:
      file: db/changelog/changes/002-instrument.sql
  - include:
      file: db/changelog/changes/003-portfolio-snapshot.sql
  - include:
      file: db/changelog/changes/004-operation.sql
```

`storage/src/main/resources/db/changelog/changes/001-account.sql`:

```sql
--liquibase formatted sql

--changeset invest:001-account
create table account (
    id                bigserial primary key,
    broker_account_id text        not null unique,
    kind              text        not null check (kind in ('REAL', 'SANDBOX_SHADOW', 'SANDBOX_AUTO')),
    name              text        not null,
    active            boolean     not null default true,
    operations_cursor text,
    created_at        timestamptz not null default now()
);
--rollback drop table account;
```

`storage/src/main/resources/db/changelog/changes/002-instrument.sql`:

```sql
--liquibase formatted sql

--changeset invest:002-instrument
create table instrument (
    uid              text primary key,
    figi             text          not null,
    ticker           text          not null,
    class_code       text          not null,
    isin             text,
    type             text          not null check (type in ('SHARE', 'BOND', 'ETF', 'CURRENCY')),
    name             text          not null,
    sector           text,
    lot              integer       not null check (lot > 0),
    currency         text          not null,
    nominal          numeric(24, 9),
    nominal_currency text,
    flags            jsonb         not null default '[]'::jsonb,
    emitter_id       text,
    updated_at       timestamptz   not null,
    check ((nominal is null) = (nominal_currency is null))
);
create index instrument_ticker_idx on instrument (ticker);
--rollback drop table instrument;
```

`storage/src/main/resources/db/changelog/changes/003-portfolio-snapshot.sql`:

```sql
--liquibase formatted sql

--changeset invest:003-portfolio-snapshot
create table portfolio_snapshot (
    id                   bigserial primary key,
    account_id           bigint         not null references account (id),
    trading_date         date           not null,
    taken_at             timestamptz    not null,
    total_value          numeric(24, 9) not null,
    total_value_currency text           not null,
    cash                 numeric(24, 9) not null,
    cash_currency        text           not null,
    positions            jsonb          not null,
    unique (account_id, trading_date)
);
--rollback drop table portfolio_snapshot;
```

`storage/src/main/resources/db/changelog/changes/004-operation.sql`:

```sql
--liquibase formatted sql

--changeset invest:004-operation
create table operation (
    id                  bigserial primary key,
    broker_op_id        text           not null unique,
    account_id          bigint         not null references account (id),
    parent_broker_op_id text,
    ts                  timestamptz    not null,
    type                text           not null check (type in ('BUY', 'SELL', 'COUPON', 'DIVIDEND', 'AMORTIZATION',
                                                                'REPAYMENT', 'BROKER_FEE', 'TAX', 'INPUT', 'OUTPUT', 'OTHER')),
    raw_type            text           not null,
    state               text           not null check (state in ('EXECUTED', 'CANCELED', 'PROGRESS')),
    instrument_uid      text,
    quantity            numeric(24, 9),
    price               numeric(24, 9),
    price_currency      text,
    amount              numeric(24, 9) not null,
    amount_currency     text           not null,
    check ((price is null) = (price_currency is null))
);
create index operation_account_ts_idx on operation (account_id, ts);
create index operation_parent_idx on operation (parent_broker_op_id);
--rollback drop table operation;
```

- [ ] **Step 4: Create the test infrastructure**

`storage/src/testFixtures/kotlin/ru/enzolu/invest/storage/PostgresTestcontainer.kt`:

```kotlin
package ru.enzolu.invest.storage

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer

/** Shared PostgreSQL container for integration tests in any module. */
@TestConfiguration(proxyBeanMethods = false)
class PostgresTestcontainer {

    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
```

`storage/src/test/kotlin/ru/enzolu/invest/storage/StorageTestApplication.kt`:

```kotlin
package ru.enzolu.invest.storage

import org.springframework.boot.autoconfigure.SpringBootApplication

/** Boot configuration for storage integration tests; scans ru.enzolu.invest.storage. */
@SpringBootApplication
class StorageTestApplication
```

`storage/src/test/resources/application.yml`:

```yaml
spring:
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
```

- [ ] **Step 5: Write the failing repository tests**

`storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class AccountRepositoryTest @Autowired constructor(private val repository: AccountRepository) {

    private fun account(name: String = "Брокерский счёт", active: Boolean = true) =
        Account(null, "2000123456", AccountKind.REAL, name, active, null)

    @Test
    fun `upsert inserts and assigns an id`() {
        val saved = repository.upsert(account())

        saved.id.shouldNotBeNull()
        repository.findByBrokerAccountId("2000123456") shouldBe saved
    }

    @Test
    fun `upsert updates an existing account and keeps the cursor`() {
        val saved = repository.upsert(account())
        repository.updateOperationsCursor(saved.id!!, "cursor-1")

        val updated = repository.upsert(account(name = "Основной"))

        updated.id shouldBe saved.id
        updated.name shouldBe "Основной"
        updated.operationsCursor shouldBe "cursor-1"
    }

    @Test
    fun `findAllActive skips inactive accounts`() {
        val active = repository.upsert(account())
        repository.upsert(Account(null, "2000999999", AccountKind.SANDBOX_SHADOW, "Тень", false, null))

        repository.findAllActive() shouldContainExactly listOf(active)
    }
}
```

`storage/src/test/kotlin/ru/enzolu/invest/storage/InstrumentRepositoryTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.time.Instant
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.InstrumentRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class InstrumentRepositoryTest @Autowired constructor(private val repository: InstrumentRepository) {

    private val share = Instrument(
        uid = InstrumentUid("share-uid"), figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR",
        isin = "RU0009029540", type = InstrumentType.SHARE, name = "Сбербанк", sector = "financial", lot = 10,
        currency = CurrencyCode.RUB, nominal = null, flags = emptySet(), emitterId = "484",
        updatedAt = Instant.parse("2026-10-28T16:00:00Z"),
    )

    private val floater = Instrument(
        uid = InstrumentUid("bond-uid"), figi = "TCS00A0000", ticker = "SU29014RMFS6", classCode = "TQOB",
        isin = "RU000A101N52", type = InstrumentType.BOND, name = "ОФЗ 29014", sector = "government", lot = 1,
        currency = CurrencyCode.RUB, nominal = Money.of("1000", CurrencyCode.RUB),
        flags = setOf(BondFlag.FLOATING, BondFlag.AMORTIZING), emitterId = "1",
        updatedAt = Instant.parse("2026-10-28T16:00:00Z"),
    )

    @Test
    fun `round-trips a share and a bond with flags and nominal`() {
        repository.upsert(share)
        repository.upsert(floater)

        repository.findByUid(share.uid) shouldBe share
        repository.findByUid(floater.uid) shouldBe floater
    }

    @Test
    fun `upsert replaces fields of an existing instrument`() {
        repository.upsert(share)
        val renamed = share.copy(name = "Сбер", updatedAt = Instant.parse("2026-10-29T16:00:00Z"))

        repository.upsert(renamed)

        repository.findByUid(share.uid) shouldBe renamed
    }

    @Test
    fun `finds several instruments by uid`() {
        repository.upsert(share)
        repository.upsert(floater)

        repository.findByUids(listOf(share.uid, floater.uid, InstrumentUid("missing"))) shouldContainExactlyInAnyOrder
            listOf(share, floater)
    }
}
```

`storage/src/test/kotlin/ru/enzolu/invest/storage/PortfolioSnapshotRepositoryTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class PortfolioSnapshotRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: PortfolioSnapshotRepository,
) {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun snapshot(accountId: Long, date: String, total: String) = PortfolioSnapshot(
        accountId = accountId,
        tradingDate = LocalDate.parse(date),
        takenAt = Instant.parse("${date}T16:15:00Z"),
        totalValue = rub(total),
        cash = rub("42351.31"),
        positions = listOf(
            Position(
                instrumentUid = InstrumentUid("share-uid"),
                quantity = BigDecimal("45"),
                marketValue = rub("13203"),
                currentPrice = rub("293.4"),
                averagePrice = rub("280.12"),
                accruedInterest = null,
                expectedYield = rub("597.6"),
            ),
        ),
    )

    @Test
    fun `saves and reads the latest snapshot with positions`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.save(snapshot(accountId, "2026-10-27", "150000"))
        val latest = snapshot(accountId, "2026-10-28", "155145.89")
        repository.save(latest)

        repository.findLatest(accountId) shouldBe latest
    }

    @Test
    fun `saving twice for the same date replaces the snapshot`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.save(snapshot(accountId, "2026-10-28", "150000"))
        val replacement = snapshot(accountId, "2026-10-28", "155145.89")

        repository.save(replacement)

        repository.findRange(accountId, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31")) shouldContainExactly
            listOf(replacement)
    }
}
```

`storage/src/test/kotlin/ru/enzolu/invest/storage/OperationRepositoryTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class OperationRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: OperationRepository,
) {

    private fun buy(accountId: Long, state: OperationState) = Operation(
        brokerOpId = "op-1", accountId = accountId, parentBrokerOpId = null,
        ts = Instant.parse("2026-10-28T10:00:00Z"), type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY",
        state = state, instrumentUid = InstrumentUid("share-uid"), quantity = BigDecimal("5"),
        price = Money.of("293.4", CurrencyCode.RUB), amount = Money.of("-1467", CurrencyCode.RUB),
    )

    private fun fee(accountId: Long) = Operation(
        brokerOpId = "op-2", accountId = accountId, parentBrokerOpId = "op-1",
        ts = Instant.parse("2026-10-28T10:00:01Z"), type = OperationType.BROKER_FEE, rawType = "OPERATION_TYPE_BROKER_FEE",
        state = OperationState.EXECUTED, instrumentUid = InstrumentUid("share-uid"), quantity = null,
        price = null, amount = Money.of("-0.59", CurrencyCode.RUB),
    )

    @Test
    fun `saving the same operations twice is idempotent and updates state`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.PROGRESS), fee(accountId)))

        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T00:00:00Z")) shouldContainExactly
            listOf(buy(accountId, OperationState.EXECUTED), fee(accountId))
    }

    @Test
    fun `findSince excludes older operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T10:00:01Z")) shouldContainExactly listOf(fee(accountId))
    }
}
```

- [ ] **Step 6: Run the tests to verify they fail**

Run: `./gradlew :storage:test`
Expected: FAIL — tests compile (they use only domain types), but every context fails with
`NoSuchBeanDefinitionException: No qualifying bean of type 'ru.enzolu.invest.domain.port.AccountRepository'` (and the other ports).

- [ ] **Step 7: Implement `storage/src/main/kotlin/ru/enzolu/invest/storage/json/JsonDtos.kt`**

```kotlin
package ru.enzolu.invest.storage.json

import java.math.BigDecimal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position

/** JSON used for jsonb columns. Decimals are strings to keep exact values. */
internal val storageJson = Json { ignoreUnknownKeys = true }

@Serializable
internal data class MoneyJson(val amount: String, val currency: String)

@Serializable
internal data class PositionJson(
    val instrumentUid: String,
    val quantity: String,
    val marketValue: MoneyJson,
    val currentPrice: MoneyJson? = null,
    val averagePrice: MoneyJson? = null,
    val accruedInterest: MoneyJson? = null,
    val expectedYield: MoneyJson? = null,
)

internal fun Money.toJson() = MoneyJson(amount.toPlainString(), currency.code)

internal fun MoneyJson.toDomain() = Money(BigDecimal(amount), CurrencyCode(currency))

internal fun Position.toJson() = PositionJson(
    instrumentUid = instrumentUid.value,
    quantity = quantity.toPlainString(),
    marketValue = marketValue.toJson(),
    currentPrice = currentPrice?.toJson(),
    averagePrice = averagePrice?.toJson(),
    accruedInterest = accruedInterest?.toJson(),
    expectedYield = expectedYield?.toJson(),
)

internal fun PositionJson.toDomain() = Position(
    instrumentUid = InstrumentUid(instrumentUid),
    quantity = BigDecimal(quantity),
    marketValue = marketValue.toDomain(),
    currentPrice = currentPrice?.toDomain(),
    averagePrice = averagePrice?.toDomain(),
    accruedInterest = accruedInterest?.toDomain(),
    expectedYield = expectedYield?.toDomain(),
)
```

Note: `Position.quantity` is compared with `BigDecimal.equals` in data-class equality; the round trip keeps the scale because `toPlainString()` / `BigDecimal(String)` preserve it.

- [ ] **Step 8: Implement the account adapter**

`storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt`:

```kotlin
package ru.enzolu.invest.storage.account

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@Entity
@Table(name = "account")
class AccountEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "broker_account_id", nullable = false, unique = true)
    var brokerAccountId: String,
    @Column(nullable = false)
    var kind: String,
    @Column(nullable = false)
    var name: String,
    @Column(nullable = false)
    var active: Boolean,
    @Column(name = "operations_cursor")
    var operationsCursor: String?,
) {
    fun toDomain() = Account(id, brokerAccountId, AccountKind.valueOf(kind), name, active, operationsCursor)
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountJpaRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.account

import org.springframework.data.jpa.repository.JpaRepository

interface AccountJpaRepository : JpaRepository<AccountEntity, Long> {
    fun findByBrokerAccountId(brokerAccountId: String): AccountEntity?
    fun findAllByActiveTrueOrderById(): List<AccountEntity>
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/account/JpaAccountRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.account

import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.portfolio.Account

@Repository
@Transactional
class JpaAccountRepository(private val jpa: AccountJpaRepository) : AccountRepository {

    override fun upsert(account: Account): Account {
        val entity = jpa.findByBrokerAccountId(account.brokerAccountId)
            ?.apply {
                kind = account.kind.name
                name = account.name
                active = account.active
            }
            ?: AccountEntity(
                brokerAccountId = account.brokerAccountId,
                kind = account.kind.name,
                name = account.name,
                active = account.active,
                operationsCursor = account.operationsCursor,
            )
        return jpa.save(entity).toDomain()
    }

    @Transactional(readOnly = true)
    override fun findByBrokerAccountId(brokerAccountId: String): Account? =
        jpa.findByBrokerAccountId(brokerAccountId)?.toDomain()

    @Transactional(readOnly = true)
    override fun findAllActive(): List<Account> = jpa.findAllByActiveTrueOrderById().map { it.toDomain() }

    override fun updateOperationsCursor(accountId: Long, cursor: String?) {
        jpa.getReferenceById(accountId).operationsCursor = cursor
    }
}
```

- [ ] **Step 9: Implement the instrument adapter**

`storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/InstrumentEntity.kt`:

```kotlin
package ru.enzolu.invest.storage.instrument

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.storage.json.storageJson

@Entity
@Table(name = "instrument")
class InstrumentEntity(
    @Id
    var uid: String,
    @Column(nullable = false) var figi: String,
    @Column(nullable = false) var ticker: String,
    @Column(name = "class_code", nullable = false) var classCode: String,
    var isin: String?,
    @Column(nullable = false) var type: String,
    @Column(nullable = false) var name: String,
    var sector: String?,
    @Column(nullable = false) var lot: Int,
    @Column(nullable = false) var currency: String,
    @Column(precision = 24, scale = 9) var nominal: BigDecimal?,
    @Column(name = "nominal_currency") var nominalCurrency: String?,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    var flags: String,
    @Column(name = "emitter_id") var emitterId: String?,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant,
) {
    fun toDomain() = Instrument(
        uid = InstrumentUid(uid),
        figi = figi,
        ticker = ticker,
        classCode = classCode,
        isin = isin,
        type = InstrumentType.valueOf(type),
        name = name,
        sector = sector,
        lot = lot,
        currency = CurrencyCode(currency),
        nominal = nominal?.let { Money(it, CurrencyCode(nominalCurrency!!)) },
        flags = storageJson.decodeFromString(flagsSerializer, flags).map(BondFlag::valueOf).toSet(),
        emitterId = emitterId,
        updatedAt = updatedAt,
    )

    companion object {
        private val flagsSerializer = ListSerializer(String.serializer())

        fun from(instrument: Instrument) = InstrumentEntity(
            uid = instrument.uid.value,
            figi = instrument.figi,
            ticker = instrument.ticker,
            classCode = instrument.classCode,
            isin = instrument.isin,
            type = instrument.type.name,
            name = instrument.name,
            sector = instrument.sector,
            lot = instrument.lot,
            currency = instrument.currency.code,
            nominal = instrument.nominal?.amount,
            nominalCurrency = instrument.nominal?.currency?.code,
            flags = storageJson.encodeToString(flagsSerializer, instrument.flags.map { it.name }.sorted()),
            emitterId = instrument.emitterId,
            updatedAt = instrument.updatedAt,
        )
    }
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/InstrumentJpaRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.instrument

import org.springframework.data.jpa.repository.JpaRepository

interface InstrumentJpaRepository : JpaRepository<InstrumentEntity, String>
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/JpaInstrumentRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.instrument

import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.InstrumentRepository

@Repository
@Transactional
class JpaInstrumentRepository(private val jpa: InstrumentJpaRepository) : InstrumentRepository {

    // save() merges by the assigned primary key: inserts new, updates existing.
    override fun upsert(instrument: Instrument) {
        jpa.save(InstrumentEntity.from(instrument))
    }

    @Transactional(readOnly = true)
    override fun findByUid(uid: InstrumentUid): Instrument? = jpa.findByIdOrNull(uid.value)?.toDomain()

    @Transactional(readOnly = true)
    override fun findByUids(uids: Collection<InstrumentUid>): List<Instrument> =
        jpa.findAllById(uids.map { it.value }).map { it.toDomain() }
}
```

- [ ] **Step 10: Implement the snapshot adapter**

`storage/src/main/kotlin/ru/enzolu/invest/storage/snapshot/PortfolioSnapshotEntity.kt`:

```kotlin
package ru.enzolu.invest.storage.snapshot

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.storage.json.PositionJson
import ru.enzolu.invest.storage.json.storageJson
import ru.enzolu.invest.storage.json.toDomain
import ru.enzolu.invest.storage.json.toJson

@Entity
@Table(name = "portfolio_snapshot")
class PortfolioSnapshotEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "account_id", nullable = false) var accountId: Long,
    @Column(name = "trading_date", nullable = false) var tradingDate: LocalDate,
    @Column(name = "taken_at", nullable = false) var takenAt: Instant,
    @Column(name = "total_value", nullable = false, precision = 24, scale = 9) var totalValue: BigDecimal,
    @Column(name = "total_value_currency", nullable = false) var totalValueCurrency: String,
    @Column(nullable = false, precision = 24, scale = 9) var cash: BigDecimal,
    @Column(name = "cash_currency", nullable = false) var cashCurrency: String,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    var positions: String,
) {
    fun toDomain() = PortfolioSnapshot(
        accountId = accountId,
        tradingDate = tradingDate,
        takenAt = takenAt,
        totalValue = Money(totalValue, CurrencyCode(totalValueCurrency)),
        cash = Money(cash, CurrencyCode(cashCurrency)),
        positions = storageJson.decodeFromString(positionsSerializer, positions).map { it.toDomain() },
    )

    companion object {
        private val positionsSerializer = ListSerializer(PositionJson.serializer())

        fun encodePositions(snapshot: PortfolioSnapshot): String =
            storageJson.encodeToString(positionsSerializer, snapshot.positions.map { it.toJson() })
    }
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/snapshot/PortfolioSnapshotJpaRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.snapshot

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface PortfolioSnapshotJpaRepository : JpaRepository<PortfolioSnapshotEntity, Long> {

    fun findTopByAccountIdOrderByTradingDateDesc(accountId: Long): PortfolioSnapshotEntity?

    fun findAllByAccountIdAndTradingDateBetweenOrderByTradingDate(
        accountId: Long,
        from: LocalDate,
        to: LocalDate,
    ): List<PortfolioSnapshotEntity>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into portfolio_snapshot
                (account_id, trading_date, taken_at, total_value, total_value_currency, cash, cash_currency, positions)
            values
                (:accountId, :tradingDate, :takenAt, :totalValue, :totalValueCurrency, :cash, :cashCurrency, cast(:positions as jsonb))
            on conflict (account_id, trading_date) do update set
                taken_at = excluded.taken_at,
                total_value = excluded.total_value,
                total_value_currency = excluded.total_value_currency,
                cash = excluded.cash,
                cash_currency = excluded.cash_currency,
                positions = excluded.positions
        """,
    )
    fun upsert(
        accountId: Long,
        tradingDate: LocalDate,
        takenAt: Instant,
        totalValue: BigDecimal,
        totalValueCurrency: String,
        cash: BigDecimal,
        cashCurrency: String,
        positions: String,
    )
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/snapshot/JpaPortfolioSnapshotRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.snapshot

import java.time.LocalDate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

@Repository
@Transactional
class JpaPortfolioSnapshotRepository(private val jpa: PortfolioSnapshotJpaRepository) : PortfolioSnapshotRepository {

    override fun save(snapshot: PortfolioSnapshot) {
        jpa.upsert(
            accountId = snapshot.accountId,
            tradingDate = snapshot.tradingDate,
            takenAt = snapshot.takenAt,
            totalValue = snapshot.totalValue.amount,
            totalValueCurrency = snapshot.totalValue.currency.code,
            cash = snapshot.cash.amount,
            cashCurrency = snapshot.cash.currency.code,
            positions = PortfolioSnapshotEntity.encodePositions(snapshot),
        )
    }

    @Transactional(readOnly = true)
    override fun findLatest(accountId: Long): PortfolioSnapshot? =
        jpa.findTopByAccountIdOrderByTradingDateDesc(accountId)?.toDomain()

    @Transactional(readOnly = true)
    override fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot> =
        jpa.findAllByAccountIdAndTradingDateBetweenOrderByTradingDate(accountId, from, to).map { it.toDomain() }
}
```

- [ ] **Step 11: Implement the operation adapter**

`storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationEntity.kt`:

```kotlin
package ru.enzolu.invest.storage.operation

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

@Entity
@Table(name = "operation")
class OperationEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "broker_op_id", nullable = false, unique = true) var brokerOpId: String,
    @Column(name = "account_id", nullable = false) var accountId: Long,
    @Column(name = "parent_broker_op_id") var parentBrokerOpId: String?,
    @Column(nullable = false) var ts: Instant,
    @Column(nullable = false) var type: String,
    @Column(name = "raw_type", nullable = false) var rawType: String,
    @Column(nullable = false) var state: String,
    @Column(name = "instrument_uid") var instrumentUid: String?,
    @Column(precision = 24, scale = 9) var quantity: BigDecimal?,
    @Column(precision = 24, scale = 9) var price: BigDecimal?,
    @Column(name = "price_currency") var priceCurrency: String?,
    @Column(nullable = false, precision = 24, scale = 9) var amount: BigDecimal,
    @Column(name = "amount_currency", nullable = false) var amountCurrency: String,
) {
    fun toDomain() = Operation(
        brokerOpId = brokerOpId,
        accountId = accountId,
        parentBrokerOpId = parentBrokerOpId,
        ts = ts,
        type = OperationType.valueOf(type),
        rawType = rawType,
        state = OperationState.valueOf(state),
        instrumentUid = instrumentUid?.let(::InstrumentUid),
        // numeric(24,9) returns scale 9; strip it so 5 round-trips as 5, not 5.000000000.
        quantity = quantity?.stripTrailingZeros(),
        price = price?.let { Money(it, CurrencyCode(priceCurrency!!)) },
        amount = Money(amount, CurrencyCode(amountCurrency)),
    )
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/operation/OperationJpaRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.operation

import java.math.BigDecimal
import java.time.Instant
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface OperationJpaRepository : JpaRepository<OperationEntity, Long> {

    fun findAllByAccountIdAndTsGreaterThanEqualOrderByTs(accountId: Long, from: Instant): List<OperationEntity>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into operation
                (broker_op_id, account_id, parent_broker_op_id, ts, type, raw_type, state, instrument_uid,
                 quantity, price, price_currency, amount, amount_currency)
            values
                (:brokerOpId, :accountId, :parentBrokerOpId, :ts, :type, :rawType, :state, :instrumentUid,
                 :quantity, :price, :priceCurrency, :amount, :amountCurrency)
            on conflict (broker_op_id) do update set
                state = excluded.state,
                quantity = excluded.quantity,
                price = excluded.price,
                price_currency = excluded.price_currency,
                amount = excluded.amount,
                amount_currency = excluded.amount_currency
        """,
    )
    fun upsert(
        brokerOpId: String,
        accountId: Long,
        parentBrokerOpId: String?,
        ts: Instant,
        type: String,
        rawType: String,
        state: String,
        instrumentUid: String?,
        quantity: BigDecimal?,
        price: BigDecimal?,
        priceCurrency: String?,
        amount: BigDecimal,
        amountCurrency: String,
    )
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/operation/JpaOperationRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.operation

import java.time.Instant
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.OperationRepository

@Repository
@Transactional
class JpaOperationRepository(private val jpa: OperationJpaRepository) : OperationRepository {

    override fun saveAll(operations: List<Operation>) {
        operations.forEach { op ->
            jpa.upsert(
                brokerOpId = op.brokerOpId,
                accountId = op.accountId,
                parentBrokerOpId = op.parentBrokerOpId,
                ts = op.ts,
                type = op.type.name,
                rawType = op.rawType,
                state = op.state.name,
                instrumentUid = op.instrumentUid?.value,
                quantity = op.quantity,
                price = op.price?.amount,
                priceCurrency = op.price?.currency?.code,
                amount = op.amount.amount,
                amountCurrency = op.amount.currency.code,
            )
        }
    }

    @Transactional(readOnly = true)
    override fun findSince(accountId: Long, from: Instant): List<Operation> =
        jpa.findAllByAccountIdAndTsGreaterThanEqualOrderByTs(accountId, from).map { it.toDomain() }
}
```

- [ ] **Step 12: Run the tests to verify they pass**

Run: `./gradlew :storage:test`
Expected: PASS, 10 tests. Liquibase applies 4 changesets; `ddl-auto=validate` passes.

- [ ] **Step 13: Commit**

```bash
git add -A
git commit -m "Add storage module with Liquibase schema and JPA repository adapters"
```

---

### Task 4: Bootable application with health endpoint

**Files:**
- Modify: `app/build.gradle.kts`
- Create: `app/src/main/kotlin/ru/enzolu/invest/InvestApplication.kt`
- Create: `app/src/main/resources/application.yml`
- Test: `app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`

**Interfaces:**
- Consumes: `storage` beans (Task 3), `PostgresTestcontainer` test fixture.
- Produces: `InvestApplication` (`@SpringBootApplication` in `ru.enzolu.invest`), `app.jar` (`./gradlew :app:bootJar` → `app/build/libs/app.jar`), `GET /actuator/health` on port 8080, configuration via env `DB_URL`, `DB_USER`, `DB_PASSWORD`.

- [ ] **Step 0: Add the module to `settings.gradle.kts`**

Add after `include(":storage")`:

```kotlin
include(":app")
```

- [ ] **Step 1: Rewrite `app/build.gradle.kts`**

```kotlin
plugins {
    id("buildsrc.convention.spring-app")
}

dependencies {
    implementation(project(":storage"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation(testFixtures(project(":storage")))
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}
```

- [ ] **Step 2: Write the failing test**

`app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`:

```kotlin
package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestcontainer::class)
class InvestApplicationTest(@Value("\${local.server.port}") private val port: Int) {

    @Test
    fun `health endpoint reports UP with the database migrated`() {
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://localhost:$port/actuator/health")).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        response.statusCode() shouldBe 200
        response.body() shouldContain "\"status\":\"UP\""
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `./gradlew :app:test`
Expected: FAIL — `Unable to find a @SpringBootConfiguration` (no application class yet).

- [ ] **Step 4: Create `app/src/main/kotlin/ru/enzolu/invest/InvestApplication.kt`**

```kotlin
package ru.enzolu.invest

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class InvestApplication

fun main(args: Array<String>) {
    runApplication<InvestApplication>(*args)
}
```

- [ ] **Step 5: Create `app/src/main/resources/application.yml`**

```yaml
spring:
  application:
    name: invest
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/invest}
    username: ${DB_USER:invest}
    password: ${DB_PASSWORD:invest}
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate

server:
  port: 8080

management:
  endpoints:
    web:
      exposure:
        include: health
```

- [ ] **Step 6: Run the test to verify it passes**

Run: `./gradlew :app:test`
Expected: PASS. (`@ServiceConnection` overrides the datasource properties from `application.yml`.)

- [ ] **Step 7: Run the whole build**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`; `app/build/libs/app.jar` exists.

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "Add bootable application with actuator health"
```

---

### Task 5: Docker deployment

**Files:**
- Create: `app/Dockerfile`, `docker-compose.yml`, `.env.example`, `.dockerignore`

**Interfaces:**
- Consumes: `app/build/libs/app.jar` (Task 4).
- Produces: `docker compose up -d --build` starts `postgres` and `app`; secrets from `.env` (git-ignored, see `.gitignore`).

Deviation from spec §14/§23: a plain `Dockerfile` with the prebuilt jar replaces `bootBuildImage` — no buildpack images to download, the image content is explicit. Update the spec lines in Step 6.

- [ ] **Step 1: Create `app/Dockerfile`**

```dockerfile
FROM eclipse-temurin:25-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY app/build/libs/app.jar app.jar

# The eclipse-temurin (Ubuntu) image ships an unprivileged "ubuntu" user.
USER ubuntu

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
```

- [ ] **Step 2: Create `.dockerignore`**

```
**
!app/build/libs/app.jar
```

- [ ] **Step 3: Create `docker-compose.yml`**

```yaml
services:
  postgres:
    image: postgres:17-alpine
    environment:
      POSTGRES_DB: invest
      POSTGRES_USER: ${DB_USER}
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes:
      - pgdata:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U $${POSTGRES_USER} -d invest"]
      interval: 10s
      timeout: 5s
      retries: 10
    restart: unless-stopped

  app:
    build:
      context: .
      dockerfile: app/Dockerfile
    image: invest-bot:latest
    depends_on:
      postgres:
        condition: service_healthy
    env_file: .env
    environment:
      DB_URL: jdbc:postgresql://postgres:5432/invest
      TZ: Europe/Moscow
    healthcheck:
      test: ["CMD-SHELL", "curl -fs http://localhost:8080/actuator/health || exit 1"]
      interval: 30s
      timeout: 5s
      retries: 5
      start_period: 60s
    restart: unless-stopped

volumes:
  pgdata:
```

- [ ] **Step 4: Create `.env.example`**

```
# Copy to .env and fill in. .env is git-ignored.
DB_USER=invest
DB_PASSWORD=change-me
```

- [ ] **Step 5: Verify the stack**

```bash
cp .env.example .env
docker compose config -q
./gradlew :app:bootJar
docker compose up -d --build
sleep 60
docker compose ps
docker compose exec app curl -fs http://localhost:8080/actuator/health
docker compose down
```

Expected: `docker compose config -q` prints nothing; `docker compose ps` shows both services `healthy`; the curl prints `{"status":"UP"...}`.

- [ ] **Step 6: Update the spec deployment lines**

In `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` (§23) replace
``- `docker-compose.yml`: `app` (`bootBuildImage`)`` with ``- `docker-compose.yml`: `app` (Dockerfile with the prebuilt boot jar)``.

Run: `grep -n "bootBuildImage" docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`
Expected: no output.

- [ ] **Step 7: Commit**

```bash
git add app/Dockerfile docker-compose.yml .env.example .dockerignore docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md
git commit -m "Add Docker deployment with PostgreSQL"
```

---

### Task 6: Project instructions and README

**Files:**
- Create: `CLAUDE.md`, `.claude/rules/kotlin-spring.md`, `.claude/rules/domain-types.md`, `.claude/rules/liquibase.md`, `.claude/rules/testing.md`
- Modify: `README.md` (rewrite in Russian)

**Interfaces:**
- Consumes: the structure created in Tasks 1–5.
- Produces: instructions loaded by Claude Code in this repository.

- [ ] **Step 1: Create `CLAUDE.md`**

```markdown
# Invest Bot

Personal bot for T-Bank Invest: evening market digest with live portfolio data, Telegram Q&A,
sandbox observation and opt-in automation, with real trading deferred. Stage 1 spec: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.
Implementation plans: `docs/superpowers/plans/`.

## Language

- AI-facing docs (this file, `.claude/rules/`, specs, plans, code comments, commit messages): English.
- User-facing docs (`README.md`, `docs/policy.md`) and all bot output: Russian.

## Commands

- Build and test everything: `./gradlew build`
- One module: `./gradlew :storage:test`
- Run locally (needs PostgreSQL on localhost:5432): `./gradlew :app:bootRun`
- Docker stack: `./gradlew :app:bootJar && docker compose up -d --build`

Docker runs through Colima. Integration tests (Testcontainers) need:
`colima start`, `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock`,
`TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.

## Modules

| Module | Responsibility |
|---|---|
| `domain` | Pure Kotlin value types, model, ports. No Spring. |
| `storage` | JPA adapters for repository ports, Liquibase changelogs, `PostgresTestcontainer` test fixture |
| `app` | The only Spring Boot application: wiring, configuration, Docker |

Planned modules (spec §5): `analytics`, `broker-tinvest`, `market-data`, `llm`, `digest`, `assistant`, `telegram`.

Dependency rules: `domain` → nothing; `analytics` → `domain`; adapters → `domain`;
`digest` → `domain`, `analytics`; `assistant` → + `digest`; `telegram` → + `assistant`; only `app` depends on adapters.

## Versions

Kotlin version in `gradle/libs.versions.toml` must equal the Kotlin version managed by the
Spring Boot BOM (`spring-boot-dependencies` `kotlin.version`). Spring AI 2.0.x requires Spring Boot 4.x.
Other library versions come from the Boot BOM, applied as a Gradle platform by the `kotlin-jvm` convention.

## Build conventions

Convention plugins in `buildSrc/src/main/kotlin`: `buildsrc.convention.kotlin-jvm` (pure Kotlin + tests),
`buildsrc.convention.spring-library` (Spring modules), `buildsrc.convention.spring-app` (Boot application).
Plugins whose artifacts are on the buildSrc classpath (Kotlin, Spring Boot, allopen, noarg, serialization)
are applied without a version in module build files.
```

- [ ] **Step 2: Create `.claude/rules/kotlin-spring.md`**

```markdown
---
paths:
  - "**/*.kt"
  - "**/*.gradle.kts"
---

# Kotlin and Spring conventions

- Package `ru.enzolu.invest.<module>.<area>`; one responsibility per file, small related types may share a file.
- `domain` and (later) `analytics` must not import Spring, Jakarta Persistence or kotlinx.serialization.
- Spring beans use constructor injection; no field injection, no `lateinit` for dependencies.
- Repository adapters are named `Jpa<Port>` and implement the port from `ru.enzolu.invest.domain.port`;
  Spring Data interfaces are named `<Entity>JpaRepository` and stay inside `storage`.
- JPA entities are mapping classes only; convert with `toDomain()` / `from(domain)`, never expose entities outside `storage`.
- jsonb columns: `String` property with `@JdbcTypeCode(SqlTypes.JSON)`; (de)serialize with kotlinx DTOs in `storage/json`.
- Upserts use native `insert ... on conflict ... do update` queries with `@Modifying(clearAutomatically = true, flushAutomatically = true)`.
- `spring.jpa.hibernate.ddl-auto=validate`; Hibernate never creates or alters tables.
```

- [ ] **Step 3: Create `.claude/rules/domain-types.md`**

```markdown
---
paths:
  - "domain/**"
  - "analytics/**"
---

# Domain value types (spec §6.4)

- Money is `Money(BigDecimal, CurrencyCode)`, scale 9, HALF_EVEN. Never use `Double`/`Float` for money, prices, yields or shares.
- Mixing currencies throws; convert only through `FxRate.convert`.
- Fractions are `Ratio` (0.175 = 17.5 %); differences of percentage-valued quantities are `Pp`. Never return a raw
  `BigDecimal` "percent" from analytics.
- Bond prices are `BondPrice` in percent of the current nominal; cash value = `cleanValue(nominal)` + accrued interest.
- Prices carry `PriceBasis` and `asOf`; code that compares prices must check both.
- Instrument identity is `InstrumentUid` (T-Invest instrument_uid). Tickers are display data and may be ambiguous.
- Trading dates are Moscow dates: use `Instant.moscowDate()`.
- Rounding for display happens only in rendering code.
```

- [ ] **Step 4: Create `.claude/rules/liquibase.md`**

```markdown
---
paths:
  - "storage/src/main/resources/db/**"
---

# Liquibase conventions

- Master changelog: `db/changelog/db.changelog-master.yaml`, only `include` entries, in order.
- Each changeset is a formatted SQL file `db/changelog/changes/NNN-<name>.sql` starting with `--liquibase formatted sql`,
  one table (or one change to a table) per file, `--changeset invest:NNN-<name>`, and a `--rollback`.
- Never edit an applied changeset; add a new one.
- Money columns `numeric(24, 9)` with a separate `<name>_currency text` column; times `timestamptz`; dates `date`.
- Enums are `text` with a `check (... in (...))` constraint that lists every Kotlin enum value.
```

- [ ] **Step 5: Create `.claude/rules/testing.md`**

```markdown
---
paths:
  - "**/src/test/**"
  - "**/src/testFixtures/**"
---

# Testing conventions

- JUnit 5 with Kotest assertions (`shouldBe`, `shouldThrow`); test names in backticks describing behaviour.
- Pure logic (`domain`, `analytics`): plain unit tests, no Spring context.
- Persistence: `@SpringBootTest` + `@Import(PostgresTestcontainer::class)` + `@Transactional`, real PostgreSQL 17,
  Liquibase applied, `ddl-auto=validate`. No H2, no mocked repositories.
- Other modules reuse the container through `testImplementation(testFixtures(project(":storage")))`.
- HTTP adapters (later plans): WireMock with recorded real responses.
- Write the failing test first, run it, then implement.
```

- [ ] **Step 6: Rewrite `README.md` (Russian)**

```markdown
# Invest Bot

Личный бот для T-Bank Инвестиций: вечерняя сводка по рынку с точными данными портфеля,
ответы на вопросы в Telegram, в дальнейшем — торговля в песочнице и на отдельном счёте.

Дизайн первого этапа: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.

## Что нужно

- JDK 25 (Gradle скачает сам через toolchain)
- Docker (через Colima: `colima start`)

## Сборка и тесты

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./gradlew build
```

## Запуск на сервере

```bash
cp .env.example .env      # заполнить пароли
./gradlew :app:bootJar
docker compose up -d --build
docker compose ps         # оба сервиса должны быть healthy
```

Данные PostgreSQL хранятся в Docker volume `pgdata`; резервное копирование — средствами сервера.
```

- [ ] **Step 7: Verify the build still passes**

Run: `./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 8: Commit**

```bash
git add CLAUDE.md .claude/rules README.md
git commit -m "Add project instructions, rules and README"
```

---

## Self-review notes

- Spec coverage for this plan: §4 stack (Boot 4.1.2, Kotlin, Liquibase, Testcontainers), §5 modules `domain`/`storage`/`app`
  and dependency rules, §6.4 value types, §15 tables `account`, `instrument`, `portfolio_snapshot`, `operation`
  (other tables arrive with the plans that use them), §22 hygiene files, §23 deployment.
- `.env.example` holds only DB variables here; T-Invest, Telegram and OmniRoute variables (§23) arrive with plans 2 and 4.
- Deliberate differences from spec §15, to be reflected when later plans touch these tables:
  `operation.commission` is replaced by `BROKER_FEE` operations linked through `parent_broker_op_id` (matches §11.5);
  `portfolio_snapshot.metrics`/`fx` and `instrument.details`/`profile` columns are added by plans 3 and 4.
