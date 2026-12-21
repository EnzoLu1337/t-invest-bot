# Plan 3 — Market Data + Portfolio Metrics Implementation Plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Collect market and macro data (MOEX ISS history, indices, G-curve, bond schedules; CBR key rate and FX),
compute the spec §7 portfolio metrics (allocation, returns, income, fees and taxes, realized P&L, bond yields and
durations, rate sensitivity, upcoming events, cash opportunity cost), show them in an extended `/portfolio`, and add
a `/market` command.

**Architecture:** `domain` gets market value types, read-only `MoexPort` / `CbrPort` and repository ports. A new
`market-data` adapter module implements the ports over HTTPS with Spring `RestClient` (no Spring context). `analytics`
gets pure decimal math (exp/ln, bisection), XIRR/TWR, bond math, instrument statistics and portfolio metrics.
`storage` persists market data with `JdbcClient` adapters. `digest` gets `MarketDataSync` (collect),
`PortfolioAnalysis` (assembles metrics per account), `MarketOverview` and renderers. `telegram` adds `/market`;
`app` wires it all and replaces the daily snapshot job with a daily collection job plus a startup backfill.

**Tech Stack:** Kotlin 2.3.21, Spring Boot 4.1.2, Spring `RestClient` + `JdkClientHttpRequestFactory`,
kotlinx.serialization JSON (ISS blocks), JDK DOM parser (CBR XML/SOAP), Spring `JdbcClient`, Liquibase formatted SQL,
PostgreSQL 17, JUnit Jupiter 6 + Kotest assertions, `MockRestServiceServer` with recorded real responses,
Testcontainers.

**Spec:** `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` (§6.5 freshness, §7.1–7.4 metrics,
§13.1 commands, §15 data model, §17 errors, §18 testing). Previous plans:
`docs/superpowers/plans/2026-10-29-plan-1-foundation.md`, `docs/superpowers/plans/2026-10-29-plan-2-tinvest-telegram.md`.

## Global Constraints

- Root package `ru.enzolu.invest`; module packages `ru.enzolu.invest.<module>.<area>`; the `market-data` module uses
  `ru.enzolu.invest.marketdata.<area>`.
- Kotlin version equals the Boot-managed one (`2.3.21` for Boot `4.1.2`); JDK toolchain `25`. Library versions come
  from the Boot BOM; add nothing to `gradle/libs.versions.toml`.
- `domain` and `analytics` have no Spring, JPA, gRPC or serialization dependencies; `digest`, `broker-tinvest` and
  `market-data` have no Spring context (`market-data` uses only `spring-web`'s `RestClient`).
- Dependency rules: `analytics` → `domain`; adapters (`storage`, `broker-tinvest`, `market-data`) → `domain`;
  `digest` → `domain`, `analytics`; `telegram` → `digest`; only `app` depends on adapters.
- Never `Double`/`Float` for money, prices, yields, rates or shares: decimals are `BigDecimal`; exp/ln/pow go through
  `BigMath` (Task 2). Fractions are `Ratio` (0.175 = 17.5 %), differences of percentages are `Pp`.
- Market decimals in domain types are canonical (`BigDecimal.canonical()`: no trailing zeros, scale ≥ 0); parsers and
  storage call `canonical()`. Test literals are written without trailing zeros (`"15.8"`, not `"15.80"`).
- Every metric that sums operations uses `EXECUTED` operations only (T-API reports canceled buys with a positive
  payment).
- Trading dates are Moscow dates (`Instant.moscowDate()`, `MOSCOW`).
- External calls (MOEX ISS, CBR) are read-only GETs plus the CBR SOAP POST (a read query). No API keys. Responses are
  untrusted data: parse into typed values, never pass raw text to output without `escapeHtml`.
- One source failing never fails a command or the job: the affected facts are absent and a warning is shown (§17).
- Bot output is Russian; code, comments, KDoc, commit messages, AI docs are English. Display rounding only in
  rendering code (`RuFormat`).
- Telegram HTML: every tag opens and closes on one line (the splitter cuts at line breaks); dynamic text goes through
  `escapeHtml`.
- Tests: JUnit Jupiter + Kotest assertions, names in backticks. Write the failing test first, run it, then implement.
  Persistence tests: `@SpringBootTest(classes = [StorageTestApplication::class])` +
  `@Import(PostgresTestcontainer::class)` + `@Transactional`. App tests set `invest.tinvest.token=test-token`,
  `invest.telegram.enabled=false`, `invest.market.sync-on-startup=false`; nothing in tests calls MOEX, CBR,
  T-Invest or Telegram.
- Integration tests need Colima: `colima start`, `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock`,
  `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.
- Commit with explicit paths (`git add <paths>`), never `git add -A`; never commit `.idea/` or `.superpowers/`.
- Commit messages: imperative English subject, no prefix convention required; end with the attribution lines given
  in the session's system reminder, if any.

## Spec deviations (decided for plan 3)

1. **Price history comes from MOEX ISS history for every instrument on a MOEX board** (T-API `classCode` equals the
   MOEX board: TQBR, TQTF, TQOB, TQCB, TQIR), not from T-API candles. MOEX `LEGALCLOSEPRICE` is the verified
   main-session close (`CLOSE` includes the evening session); the session semantics of T-API candles are still
   unverified (§19). Instruments outside MOEX boards (TRUR@ on SPBRU) have no history in plan 3: their statistics are
   absent and shown as «нет данных».
2. **Drawdowns use main-session closes** (highest close of the window), not intraday highs, which include the evening
   session.
3. **Index set:** MOEXTL is discontinued (MOEX history ends 2026-03-19) and is dropped. MCFTR, MOEXIT and MOEXRE live on
   board `RTSI`; the rest on `SNDX` (verified 2026-11-01).
4. **Deferred to plan 4+:** dividends in upcoming events (`/iss/securities/{SECID}/dividends.json` is not served by
   ISS; T-API `GetDividends` comes with the instrument profile), fundamentals, market breadth, FORTS commodities,
   `CNYRUB_TOM`, spread to the G-curve, factor tags, FX exposure by fund underlying, the policy benchmark and policy
   deviations, fact records (§6.2, built by the FactSheet in plan 4).
5. **Snapshot `metrics` and `fx` jsonb are not stored**; metrics are computed on read from stored snapshots,
   operations and market data.
6. **Realized P&L covers shares and funds**, FIFO on trade payments, gross of commissions (commissions are separate
   `BROKER_FEE` operations and are reported in total). Bond income is reported as coupons and principal repaid.
7. **Bond YTM** uses the T-API position price (RUB per bond) plus accrued interest per bond with settlement on the
   snapshot date; MOEX `YIELDCLOSE` is a cross-check only (a difference above 0.5 p.p. is flagged).
8. **Market storage adapters use `JdbcClient`** (no JPA entities) and are named `Jdbc<Port>`; the kotlin-spring rule
   is updated.
9. **HTTP adapter tests use `MockRestServiceServer`** with recorded real responses (as the Telegram client does)
   instead of WireMock; `.claude/rules/testing.md` is updated.
10. **Trading calendar is still weekdays** (plan 2 deviation 4). A close is expected for today after 19:00 MSK; the
    live check verifies that MOEX history has today's row by the job time and adjusts the cutoff if not.
11. **No T-API retries** (§17 "3 retries with backoff" belongs to the digest run, plan 5).

## Prerequisites

- Plans 1 and 2 merged on `main`; `./gradlew build` green.
- Colima running for storage and app tests.

## File map

| Area | Files |
|---|---|
| domain | `domain/src/main/kotlin/ru/enzolu/invest/domain/market/{MarketData,Bonds,MoexMarket}.kt`, `domain/.../port/{MarketDataPorts,MarketRepositories}.kt` |
| analytics | `analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/{BigMath,DayCount,RootFinder,Discounting}.kt`, `.../returns/{Xirr,Twr}.kt`, `.../bond/BondMath.kt`, `.../instrument/InstrumentStats.kt`, `.../portfolio/{Allocation,OperationLedger,RealizedPnl,UpcomingEvents,RateSensitivity,CashOpportunityCost}.kt` |
| storage | changesets `007`–`012`, `storage/src/main/kotlin/ru/enzolu/invest/storage/market/*.kt`, `storage/.../json/BondScheduleJson.kt` |
| market-data (new) | `market-data/build.gradle.kts`, `.../marketdata/moex/{IssTable,MoexIssClient}.kt`, `.../marketdata/cbr/CbrClient.kt` |
| digest | `.../digest/collect/MarketDataSync.kt`, `.../digest/analysis/{Freshness,PortfolioAnalysis,MarketOverview}.kt`, `.../digest/render/{Labels,PortfolioReport,MarketRenderer}.kt`, changes to `RuFormat`, `PortfolioRenderer` |
| telegram | `MarketCommand.kt`, changes to `PortfolioCommand`, `CommandRouter` |
| app | `config/MarketDataConfig.kt`, changes to `InvestProperties`, `DigestConfig`, `TelegramConfig`, `schedule/DailyCollectionJob.kt` (replaces `DailySnapshotJob`), `application.yml`, `DailyCollectionIntegrationTest` (replaces `PortfolioSyncIntegrationTest`) |
| docs | `README.md`, `CLAUDE.md`, `.claude/rules/{market-data,testing,kotlin-spring}.md` |

---
### Task 1: Domain market types and ports

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/market/MarketData.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/market/Bonds.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/market/MoexMarket.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketDataPorts.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketRepositories.kt`
- Test: `domain/src/test/kotlin/ru/enzolu/invest/domain/market/MarketDataTest.kt`

**Interfaces:**
- Consumes: `CurrencyCode`, `FxRate`, `MOSCOW`, `BigDecimal.normalizeQuantity()` (existing domain).
- Produces (package `ru.enzolu.invest.domain.market`): `QuoteUnit`, `DailyBar`, `KeyRate`, `OfficialFx`,
  `GCurvePoint`, `fun BigDecimal.canonical(): BigDecimal`, `Coupon`, `Amortization`, `Offer`, `BondSchedule`,
  `SecurityInfo`, `MoexMarket` (with `path`, `unit`, `MoexMarket.ofBoard(board): MoexMarket?`).
  Package `ru.enzolu.invest.domain.port`: `MoexPort`, `CbrPort`, `MarketDataException`, `MarketBarRepository`,
  `KeyRateRepository`, `FxRateRepository`, `GCurveRepository`, `SecurityInfoRepository`, `BondScheduleRepository`
  (signatures in Step 3).

- [ ] **Step 1: Write the failing test**

`domain/src/test/kotlin/ru/enzolu/invest/domain/market/MarketDataTest.kt`:

```kotlin
package ru.enzolu.invest.domain.market

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate

class MarketDataTest {

    private val date = LocalDate.parse("2026-10-30")

    @Test
    fun `T-Invest class codes map to MOEX ISS markets`() {
        MoexMarket.ofBoard("TQBR") shouldBe MoexMarket.SHARES
        MoexMarket.ofBoard("TQTF") shouldBe MoexMarket.SHARES
        MoexMarket.ofBoard("TQOB") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("TQCB") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("TQIR") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("SNDX") shouldBe MoexMarket.INDEX
        MoexMarket.ofBoard("RTSI") shouldBe MoexMarket.INDEX
        MoexMarket.ofBoard("SPBRU") shouldBe null
        MoexMarket.BONDS.unit shouldBe QuoteUnit.PERCENT_OF_NOMINAL
        MoexMarket.INDEX.path shouldBe "index"
    }

    @Test
    fun `official rate converts to an FX rate at Moscow midnight`() {
        OfficialFx(date, CurrencyCode.USD, BigDecimal("80.6761")).toFxRate() shouldBe
            FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80.6761"), Instant.parse("2026-10-29T21:00:00Z"))
    }

    @Test
    fun `canonical strips trailing zeros and never leaves a negative scale`() {
        BigDecimal("15.8000").canonical() shouldBe BigDecimal("15.8")
        BigDecimal("1E+3").canonical() shouldBe BigDecimal("1000")
    }

    @Test
    fun `market values must be canonical and closes positive`() {
        shouldThrow<IllegalArgumentException> {
            DailyBar("SBER", "TQBR", date, BigDecimal("296.40"), QuoteUnit.CURRENCY, null)
        }
        shouldThrow<IllegalArgumentException> {
            DailyBar("SBER", "TQBR", date, BigDecimal.ZERO, QuoteUnit.CURRENCY, null)
        }
        shouldThrow<IllegalArgumentException> { KeyRate(date, BigDecimal("14.00")) }
        shouldThrow<IllegalArgumentException> { OfficialFx(date, CurrencyCode.RUB, BigDecimal.ONE) }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :domain:test --tests 'ru.enzolu.invest.domain.market.MarketDataTest'`
Expected: FAIL — compilation errors (`MoexMarket`, `OfficialFx`, `canonical` unresolved).

- [ ] **Step 3: Write the implementation**

`domain/src/main/kotlin/ru/enzolu/invest/domain/market/MarketData.kt`:

```kotlin
package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.portfolio.normalizeQuantity
import ru.enzolu.invest.domain.time.MOSCOW

/** What [DailyBar.close] measures. */
enum class QuoteUnit { CURRENCY, PERCENT_OF_NOMINAL, POINTS }

/**
 * One trading day of a MOEX security or index from MOEX ISS history. [close] is the main-session close
 * (LEGALCLOSEPRICE) for shares, funds and bonds and the close for indices. Decimals are canonical ([canonical]),
 * so equality does not depend on the scale a source returns.
 */
data class DailyBar(
    val secid: String,
    val board: String,
    val date: LocalDate,
    val close: BigDecimal,
    val unit: QuoteUnit,
    /** Traded value in RUB; null when MOEX reports none. */
    val tradedValue: BigDecimal?,
    /** Bonds: accrued interest per bond in the face currency on [date]. */
    val accruedInterest: BigDecimal? = null,
    /** Bonds: MOEX yield at close, percent per year. */
    val yieldPercent: BigDecimal? = null,
    /** Bonds: MOEX duration in days. */
    val durationDays: Int? = null,
) {
    init {
        require(close.signum() > 0) { "Non-positive close of $secid on $date: $close" }
        requireCanonical(close, tradedValue, accruedInterest, yieldPercent)
    }
}

/** CBR key rate in effect on [date], percent per year. */
data class KeyRate(val date: LocalDate, val percent: BigDecimal) {
    init {
        require(percent.signum() > 0) { "Non-positive key rate on $date: $percent" }
        requireCanonical(percent)
    }
}

/** CBR official rate set for [date]: RUB per one unit of [currency] (VunitRate, already divided by the nominal). */
data class OfficialFx(val date: LocalDate, val currency: CurrencyCode, val rubPerUnit: BigDecimal) {
    init {
        require(currency != CurrencyCode.RUB) { "Official rate of RUB to itself" }
        require(rubPerUnit.signum() > 0) { "Non-positive rate of $currency on $date: $rubPerUnit" }
        requireCanonical(rubPerUnit)
    }

    fun toFxRate(): FxRate = FxRate(currency, CurrencyCode.RUB, rubPerUnit, date.atStartOfDay(MOSCOW).toInstant())
}

/** Point of the MOEX zero-coupon OFZ yield curve (G-curve). */
data class GCurvePoint(val date: LocalDate, val tenorYears: BigDecimal, val yieldPercent: BigDecimal) {
    init {
        require(tenorYears.signum() > 0) { "Non-positive tenor: $tenorYears" }
        requireCanonical(tenorYears, yieldPercent)
    }
}

/** Canonical decimal: no trailing zeros and never a negative scale (the same form as quantities). */
fun BigDecimal.canonical(): BigDecimal = normalizeQuantity()

internal fun requireCanonical(vararg values: BigDecimal?) {
    values.filterNotNull().forEach {
        require(it == it.canonical()) { "Decimal must be canonical, use canonical(): ${it.toPlainString()}" }
    }
}
```

`domain/src/main/kotlin/ru/enzolu/invest/domain/market/Bonds.kt`:

```kotlin
package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode

/** Coupon per bond in the face currency. [value] is null while a floating coupon is not set yet. */
data class Coupon(
    val date: LocalDate,
    val recordDate: LocalDate?,
    val startDate: LocalDate?,
    val value: BigDecimal?,
    val ratePercent: BigDecimal?,
) {
    init {
        requireCanonical(value, ratePercent)
    }
}

/** Principal repayment per bond in the face currency; [maturity] marks the redemption at maturity. */
data class Amortization(val date: LocalDate, val value: BigDecimal, val maturity: Boolean) {
    init {
        require(value.signum() >= 0) { "Negative amortization on $date: $value" }
        requireCanonical(value)
    }
}

/** Bond offer; [pricePercent] of the nominal when MOEX publishes it (100 is assumed otherwise). */
data class Offer(val date: LocalDate, val type: String?, val pricePercent: BigDecimal?) {
    init {
        requireCanonical(pricePercent)
    }
}

/** MOEX ISS bondization: the coupon, amortization and offer schedule of one bond, past and future. */
data class BondSchedule(
    val secid: String,
    val faceUnit: CurrencyCode,
    val coupons: List<Coupon>,
    val amortizations: List<Amortization>,
    val offers: List<Offer>,
    val fetchedAt: Instant,
)

/** MOEX ISS description fields used by analytics. [emitterId] groups the securities of one issuer. */
data class SecurityInfo(
    val secid: String,
    val emitterId: String?,
    val bondType: String?,
    val bondSubtype: String?,
    val hasDefault: Boolean,
    val hasTechnicalDefault: Boolean,
    val fetchedAt: Instant,
)
```

`domain/src/main/kotlin/ru/enzolu/invest/domain/market/MoexMarket.kt`:

```kotlin
package ru.enzolu.invest.domain.market

/** MOEX ISS stock-engine markets the bot reads history from; [path] is the ISS URL segment. */
enum class MoexMarket(val path: String, val unit: QuoteUnit) {
    SHARES("shares", QuoteUnit.CURRENCY),
    BONDS("bonds", QuoteUnit.PERCENT_OF_NOMINAL),
    INDEX("index", QuoteUnit.POINTS),
    ;

    companion object {
        private val BOARDS = mapOf(
            "TQBR" to SHARES, "TQTF" to SHARES,
            "TQOB" to BONDS, "TQCB" to BONDS, "TQIR" to BONDS,
            "SNDX" to INDEX, "RTSI" to INDEX,
        )

        /** Market of a MOEX board (T-Invest classCode equals the board); null for boards outside MOEX, e.g. SPBRU. */
        fun ofBoard(board: String): MoexMarket? = BOARDS[board]
    }
}
```

`domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketDataPorts.kt`:

```kotlin
package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo

/** MOEX ISS, read-only. Every failure is a [MarketDataException]. */
interface MoexPort {
    /** Bars from [from] to [till] inclusive, oldest first; days without a close (no trades) are skipped. */
    fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar>

    /** G-curve published for [date]; empty on non-trading days. */
    fun gCurve(date: LocalDate): List<GCurvePoint>

    fun bondSchedule(secid: String): BondSchedule

    /** Null when MOEX does not know [secid]. */
    fun securityInfo(secid: String): SecurityInfo?
}

/** Bank of Russia, read-only. Every failure is a [MarketDataException]. */
interface CbrPort {
    /** Official rates for [date]; on a non-working day CBR answers with the rates in effect, dated by CBR. */
    fun fxRates(date: LocalDate): List<OfficialFx>

    /** Key rate per working day in [from]..[till], oldest first. */
    fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate>
}

class MarketDataException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
```

`domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketRepositories.kt`:

```kotlin
package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo

interface MarketBarRepository {
    /** Inserts or replaces bars by (secid, board, date). */
    fun saveAll(bars: List<DailyBar>)

    /** Bars of one series with date in [from]..[to], oldest first. */
    fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate): List<DailyBar>

    fun latestDate(secid: String, board: String): LocalDate?
}

interface KeyRateRepository {
    /** Inserts or replaces rates by date. */
    fun saveAll(rates: List<KeyRate>)

    /** Rates with date in [from]..[to], oldest first. */
    fun findRange(from: LocalDate, to: LocalDate): List<KeyRate>

    fun latestDate(): LocalDate?
}

interface FxRateRepository {
    /** Inserts or replaces rates by (date, currency). */
    fun saveAll(rates: List<OfficialFx>)

    /** Rates with date in [from]..[to], ordered by date, then currency. */
    fun findRange(from: LocalDate, to: LocalDate): List<OfficialFx>

    fun latestDate(): LocalDate?
}

interface GCurveRepository {
    /** Inserts or replaces points by (date, tenor). */
    fun saveAll(points: List<GCurvePoint>)

    /** Points of one date ordered by tenor. */
    fun findOn(date: LocalDate): List<GCurvePoint>

    /** The newest [limit] dates that have points, newest first. */
    fun latestDates(limit: Int): List<LocalDate>
}

interface SecurityInfoRepository {
    /** Inserts or replaces by secid. */
    fun upsert(info: SecurityInfo)

    fun findBySecids(secids: Collection<String>): List<SecurityInfo>
}

interface BondScheduleRepository {
    /** Inserts or replaces by secid. */
    fun upsert(schedule: BondSchedule)

    fun findBySecids(secids: Collection<String>): List<BondSchedule>
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :domain:test`
Expected: PASS (all domain tests).

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/market domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketDataPorts.kt domain/src/main/kotlin/ru/enzolu/invest/domain/port/MarketRepositories.kt domain/src/test/kotlin/ru/enzolu/invest/domain/market
git commit -m "Add market data types and read-only MOEX/CBR ports to the domain"
```

---
### Task 2: Decimal math — exp/ln/pow, day count, bisection, discounting

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/BigMath.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/DayCount.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/RootFinder.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/Discounting.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/math/BigMathTest.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/math/DiscountingTest.kt`

**Interfaces:**
- Consumes: nothing new.
- Produces (package `ru.enzolu.invest.analytics.math`):
  - `object BigMath { val MC: MathContext; fun exp(x: BigDecimal): BigDecimal; fun ln(x: BigDecimal): BigDecimal; fun pow(base: BigDecimal, exponent: BigDecimal): BigDecimal; fun sqrt(x: BigDecimal): BigDecimal }`
  - `object DayCount { fun years(from: LocalDate, to: LocalDate): BigDecimal }` (ACT/365)
  - `object RootFinder { fun bisect(low: BigDecimal, high: BigDecimal, tolerance: BigDecimal, f: (BigDecimal) -> BigDecimal): BigDecimal? }`
  - `data class TimedAmount(val years: BigDecimal, val amount: BigDecimal)`
  - `object Discounting { fun presentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal; fun timeWeightedPresentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal }`

Why: the domain rule forbids `Double` for yields and rates; XIRR, YTM, duration and volatility need non-integer
powers and logarithms, so they run on `BigDecimal` with 34 significant digits (`MathContext.DECIMAL128`), computed
internally with 50.

- [ ] **Step 1: Write the failing tests**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/math/BigMathTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class BigMathTest {

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String = "1e-28") {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `exp matches reference values`() {
        BigMath.exp(BigDecimal.ONE).shouldBeNear("2.718281828459045235360287471352662")
        BigMath.exp(BigDecimal("-5")).shouldBeNear("0.006737946999085467096636048423148424")
        BigMath.exp(BigDecimal.ZERO) shouldBe BigDecimal.ONE.round(BigMath.MC)
        BigMath.exp(BigDecimal("24")).shouldBeNear("26489122129.84347229413916215281", "1e-18")
    }

    @Test
    fun `ln matches reference values`() {
        BigMath.ln(BigDecimal("2")).shouldBeNear("0.6931471805599453094172321214581766")
        BigMath.ln(BigDecimal("10")).shouldBeNear("2.302585092994045684017991454684364")
        BigMath.ln(BigDecimal("0.3")).shouldBeNear("-1.203972804325935992622746217761838")
        BigMath.ln(BigDecimal.ONE).shouldBeNear("0")
    }

    @Test
    fun `ln rejects non-positive arguments`() {
        shouldThrow<IllegalArgumentException> { BigMath.ln(BigDecimal.ZERO) }
        shouldThrow<IllegalArgumentException> { BigMath.ln(BigDecimal("-1")) }
    }

    @Test
    fun `pow and sqrt`() {
        BigMath.pow(BigDecimal("1.1"), BigDecimal("0.5")).shouldBeNear("1.048808848170151546991453513679938")
        BigMath.pow(BigDecimal("2"), BigDecimal("10")).shouldBeNear("1024", "1e-25")
        BigMath.sqrt(BigDecimal("1.1")).shouldBeNear("1.048808848170151546991453513679938")
    }
}
```

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/math/DiscountingTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test

class DiscountingTest {

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String = "1e-25") {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `ACT 365 year fractions`() {
        DayCount.years(LocalDate.parse("2025-01-01"), LocalDate.parse("2026-01-01")).shouldBeNear("1")
        DayCount.years(LocalDate.parse("2025-01-01"), LocalDate.parse("2025-07-02")).shouldBeNear("0.498630136986301369863013698630137")
    }

    @Test
    fun `present value discounts with annual compounding`() {
        val amounts = listOf(TimedAmount(BigDecimal.ONE, BigDecimal("110")), TimedAmount(BigDecimal("2"), BigDecimal("121")))
        Discounting.presentValue(amounts, BigDecimal("0.1")).shouldBeNear("200")
        Discounting.timeWeightedPresentValue(amounts, BigDecimal("0.1")).shouldBeNear("300")
    }

    @Test
    fun `bisection finds a root inside a sign change`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal("2"), BigDecimal("1e-20")) { it * it - BigDecimal("2") }!!
            .shouldBeNear("1.41421356237309504880", "1e-19")
    }

    @Test
    fun `bisection returns null without a sign change`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal("1e-10")) { it + BigDecimal.ONE } shouldBe null
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.math.*'`
Expected: FAIL — compilation errors (`BigMath`, `DayCount`, `RootFinder`, `Discounting` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/BigMath.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Decimal exp/ln/pow for rates, yields and volatility; doubles are not used for them (domain-types rule).
 * Results have 34 significant digits ([MC]); series run with 50.
 */
object BigMath {
    val MC: MathContext = MathContext.DECIMAL128

    private val WORK = MathContext(50, RoundingMode.HALF_EVEN)
    private val EPSILON = BigDecimal.ONE.movePointLeft(48)
    private val TWO = BigDecimal(2)
    private val REDUCED_LIMIT = BigDecimal("0.5")
    private val LN2: BigDecimal = atanhSeries(BigDecimal.ONE.divide(BigDecimal(3), WORK)).multiply(TWO, WORK)

    fun exp(x: BigDecimal): BigDecimal {
        if (x.signum() < 0) return BigDecimal.ONE.divide(expUnrounded(x.negate()), MC)
        return expUnrounded(x).round(MC)
    }

    fun ln(x: BigDecimal): BigDecimal {
        require(x.signum() > 0) { "ln of a non-positive number: ${x.toPlainString()}" }
        var mantissa = x
        var exponent = 0
        while (mantissa >= TWO) {
            mantissa = mantissa.divide(TWO, WORK)
            exponent++
        }
        while (mantissa < BigDecimal.ONE) {
            mantissa = mantissa.multiply(TWO, WORK)
            exponent--
        }
        val z = (mantissa - BigDecimal.ONE).divide(mantissa + BigDecimal.ONE, WORK)
        return LN2.multiply(BigDecimal(exponent), WORK).add(atanhSeries(z).multiply(TWO, WORK), WORK).round(MC)
    }

    fun pow(base: BigDecimal, exponent: BigDecimal): BigDecimal = exp(exponent.multiply(ln(base), WORK))

    fun sqrt(x: BigDecimal): BigDecimal = x.sqrt(MC)

    /** exp(x) for x ≥ 0: halve until small, Taylor series, square back. */
    private fun expUnrounded(x: BigDecimal): BigDecimal {
        var reduced = x
        var halvings = 0
        while (reduced > REDUCED_LIMIT) {
            reduced = reduced.divide(TWO, WORK)
            halvings++
        }
        var sum = BigDecimal.ONE
        var term = BigDecimal.ONE
        var n = 1
        while (term.abs() > EPSILON) {
            term = term.multiply(reduced, WORK).divide(BigDecimal(n), WORK)
            sum = sum.add(term, WORK)
            n++
        }
        repeat(halvings) { sum = sum.multiply(sum, WORK) }
        return sum
    }

    /** atanh(z) = z + z³/3 + z⁵/5 + … for 0 ≤ z ≤ 1/3. */
    private fun atanhSeries(z: BigDecimal): BigDecimal {
        val zSquared = z.multiply(z, WORK)
        var power = z
        var sum = z
        var n = 3
        while (true) {
            power = power.multiply(zSquared, WORK)
            val term = power.divide(BigDecimal(n), WORK)
            if (term.abs() < EPSILON) return sum
            sum = sum.add(term, WORK)
            n += 2
        }
    }
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/DayCount.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** ACT/365 day count, the convention MOEX uses for OFZ yields. */
object DayCount {
    private val DAYS_IN_YEAR = BigDecimal(365)

    fun years(from: LocalDate, to: LocalDate): BigDecimal =
        BigDecimal(ChronoUnit.DAYS.between(from, to)).divide(DAYS_IN_YEAR, BigMath.MC)
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/RootFinder.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import java.math.BigDecimal

object RootFinder {
    private val TWO = BigDecimal(2)

    /** Root of [f] on [low]..[high] by bisection to [tolerance]; null when [f] has the same sign at both ends. */
    fun bisect(low: BigDecimal, high: BigDecimal, tolerance: BigDecimal, f: (BigDecimal) -> BigDecimal): BigDecimal? {
        var a = low
        var b = high
        var fa = f(a)
        val fb = f(b)
        if (fa.signum() == 0) return a
        if (fb.signum() == 0) return b
        if (fa.signum() == fb.signum()) return null
        while (b - a > tolerance) {
            val mid = (a + b).divide(TWO, BigMath.MC)
            val fm = f(mid)
            if (fm.signum() == 0) return mid
            if (fm.signum() == fa.signum()) {
                a = mid
                fa = fm
            } else {
                b = mid
            }
        }
        return (a + b).divide(TWO, BigMath.MC)
    }
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/math/Discounting.kt`:

```kotlin
package ru.enzolu.invest.analytics.math

import java.math.BigDecimal

/** An amount due [years] after the valuation date. */
data class TimedAmount(val years: BigDecimal, val amount: BigDecimal)

/** Annual compounding: a flow due in t years is worth amount × (1 + rate)^(−t) today. */
object Discounting {

    fun presentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal =
        sum(amounts, rate) { it.amount }

    /** Σ years × discounted amount: the numerator of Macaulay duration. */
    fun timeWeightedPresentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal =
        sum(amounts, rate) { it.years.multiply(it.amount, BigMath.MC) }

    private fun sum(amounts: List<TimedAmount>, rate: BigDecimal, weight: (TimedAmount) -> BigDecimal): BigDecimal {
        require(rate > BigDecimal.ONE.negate()) { "Rate must exceed -100 %: ${rate.toPlainString()}" }
        val logGrowth = BigMath.ln(BigDecimal.ONE + rate)
        return amounts.fold(BigDecimal.ZERO) { acc, amount ->
            val discount = BigMath.exp(amount.years.multiply(logGrowth, BigMath.MC).negate())
            acc.add(weight(amount).multiply(discount, BigMath.MC), BigMath.MC)
        }
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/math analytics/src/test/kotlin/ru/enzolu/invest/analytics/math
git commit -m "Add decimal exp/ln, ACT/365 day count, bisection and discounting"
```

---
### Task 3: Returns — XIRR and TWR

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/Xirr.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/Twr.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/XirrTest.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/TwrTest.kt`

**Interfaces:**
- Consumes: `BigMath`, `DayCount`, `RootFinder`, `TimedAmount`, `Discounting` (Task 2); `Ratio` (domain).
- Produces (package `ru.enzolu.invest.analytics.returns`):
  - `data class DatedAmount(val date: LocalDate, val amount: BigDecimal)`
  - `object Xirr { fun of(flows: List<DatedAmount>): Ratio? }`
  - `data class DayValue(val date: LocalDate, val value: BigDecimal, val externalFlow: BigDecimal)`
  - `data class TwrResult(val from: LocalDate, val to: LocalDate, val totalReturn: Ratio, val maxDrawdown: Ratio, val currentDrawdown: Ratio)`
  - `object Twr { fun of(days: List<DayValue>): TwrResult? }`

- [ ] **Step 1: Write the failing tests**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/XirrTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class XirrTest {

    private fun flow(date: String, amount: String) = DatedAmount(LocalDate.parse(date), BigDecimal(amount))

    private fun Ratio?.shouldBeNear(expected: String, tolerance: String = "1e-10") {
        withClue("$this vs $expected") {
            ((this!!.value - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `one deposit grown by ten percent in a year`() {
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "1100"))).shouldBeNear("0.1")
    }

    @Test
    fun `two deposits and a final value`() {
        // Reference value computed independently (bisection in Python, ACT/365).
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2025-07-02", "-1000"), flow("2026-01-01", "2200")))
            .shouldBeNear("0.13462697984707", "1e-9")
    }

    @Test
    fun `a loss gives a negative rate`() {
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "800"))).shouldBeNear("-0.2")
    }

    @Test
    fun `flows without both signs have no rate`() {
        Xirr.of(emptyList()) shouldBe null
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2025-06-01", "-5"))) shouldBe null
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "0"))) shouldBe null
    }
}
```

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/TwrTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class TwrTest {

    private fun day(date: String, value: String, flow: String = "0") =
        DayValue(LocalDate.parse(date), BigDecimal(value), BigDecimal(flow))

    @Test
    fun `chain-links daily returns excluding deposits`() {
        val result = Twr.of(
            listOf(
                day("2026-10-26", "100"),
                day("2026-10-27", "110"),
                day("2026-10-28", "160", flow = "50"),
                day("2026-10-29", "132"),
            ),
        )!!

        result.from shouldBe LocalDate.parse("2026-10-26")
        result.to shouldBe LocalDate.parse("2026-10-29")
        // 1.1 × (110 / 110) × (132 / 160) − 1
        result.totalReturn shouldBe Ratio.ofPercent("-9.25")
        result.maxDrawdown shouldBe Ratio.ofPercent("-17.5")
        result.currentDrawdown shouldBe Ratio.ofPercent("-17.5")
    }

    @Test
    fun `days are sorted before linking and a recovery ends the drawdown`() {
        val result = Twr.of(listOf(day("2026-10-28", "120"), day("2026-10-26", "100"), day("2026-10-27", "90")))!!

        result.totalReturn shouldBe Ratio.ofPercent("20")
        result.maxDrawdown shouldBe Ratio.ofPercent("-10")
        result.currentDrawdown shouldBe Ratio.ZERO
    }

    @Test
    fun `fewer than two days or a zero starting value give no result`() {
        Twr.of(listOf(day("2026-10-26", "100"))) shouldBe null
        Twr.of(listOf(day("2026-10-26", "0"), day("2026-10-27", "100", flow = "100"))) shouldBe null
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.returns.*'`
Expected: FAIL — compilation errors (`Xirr`, `Twr` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/Xirr.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.DayCount
import ru.enzolu.invest.analytics.math.Discounting
import ru.enzolu.invest.analytics.math.RootFinder
import ru.enzolu.invest.analytics.math.TimedAmount
import ru.enzolu.invest.domain.money.Ratio

/** An amount on a date. For XIRR, the investor's side: negative = money put in, positive = taken out or held. */
data class DatedAmount(val date: LocalDate, val amount: BigDecimal)

/** Money-weighted return (spec §7.4). */
object Xirr {
    private val LOW = BigDecimal("-0.99")
    private val HIGH = BigDecimal("10")
    private val TOLERANCE = BigDecimal("1e-12")

    /** Annual rate (ACT/365, annual compounding); null without both signs or without a root in −99 %..1000 %. */
    fun of(flows: List<DatedAmount>): Ratio? {
        val nonZero = flows.filter { it.amount.signum() != 0 }
        if (nonZero.none { it.amount.signum() < 0 } || nonZero.none { it.amount.signum() > 0 }) return null
        val start = nonZero.minOf { it.date }
        val timed = nonZero.map { TimedAmount(DayCount.years(start, it.date), it.amount) }
        return RootFinder.bisect(LOW, HIGH, TOLERANCE) { rate -> Discounting.presentValue(timed, rate) }?.let(::Ratio)
    }
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/Twr.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.money.Ratio

/** End-of-day portfolio value and that day's external flow (deposits positive, withdrawals negative). */
data class DayValue(val date: LocalDate, val value: BigDecimal, val externalFlow: BigDecimal)

/** Time-weighted return over [from]..[to]; drawdowns are from the running peak of the growth index (≤ 0). */
data class TwrResult(
    val from: LocalDate,
    val to: LocalDate,
    val totalReturn: Ratio,
    val maxDrawdown: Ratio,
    val currentDrawdown: Ratio,
)

/** Time-weighted return (spec §7.4) from daily snapshots. */
object Twr {
    /**
     * Chain-links r = (V_t − F_t) / V_{t−1} − 1: flows count at the end of their day, and the first day's flow is part
     * of the starting value. Null with fewer than two days or a non-positive value on any day but the last.
     */
    fun of(days: List<DayValue>): TwrResult? {
        val sorted = days.sortedBy { it.date }
        if (sorted.size < 2 || sorted.dropLast(1).any { it.value.signum() <= 0 }) return null
        var index = BigDecimal.ONE
        var peak = BigDecimal.ONE
        var maxDrawdown = BigDecimal.ZERO
        for ((previous, day) in sorted.zipWithNext()) {
            index = index.multiply((day.value - day.externalFlow).divide(previous.value, BigMath.MC), BigMath.MC)
            if (index > peak) peak = index
            val drawdown = index.divide(peak, BigMath.MC) - BigDecimal.ONE
            if (drawdown < maxDrawdown) maxDrawdown = drawdown
        }
        val currentDrawdown = index.divide(peak, BigMath.MC) - BigDecimal.ONE
        return TwrResult(sorted.first().date, sorted.last().date, Ratio(index - BigDecimal.ONE), Ratio(maxDrawdown), Ratio(currentDrawdown))
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns
git commit -m "Add XIRR and time-weighted return with drawdowns"
```

---
### Task 4: Bond math — YTM to maturity or offer, durations, floaters

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/bond/BondMath.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/bond/BondMathTest.kt`

**Interfaces:**
- Consumes: `BigMath`, `DayCount`, `RootFinder`, `TimedAmount`, `Discounting` (Task 2); `BondSchedule`, `Coupon`,
  `Amortization`, `Offer` (Task 1); `Ratio`.
- Produces (package `ru.enzolu.invest.analytics.bond`):
  - `enum class YieldBasis { MATURITY, OFFER }`
  - `sealed interface BondMetrics`
  - `data class FixedBondMetrics(val basis: YieldBasis, val horizon: LocalDate, val ytm: Ratio, val macaulayYears: BigDecimal, val modifiedYears: BigDecimal) : BondMetrics`
  - `data class FloaterMetrics(val nextCoupon: LocalDate, val durationYears: BigDecimal) : BondMetrics`
  - `object BondMath { fun metrics(schedule: BondSchedule, floating: Boolean, settle: LocalDate, dirtyPrice: BigDecimal): BondMetrics? }`

Rules (spec §7.3):
- Future principal = amortizations dated after `settle` with a positive value; none → `null` (perpetual or fully
  repaid). Coupons after the last repayment are ignored (MOEX lists them with `value = null` for amortizing bonds).
- `floating` (T-Invest `FLOATING` flag) or any unknown coupon up to the horizon (offer, else last repayment) →
  `FloaterMetrics` (as implemented in Task 4 after review): no YTM,
  duration ≈ time to the next coupon (next reset).
- The nearest future offer before the last repayment sets the horizon: coupons and repayments up to it, plus the
  outstanding principal redeemed at the offer price (100 % when MOEX has none).
- YTM: effective annual, ACT/365, solved by bisection on −99 %..1000 % against the dirty price (clean + accrued).
  Macaulay duration = Σ t × PV / price, modified = Macaulay / (1 + YTM); both rounded to 6 decimals of a year.

- [ ] **Step 1: Write the failing test**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/bond/BondMathTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.bond

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.CurrencyCode

class BondMathTest {

    private fun date(text: String) = LocalDate.parse(text)

    private fun coupon(date: String, value: String?) =
        Coupon(date(date), null, null, value?.let(::BigDecimal), null)

    private fun schedule(coupons: List<Coupon>, amortizations: List<Amortization>, offers: List<Offer> = emptyList()) =
        BondSchedule("TEST", CurrencyCode.RUB, coupons, amortizations, offers, Instant.parse("2026-10-31T10:00:00Z"))

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String) {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    /** OFZ 26233: 6.1 % semiannual coupons of 30.42 RUB, maturity 2035-07-18 (MOEX ISS bondization). */
    private val ofz26233 = schedule(
        coupons = listOf(
            "2026-07-29", "2027-01-27", "2027-07-28", "2028-01-26", "2028-07-26", "2029-01-24", "2029-07-25",
            "2030-01-23", "2030-07-24", "2031-01-22", "2031-07-23", "2032-01-21", "2032-07-21", "2033-01-19",
            "2033-07-20", "2034-01-18", "2034-07-19", "2035-01-17", "2035-07-18",
        ).map { coupon(it, "30.42") },
        amortizations = listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true)),
    )

    @Test
    fun `fixed coupon bond to maturity matches the reference and the MOEX cross-check`() {
        // MOEX ISS 2026-10-30: CLOSE 56.715 %, ACCINT 15.54, YIELDCLOSE 15.81 %, DURATION 2188 days.
        val metrics = BondMath.metrics(ofz26233, floating = false, settle = date("2026-10-30"), dirtyPrice = BigDecimal("582.69"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.MATURITY
        metrics.horizon shouldBe date("2035-07-18")
        // Reference computed independently (Python bisection, ACT/365, annual compounding).
        metrics.ytm.value.shouldBeNear("0.1580462207", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("6.006429")
        metrics.modifiedYears shouldBe BigDecimal("5.186692")
        metrics.ytm.value.shouldBeNear("0.1581", "0.0005")
        (metrics.macaulayYears * BigDecimal(365)).shouldBeNear("2188", "11")
    }

    @Test
    fun `the nearest offer sets the horizon and redeems at the offer price`() {
        val bond = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "40"), coupon("2027-07-01", "40"), coupon("2028-01-01", "40")),
            amortizations = listOf(Amortization(date("2028-01-01"), BigDecimal("1000"), maturity = true)),
            offers = listOf(Offer(date("2027-01-01"), "Оферта", BigDecimal("100"))),
        )

        val metrics = BondMath.metrics(bond, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.OFFER
        metrics.horizon shouldBe date("2027-01-01")
        metrics.ytm.value.shouldBeNear("0.0816136777", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("0.980605")
        metrics.modifiedYears shouldBe BigDecimal("0.906613")
    }

    @Test
    fun `amortizing bond ignores unset coupons after the last repayment`() {
        val bond = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "20"), coupon("2027-07-01", null)),
            amortizations = listOf(
                Amortization(date("2026-07-01"), BigDecimal("500"), maturity = false),
                Amortization(date("2027-01-01"), BigDecimal("500"), maturity = false),
                Amortization(date("2027-07-01"), BigDecimal.ZERO, maturity = false),
            ),
        )

        val metrics = BondMath.metrics(bond, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.MATURITY
        metrics.horizon shouldBe date("2027-01-01")
        metrics.ytm.value.shouldBeNear("0.0818452890", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("0.738196")
        metrics.modifiedYears shouldBe BigDecimal("0.682349")
    }

    @Test
    fun `floating flag or an unknown coupon gives floater metrics without a yield`() {
        val known = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "40")),
            amortizations = listOf(Amortization(date("2027-01-01"), BigDecimal("1000"), maturity = true)),
        )
        val unknown = known.copy(coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", null)))
        val expected = FloaterMetrics(date("2026-07-01"), BigDecimal("0.495890"))

        BondMath.metrics(known, floating = true, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe expected
        BondMath.metrics(unknown, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe expected
    }

    @Test
    fun `a bond without future principal has no metrics`() {
        val perpetual = schedule(coupons = listOf(coupon("2026-07-01", "40")), amortizations = emptyList())
        val repaid = schedule(
            coupons = listOf(coupon("2025-07-01", "40")),
            amortizations = listOf(Amortization(date("2025-07-01"), BigDecimal("1000"), maturity = true)),
        )

        BondMath.metrics(perpetual, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe null
        BondMath.metrics(repaid, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe null
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.bond.BondMathTest'`
Expected: FAIL — compilation errors (`BondMath`, `FixedBondMetrics` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/bond/BondMath.kt`:

```kotlin
package ru.enzolu.invest.analytics.bond

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.math.DayCount
import ru.enzolu.invest.analytics.math.Discounting
import ru.enzolu.invest.analytics.math.RootFinder
import ru.enzolu.invest.analytics.math.TimedAmount
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.Ratio

enum class YieldBasis { MATURITY, OFFER }

sealed interface BondMetrics

/** Fixed, fully known coupons: yield to [horizon] (maturity or the nearest offer), effective annual, ACT/365. */
data class FixedBondMetrics(
    val basis: YieldBasis,
    val horizon: LocalDate,
    val ytm: Ratio,
    val macaulayYears: BigDecimal,
    val modifiedYears: BigDecimal,
) : BondMetrics

/** Floating or not yet set coupons: no YTM (spec §7.3); duration ≈ years to the next coupon (the next reset). */
data class FloaterMetrics(val nextCoupon: LocalDate, val durationYears: BigDecimal) : BondMetrics

object BondMath {
    private val LOW = BigDecimal("-0.99")
    private val HIGH = BigDecimal("10")
    private val TOLERANCE = BigDecimal("1e-12")
    private val PAR_PERCENT = BigDecimal(100)
    private const val YEARS_SCALE = 6

    /**
     * Metrics on [settle] for one bond priced at [dirtyPrice] (clean price + accrued interest, face currency).
     * Null without future principal (perpetual or repaid bonds) or without a yield in −99 %..1000 %.
     */
    fun metrics(schedule: BondSchedule, floating: Boolean, settle: LocalDate, dirtyPrice: BigDecimal): BondMetrics? {
        require(dirtyPrice.signum() > 0) { "Non-positive dirty price of ${schedule.secid}: $dirtyPrice" }
        val principal = schedule.amortizations.filter { it.date > settle && it.value.signum() > 0 }.sortedBy { it.date }
        if (principal.isEmpty()) return null
        val lastRepayment = principal.last().date
        val coupons = schedule.coupons.filter { it.date > settle && it.date <= lastRepayment }.sortedBy { it.date }
        if (floating || coupons.any { it.value == null }) {
            val next = coupons.firstOrNull()?.date ?: lastRepayment
            return FloaterMetrics(next, DayCount.years(settle, next).setScale(YEARS_SCALE, RoundingMode.HALF_EVEN))
        }
        val offer = schedule.offers.filter { it.date > settle && it.date < lastRepayment }.minByOrNull { it.date }
        val horizon = offer?.date ?: lastRepayment
        val timed = cashFlows(coupons, principal, offer, horizon).map { (date, amount) ->
            TimedAmount(DayCount.years(settle, date), amount)
        }
        val ytm = RootFinder.bisect(LOW, HIGH, TOLERANCE) { rate -> Discounting.presentValue(timed, rate) - dirtyPrice }
            ?: return null
        val macaulay = Discounting.timeWeightedPresentValue(timed, ytm).divide(dirtyPrice, BigMath.MC)
        val modified = macaulay.divide(BigDecimal.ONE + ytm, BigMath.MC)
        return FixedBondMetrics(
            basis = if (offer == null) YieldBasis.MATURITY else YieldBasis.OFFER,
            horizon = horizon,
            ytm = Ratio(ytm),
            macaulayYears = macaulay.setScale(YEARS_SCALE, RoundingMode.HALF_EVEN),
            modifiedYears = modified.setScale(YEARS_SCALE, RoundingMode.HALF_EVEN),
        )
    }

    /** Coupons and repayments up to [horizon]; at an offer the outstanding principal is redeemed at the offer price. */
    private fun cashFlows(
        coupons: List<Coupon>,
        principal: List<Amortization>,
        offer: Offer?,
        horizon: LocalDate,
    ): List<Pair<LocalDate, BigDecimal>> = buildList {
        coupons.filter { it.date <= horizon }.forEach { add(it.date to it.value!!) }
        principal.filter { it.date <= horizon }.forEach { add(it.date to it.value) }
        if (offer != null) {
            val outstanding = principal.filter { it.date > horizon }.fold(BigDecimal.ZERO) { acc, it -> acc + it.value }
            add(horizon to outstanding.multiply(offer.pricePercent ?: PAR_PERCENT).movePointLeft(2))
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/bond analytics/src/test/kotlin/ru/enzolu/invest/analytics/bond
git commit -m "Add bond yield to maturity or offer, Macaulay and modified duration"
```

---
### Task 5: Instrument statistics — day change, volatility, drawdowns, traded value

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/instrument/InstrumentStats.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/instrument/InstrumentStatsTest.kt`

**Interfaces:**
- Consumes: `BigMath` (Task 2); `DailyBar`, `canonical()` (Task 1); `Ratio`.
- Produces (package `ru.enzolu.invest.analytics.instrument`):
  `data class InstrumentStats(val lastDate: LocalDate, val lastClose: BigDecimal, val dayChange: Ratio?, val volatility20: Ratio?, val drawdown20: Ratio?, val drawdown250: Ratio?, val averageTradedValue20: BigDecimal?)`
  with `companion object { fun of(bars: List<DailyBar>): InstrumentStats? }`.

Rules (spec §7.2, deviation 2): statistics use main-session closes; a window that is not full gives `null`
(«нет данных»), never a partial value. Volatility = sample standard deviation of the last 20 daily log returns
× √252. Drawdown = last close / highest close of the window − 1.

- [ ] **Step 1: Write the failing test**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/instrument/InstrumentStatsTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.instrument

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.Ratio

class InstrumentStatsTest {

    private val start = LocalDate.parse("2026-01-01")

    private fun bars(closes: List<String>, tradedValue: String? = "1000") = closes.mapIndexed { i, close ->
        DailyBar("SBER", "TQBR", start.plusDays(i.toLong()), BigDecimal(close), QuoteUnit.CURRENCY, tradedValue?.let(::BigDecimal))
    }

    @Test
    fun `statistics over a full twenty-day window`() {
        // 21 closes alternating 100 and 110: log returns ±ln(1.1), mean 0.
        val closes = List(21) { if (it % 2 == 0) "100" else "110" }

        val stats = InstrumentStats.of(bars(closes).shuffled())!!

        stats.lastDate shouldBe start.plusDays(20)
        stats.lastClose shouldBe BigDecimal("100")
        stats.dayChange shouldBe Ratio(BigDecimal("-0.090909090909"))
        // ln(1.1) × √(20/19) × √252, reference computed with Python decimal.
        withClue(stats.volatility20.toString()) {
            ((stats.volatility20!!.value - BigDecimal("1.552307502883")).abs() <= BigDecimal("1e-12")) shouldBe true
        }
        stats.drawdown20 shouldBe Ratio(BigDecimal("-0.090909090909"))
        stats.drawdown250 shouldBe null
        stats.averageTradedValue20 shouldBe BigDecimal("1000")
    }

    @Test
    fun `250-day drawdown needs 250 bars`() {
        val closes = List(249) { "200" } + "150"

        val stats = InstrumentStats.of(bars(closes))!!

        stats.drawdown250 shouldBe Ratio.ofPercent("-25")
        stats.drawdown20 shouldBe Ratio.ofPercent("-25")
    }

    @Test
    fun `short history leaves windows empty`() {
        val stats = InstrumentStats.of(bars(listOf("100")))!!

        stats.dayChange shouldBe null
        stats.volatility20 shouldBe null
        stats.drawdown20 shouldBe null
        stats.averageTradedValue20 shouldBe null
        InstrumentStats.of(emptyList()) shouldBe null
    }

    @Test
    fun `average traded value needs a value on every bar of the window`() {
        InstrumentStats.of(bars(List(20) { "100" }, tradedValue = null))!!.averageTradedValue20 shouldBe null
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.instrument.InstrumentStatsTest'`
Expected: FAIL — compilation error (`InstrumentStats` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/instrument/InstrumentStats.kt`:

```kotlin
package ru.enzolu.invest.analytics.instrument

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.Ratio

/** Price statistics from main-session closes (spec §7.2). A window that is not full gives null. */
data class InstrumentStats(
    val lastDate: LocalDate,
    val lastClose: BigDecimal,
    /** Last close vs the previous bar's close. */
    val dayChange: Ratio?,
    /** Sample standard deviation of the last 20 daily log returns, annualized with √252. */
    val volatility20: Ratio?,
    /** Last close vs the highest close of the last 20 bars (≤ 0). */
    val drawdown20: Ratio?,
    /** Last close vs the highest close of the last 250 bars (≤ 0). */
    val drawdown250: Ratio?,
    /** Mean traded value of the last 20 bars, RUB. */
    val averageTradedValue20: BigDecimal?,
) {
    companion object {
        private const val SHORT_WINDOW = 20
        private const val LONG_WINDOW = 250
        private val TRADING_DAYS = BigDecimal(252)

        fun of(bars: List<DailyBar>): InstrumentStats? {
            val sorted = bars.sortedBy { it.date }
            val last = sorted.lastOrNull() ?: return null
            val closes = sorted.map { it.close }
            return InstrumentStats(
                lastDate = last.date,
                lastClose = last.close,
                dayChange = if (closes.size >= 2) change(closes[closes.size - 2], last.close) else null,
                volatility20 = volatility(closes.takeLast(SHORT_WINDOW + 1)),
                drawdown20 = drawdown(closes, SHORT_WINDOW),
                drawdown250 = drawdown(closes, LONG_WINDOW),
                averageTradedValue20 = averageTradedValue(sorted.takeLast(SHORT_WINDOW)),
            )
        }

        private fun change(from: BigDecimal, to: BigDecimal) = Ratio(to.divide(from, BigMath.MC) - BigDecimal.ONE)

        private fun volatility(closes: List<BigDecimal>): Ratio? {
            if (closes.size < SHORT_WINDOW + 1) return null
            val returns = closes.zipWithNext { previous, close -> BigMath.ln(close.divide(previous, BigMath.MC)) }
            val mean = returns.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(returns.size), BigMath.MC)
            val variance = returns.fold(BigDecimal.ZERO) { acc, r -> acc + (r - mean).pow(2, BigMath.MC) }
                .divide(BigDecimal(returns.size - 1), BigMath.MC)
            return Ratio(BigMath.sqrt(variance.multiply(TRADING_DAYS, BigMath.MC)))
        }

        private fun drawdown(closes: List<BigDecimal>, window: Int): Ratio? {
            if (closes.size < window) return null
            return change(closes.takeLast(window).max(), closes.last())
        }

        private fun averageTradedValue(window: List<DailyBar>): BigDecimal? {
            val values = window.mapNotNull { it.tradedValue }
            if (window.size < SHORT_WINDOW || values.size < window.size) return null
            return values.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(values.size), BigMath.MC).canonical()
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/instrument analytics/src/test/kotlin/ru/enzolu/invest/analytics/instrument
git commit -m "Add instrument statistics: day change, volatility, drawdowns, traded value"
```

---
### Task 6: Portfolio allocation by class, sector, currency and issuer

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/Allocation.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/AllocationTest.kt`

**Interfaces:**
- Consumes: `PortfolioSnapshot`, `Position`, `Instrument`, `InstrumentUid`, `Money`, `sum`, `Ratio`, `FxRate`,
  `CurrencyCode` (domain).
- Produces (package `ru.enzolu.invest.analytics.portfolio`):
  - `data class Slice(val key: String, val label: String, val value: Money, val weight: Ratio)`
  - `data class Allocation(val total: Money, val byClass: List<Slice>, val bySector: List<Slice>, val byCurrency: List<Slice>, val byIssuer: List<Slice>, val unconverted: List<InstrumentUid>)`
  - `object AllocationCalculator { const val CASH = "CASH"; const val UNKNOWN = "UNKNOWN"; fun of(snapshot: PortfolioSnapshot, instruments: Map<InstrumentUid, Instrument>, issuers: Map<InstrumentUid, String>, fx: Map<CurrencyCode, FxRate>): Allocation? }`

Rules (spec §7.4): a position's value is market value + accrued interest, converted to the snapshot's base currency
with `fx` (keyed by the position currency); a position without a rate is left out and listed in `unconverted`. Cash
is its own slice (`CASH`) in the class, sector and issuer views and joins its currency in the currency view. Class
keys are `InstrumentType` names; sector keys are T-Invest sectors; issuer keys are MOEX `EMITTER_ID`s, falling back
to the ticker. Issuer labels list the group's tickers. Slices are sorted by value, largest first. Weights are of
the computed total (positions + cash). A non-positive total gives `null`.

- [ ] **Step 1: Write the failing test**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/AllocationTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class AllocationTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun usd(amount: String) = Money.of(amount, CurrencyCode.USD)

    private val sber = InstrumentUid("sber")
    private val sberp = InstrumentUid("sberp")
    private val ofz = InstrumentUid("ofz")
    private val fund = InstrumentUid("fund")

    private fun instrument(uid: InstrumentUid, ticker: String, type: InstrumentType, sector: String?, currency: CurrencyCode) =
        Instrument(
            uid = uid, figi = "FIGI-$ticker", ticker = ticker, classCode = "TQBR", isin = null, type = type, name = ticker,
            sector = sector, lot = 1, currency = currency,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null,
            flags = emptySet(), emitterId = null, updatedAt = Instant.parse("2026-10-30T10:00:00Z"),
        )

    private val instruments = mapOf(
        sber to instrument(sber, "SBER", InstrumentType.SHARE, "financial", CurrencyCode.RUB),
        sberp to instrument(sberp, "SBERP", InstrumentType.SHARE, "financial", CurrencyCode.RUB),
        ofz to instrument(ofz, "SU26233RMFS5", InstrumentType.BOND, "government", CurrencyCode.RUB),
        fund to instrument(fund, "FXUS", InstrumentType.ETF, null, CurrencyCode.USD),
    )

    private val issuers = mapOf(sber to "484", sberp to "484", ofz to "1228")

    private fun position(uid: InstrumentUid, value: Money, accrued: Money? = null) =
        Position(uid, BigDecimal.ONE, value, null, null, accrued, null)

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = LocalDate.parse("2026-10-30"), takenAt = Instant.parse("2026-10-30T16:00:00Z"),
        totalValue = rub("3500"), cash = rub("285"),
        positions = listOf(
            position(sber, rub("1000")),
            position(sberp, rub("500")),
            position(ofz, rub("900"), accrued = rub("15")),
            position(fund, usd("10")),
        ),
    )

    private val usdRate = FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80"), Instant.parse("2026-10-29T21:00:00Z"))

    private fun slice(key: String, label: String, value: String, total: String = "3500") =
        Slice(key, label, rub(value), Ratio.of(rub(value), rub(total)))

    @Test
    fun `groups positions and cash by class, sector, currency and issuer`() {
        val allocation = AllocationCalculator.of(snapshot, instruments, issuers, mapOf(CurrencyCode.USD to usdRate))!!

        allocation.total shouldBe rub("3500")
        allocation.unconverted shouldBe emptyList()
        allocation.byClass shouldContainExactly listOf(
            slice("SHARE", "SHARE", "1500"),
            slice("BOND", "BOND", "915"),
            slice("ETF", "ETF", "800"),
            slice("CASH", "CASH", "285"),
        )
        allocation.bySector shouldContainExactly listOf(
            slice("financial", "financial", "1500"),
            slice("government", "government", "915"),
            slice("UNKNOWN", "UNKNOWN", "800"),
            slice("CASH", "CASH", "285"),
        )
        allocation.byCurrency shouldContainExactly listOf(
            slice("RUB", "RUB", "2700"),
            slice("USD", "USD", "800"),
        )
        allocation.byIssuer shouldContainExactly listOf(
            slice("484", "SBER, SBERP", "1500"),
            slice("1228", "SU26233RMFS5", "915"),
            slice("FXUS", "FXUS", "800"),
            slice("CASH", "CASH", "285"),
        )
    }

    @Test
    fun `a position without an FX rate is left out and listed`() {
        val allocation = AllocationCalculator.of(snapshot, instruments, issuers, emptyMap())!!

        allocation.total shouldBe rub("2700")
        allocation.unconverted shouldBe listOf(fund)
        allocation.byClass.map { it.key } shouldContainExactly listOf("SHARE", "BOND", "CASH")
    }

    @Test
    fun `an unknown instrument keeps its uid as issuer and an empty portfolio has no allocation`() {
        val unknown = InstrumentUid("unknown-uid")
        val allocation = AllocationCalculator.of(
            snapshot.copy(positions = listOf(position(unknown, rub("100"))), cash = rub("0")), emptyMap(), emptyMap(), emptyMap(),
        )!!

        allocation.byClass shouldContainExactly listOf(Slice("UNKNOWN", "UNKNOWN", rub("100"), Ratio.ofPercent("100")))
        allocation.byIssuer shouldContainExactly listOf(Slice("unknown-uid", "unknown-uid", rub("100"), Ratio.ofPercent("100")))
        AllocationCalculator.of(snapshot.copy(positions = emptyList(), cash = rub("0")), emptyMap(), emptyMap(), emptyMap()) shouldBe null
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.portfolio.AllocationTest'`
Expected: FAIL — compilation errors (`AllocationCalculator`, `Slice` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/Allocation.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** One group of an allocation; [label] is display text (the tickers of an issuer group, otherwise the key). */
data class Slice(val key: String, val label: String, val value: Money, val weight: Ratio)

/** Allocation in [total]'s currency; positions without an FX rate are left out and listed in [unconverted]. */
data class Allocation(
    val total: Money,
    val byClass: List<Slice>,
    val bySector: List<Slice>,
    val byCurrency: List<Slice>,
    val byIssuer: List<Slice>,
    val unconverted: List<InstrumentUid>,
)

/** Spec §7.4 allocation by asset class, sector, currency and issuer. */
object AllocationCalculator {
    const val CASH = "CASH"
    const val UNKNOWN = "UNKNOWN"

    private class Item(val uid: InstrumentUid, val instrument: Instrument?, val currency: CurrencyCode, val value: Money)

    /**
     * [issuers] maps instruments to issuer groups (MOEX EMITTER_ID); [fx] converts position currencies to the
     * snapshot's base currency. Null when positions plus cash are not positive.
     */
    fun of(
        snapshot: PortfolioSnapshot,
        instruments: Map<InstrumentUid, Instrument>,
        issuers: Map<InstrumentUid, String>,
        fx: Map<CurrencyCode, FxRate>,
    ): Allocation? {
        val base = snapshot.totalValue.currency
        val unconverted = mutableListOf<InstrumentUid>()
        val items = snapshot.positions.mapNotNull { position ->
            val value = position.accruedInterest?.let { position.marketValue + it } ?: position.marketValue
            val converted = toBase(value, base, fx)
            if (converted == null) unconverted += position.instrumentUid
            converted?.let { Item(position.instrumentUid, instruments[position.instrumentUid], value.currency, it) }
        }
        val cash = toBase(snapshot.cash, base, fx) ?: Money.zero(base)
        val total = items.map { it.value }.sum(base) + cash
        if (total.amount.signum() <= 0) return null

        fun slices(cashKey: String, keyOf: (Item) -> String, labelOf: (List<Item>) -> String? = { null }): List<Slice> {
            val groups = items.groupBy(keyOf).mapValues { (_, group) -> group.map { it.value }.sum(base) to labelOf(group) }
                .toMutableMap()
            if (!cash.isZero()) {
                val (value, label) = groups[cashKey] ?: (Money.zero(base) to null)
                groups[cashKey] = (value + cash) to label
            }
            return groups.map { (key, entry) -> Slice(key, entry.second ?: key, entry.first, Ratio.of(entry.first, total)) }
                .sortedByDescending { it.value.amount }
        }

        return Allocation(
            total = total,
            byClass = slices(CASH, { it.instrument?.type?.name ?: UNKNOWN }),
            bySector = slices(CASH, { it.instrument?.sector ?: UNKNOWN }),
            byCurrency = slices(snapshot.cash.currency.code, { it.currency.code }),
            byIssuer = slices(
                CASH,
                { issuers[it.uid] ?: it.instrument?.ticker ?: it.uid.value },
                { group -> group.map { it.instrument?.ticker ?: it.uid.value }.distinct().sorted().joinToString(", ") },
            ),
            unconverted = unconverted,
        )
    }

    private fun toBase(money: Money, base: CurrencyCode, fx: Map<CurrencyCode, FxRate>): Money? =
        if (money.currency == base) money else fx[money.currency]?.takeIf { it.to == base }?.convert(money)
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/Allocation.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/AllocationTest.kt
git commit -m "Add portfolio allocation by class, sector, currency and issuer"
```

---
### Task 7: Operation ledger, XIRR flows and realized P&L

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedger.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnl.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedgerTest.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnlTest.kt`

**Interfaces:**
- Consumes: `Operation`, `OperationType`, `OperationState`, `Money`, `sum`, `moscowDate()` (domain); `DatedAmount`
  (Task 3).
- Produces (package `ru.enzolu.invest.analytics.portfolio`):
  - `data class CashFlowSummary(val deposits: Money, val withdrawals: Money, val coupons: Money, val dividends: Money, val principalRepaid: Money, val fees: Money, val taxes: Money, val other: Money, val otherCurrencyCount: Int)`
  - `object OperationLedger { fun summarize(operations: List<Operation>, currency: CurrencyCode, from: Instant? = null): CashFlowSummary; fun externalFlowsByDate(operations: List<Operation>, currency: CurrencyCode): Map<LocalDate, BigDecimal>; fun xirrFlows(operations: List<Operation>, finalValue: Money, finalDate: LocalDate): List<DatedAmount> }`
  - `data class RealizedPnl(val instrumentUid: InstrumentUid, val result: Money)`
  - `data class RealizedReport(val total: Money, val byInstrument: List<RealizedPnl>, val unmatched: List<InstrumentUid>)`
  - `object RealizedPnlCalculator { fun of(operations: List<Operation>, uids: Set<InstrumentUid>, currency: CurrencyCode): RealizedReport }`

Rules: only `EXECUTED` operations count (carryover: canceled buys carry a positive payment). Amounts keep their
recorded sign (outflows negative). `INPUT`/`OUTPUT` are external flows; `AMORTIZATION` and `REPAYMENT` are principal
repaid; `BROKER_FEE` are fees; `TAX` (including corrections) are taxes; `OTHER` (margin fees, variation margin,
`INP_MULTI` and other unmapped types) is reported as one total. Trades (`BUY`, `SELL`) are not summarized.
Realized P&L: FIFO per instrument on trade payments, gross of commissions (spec deviation 6).

- [ ] **Step 1: Write the failing tests**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedgerTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.returns.DatedAmount
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

class OperationLedgerTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private var nextId = 0

    private fun op(
        type: OperationType,
        amount: Money,
        ts: String = "2026-03-01T10:00:00Z",
        state: OperationState = OperationState.EXECUTED,
        rawType: String = "OPERATION_TYPE_$type",
    ) = Operation("op-${nextId++}", 1, null, Instant.parse(ts), type, rawType, state, null, null, null, amount)

    private val operations = listOf(
        op(OperationType.INPUT, rub("1000"), ts = "2025-01-01T10:00:00Z"),
        op(OperationType.OUTPUT, rub("-200"), ts = "2025-07-01T22:00:00Z"),
        op(OperationType.COUPON, rub("30")),
        op(OperationType.DIVIDEND, rub("50")),
        op(OperationType.AMORTIZATION, rub("171.22")),
        op(OperationType.REPAYMENT, rub("3000")),
        op(OperationType.BROKER_FEE, rub("-5")),
        op(OperationType.TAX, rub("-7")),
        op(OperationType.TAX, rub("2"), rawType = "OPERATION_TYPE_TAX_CORRECTION"),
        op(OperationType.OTHER, rub("-10"), rawType = "OPERATION_TYPE_MARGIN_FEE"),
        op(OperationType.BUY, rub("-500")),
        op(OperationType.INPUT, rub("999"), state = OperationState.CANCELED),
        op(OperationType.INPUT, rub("888"), state = OperationState.PROGRESS),
        op(OperationType.DIVIDEND, Money.of("1", CurrencyCode.USD)),
    )

    @Test
    fun `summarizes executed operations by kind`() {
        OperationLedger.summarize(operations, CurrencyCode.RUB) shouldBe CashFlowSummary(
            deposits = rub("1000"), withdrawals = rub("-200"), coupons = rub("30"), dividends = rub("50"),
            principalRepaid = rub("3171.22"), fees = rub("-5"), taxes = rub("-5"), other = rub("-10"),
            otherCurrencyCount = 1,
        )
    }

    @Test
    fun `summary from a date skips earlier operations`() {
        val summary = OperationLedger.summarize(operations, CurrencyCode.RUB, from = Instant.parse("2026-01-01T00:00:00Z"))

        summary.deposits shouldBe rub("0")
        summary.withdrawals shouldBe rub("0")
        summary.coupons shouldBe rub("30")
    }

    @Test
    fun `external flows are grouped by Moscow date`() {
        OperationLedger.externalFlowsByDate(operations, CurrencyCode.RUB) shouldBe mapOf(
            LocalDate.parse("2025-01-01") to BigDecimal("1000.000000000"),
            LocalDate.parse("2025-07-02") to BigDecimal("-200.000000000"),
        )
    }

    @Test
    fun `XIRR flows take the investor's side and end with the final value`() {
        OperationLedger.xirrFlows(operations, rub("1000"), LocalDate.parse("2026-01-01")) shouldContainExactly listOf(
            DatedAmount(LocalDate.parse("2025-01-01"), BigDecimal("-1000.000000000")),
            DatedAmount(LocalDate.parse("2025-07-02"), BigDecimal("200.000000000")),
            DatedAmount(LocalDate.parse("2026-01-01"), BigDecimal("1000.000000000")),
        )
    }
}
```

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnlTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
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

class RealizedPnlTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val sber = InstrumentUid("sber")
    private val gazp = InstrumentUid("gazp")
    private val held = InstrumentUid("held")
    private val bond = InstrumentUid("bond")

    private var nextId = 0

    private fun trade(
        uid: InstrumentUid,
        type: OperationType,
        quantity: String,
        amount: String,
        day: Int,
        state: OperationState = OperationState.EXECUTED,
    ) = Operation(
        "op-${nextId++}", 1, null, Instant.parse("2026-03-01T10:00:00Z").plusSeconds(day * 86_400L), type,
        "OPERATION_TYPE_$type", state, uid, BigDecimal(quantity), null, rub(amount),
    )

    @Test
    fun `FIFO realized result per instrument`() {
        val operations = listOf(
            trade(sber, OperationType.SELL, "15", "1950", day = 3),
            trade(sber, OperationType.BUY, "10", "-1000", day = 1),
            trade(sber, OperationType.BUY, "10", "-1200", day = 2),
            trade(sber, OperationType.SELL, "5", "999", day = 4, state = OperationState.CANCELED),
            trade(gazp, OperationType.SELL, "5", "500", day = 1),
            trade(held, OperationType.BUY, "1", "-100", day = 1),
            trade(bond, OperationType.SELL, "1", "1000", day = 1),
        )

        val report = RealizedPnlCalculator.of(operations, setOf(sber, gazp, held), CurrencyCode.RUB)

        // 1950 − (10 × 100 + 5 × 120)
        report.byInstrument shouldContainExactly listOf(RealizedPnl(sber, rub("350")))
        report.total shouldBe rub("350")
        report.unmatched shouldContainExactly listOf(gazp)
    }

    @Test
    fun `no trades give a zero total`() {
        RealizedPnlCalculator.of(emptyList(), setOf(sber), CurrencyCode.RUB) shouldBe
            RealizedReport(rub("0"), emptyList(), emptyList())
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.portfolio.*'`
Expected: FAIL — compilation errors (`OperationLedger`, `RealizedPnlCalculator` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedger.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.returns.DatedAmount
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.time.moscowDate

/** Totals of EXECUTED operations in one currency; amounts keep their recorded sign (outflows negative). */
data class CashFlowSummary(
    val deposits: Money,
    val withdrawals: Money,
    val coupons: Money,
    val dividends: Money,
    /** Amortizations and full repayments of bonds. */
    val principalRepaid: Money,
    val fees: Money,
    val taxes: Money,
    /** Operation types mapped to OTHER (margin fees, variation margin and similar). */
    val other: Money,
    /** EXECUTED operations in other currencies, not included in the totals. */
    val otherCurrencyCount: Int,
)

/** Income, costs and external flows from the operation history (spec §7.4). EXECUTED operations only. */
object OperationLedger {
    private val EXTERNAL = setOf(OperationType.INPUT, OperationType.OUTPUT)
    private val TRADES = setOf(OperationType.BUY, OperationType.SELL)

    fun summarize(operations: List<Operation>, currency: CurrencyCode, from: Instant? = null): CashFlowSummary {
        val executed = operations.filter { it.state == OperationState.EXECUTED && (from == null || it.ts >= from) }
        val (same, foreign) = executed.partition { it.amount.currency == currency }
        fun total(vararg types: OperationType) = same.filter { it.type in types }.map { it.amount }.sum(currency)
        return CashFlowSummary(
            deposits = total(OperationType.INPUT),
            withdrawals = total(OperationType.OUTPUT),
            coupons = total(OperationType.COUPON),
            dividends = total(OperationType.DIVIDEND),
            principalRepaid = total(OperationType.AMORTIZATION, OperationType.REPAYMENT),
            fees = total(OperationType.BROKER_FEE),
            taxes = total(OperationType.TAX),
            other = total(OperationType.OTHER),
            otherCurrencyCount = foreign.count { it.type !in TRADES },
        )
    }

    /** Deposits (positive) and withdrawals (negative) per Moscow date. */
    fun externalFlowsByDate(operations: List<Operation>, currency: CurrencyCode): Map<LocalDate, BigDecimal> =
        operations
            .filter { it.state == OperationState.EXECUTED && it.type in EXTERNAL && it.amount.currency == currency }
            .groupBy { it.ts.moscowDate() }
            .mapValues { (_, ops) -> ops.fold(BigDecimal.ZERO) { acc, op -> acc + op.amount.amount } }

    /** XIRR flows from the investor's side (deposits negative, withdrawals positive) plus [finalValue] on [finalDate]. */
    fun xirrFlows(operations: List<Operation>, finalValue: Money, finalDate: LocalDate): List<DatedAmount> =
        externalFlowsByDate(operations, finalValue.currency)
            .map { (date, amount) -> DatedAmount(date, amount.negate()) }
            .sortedBy { it.date } + DatedAmount(finalDate, finalValue.amount)
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnl.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.MathContext
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

data class RealizedPnl(val instrumentUid: InstrumentUid, val result: Money)

/** Realized trade results; instruments whose sells exceed known buys (or lack a quantity) are [unmatched]. */
data class RealizedReport(val total: Money, val byInstrument: List<RealizedPnl>, val unmatched: List<InstrumentUid>)

/**
 * FIFO over EXECUTED BUY and SELL of the given instruments. Costs and proceeds are trade payments, so commissions
 * (separate BROKER_FEE operations) are not included. Instruments without a realized sell are omitted.
 */
object RealizedPnlCalculator {

    private class Lot(var quantity: BigDecimal, val unitCost: BigDecimal)

    private class Fifo(val realized: BigDecimal, val sold: Boolean)

    fun of(operations: List<Operation>, uids: Set<InstrumentUid>, currency: CurrencyCode): RealizedReport {
        val trades = operations.filter {
            it.state == OperationState.EXECUTED && (it.type == OperationType.BUY || it.type == OperationType.SELL) &&
                it.instrumentUid in uids && it.amount.currency == currency
        }
        val results = mutableListOf<RealizedPnl>()
        val unmatched = mutableListOf<InstrumentUid>()
        trades.groupBy { it.instrumentUid!! }.forEach { (uid, ops) ->
            val fifo = fifo(ops.sortedBy { it.ts })
            when {
                fifo == null -> unmatched += uid
                fifo.sold -> results += RealizedPnl(uid, Money(fifo.realized, currency))
            }
        }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched)
    }

    /** Null when a sell exceeds the open lots or a trade has no positive quantity. */
    private fun fifo(trades: List<Operation>): Fifo? {
        val lots = ArrayDeque<Lot>()
        var realized = BigDecimal.ZERO
        var sold = false
        for (trade in trades) {
            val quantity = trade.quantity?.takeIf { it.signum() > 0 } ?: return null
            if (trade.type == OperationType.BUY) {
                lots.addLast(Lot(quantity, trade.amount.amount.negate().divide(quantity, MathContext.DECIMAL128)))
                continue
            }
            var remaining = quantity
            var cost = BigDecimal.ZERO
            while (remaining.signum() > 0) {
                val lot = lots.firstOrNull() ?: return null
                val taken = remaining.min(lot.quantity)
                cost += taken * lot.unitCost
                lot.quantity -= taken
                remaining -= taken
                if (lot.quantity.signum() == 0) lots.removeFirst()
            }
            realized += trade.amount.amount - cost
            sold = true
        }
        return Fifo(realized, sold)
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedger.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnl.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/OperationLedgerTest.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RealizedPnlTest.kt
git commit -m "Add operation ledger, XIRR flows and FIFO realized P&L (executed operations only)"
```

---
### Task 8: Upcoming bond events, rate sensitivity, cash opportunity cost

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEvents.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivity.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CashOpportunityCost.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEventsTest.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivityTest.kt`

**Interfaces:**
- Consumes: `BondSchedule`, `Coupon`, `Amortization`, `Offer`, `KeyRate` (Task 1); `BondMetrics`,
  `FixedBondMetrics`, `FloaterMetrics` (Task 4); `Position`, `Money`, `sum` (domain).
- Produces (package `ru.enzolu.invest.analytics.portfolio`):
  - `enum class EventKind { COUPON, AMORTIZATION, MATURITY, OFFER }`
  - `data class BondEvent(val date: LocalDate, val kind: EventKind, val instrumentUid: InstrumentUid, val amount: Money?)`
  - `object UpcomingEvents { fun of(positions: List<Position>, schedules: Map<InstrumentUid, BondSchedule>, today: LocalDate, days: Long = 14): List<BondEvent> }`
  - `data class BondExposure(val instrumentUid: InstrumentUid, val dirtyValue: Money, val metrics: BondMetrics?)`
  - `data class RateSensitivity(val total: Money, val byInstrument: Map<InstrumentUid, Money>, val missing: List<InstrumentUid>)`
  - `object RateSensitivityCalculator { fun of(exposures: List<BondExposure>, currency: CurrencyCode): RateSensitivity }`
  - `data class CashOpportunityCost(val cash: Money, val keyRate: KeyRate, val perYear: Money, val perMonth: Money)` with `companion object { fun of(cash: Money, keyRate: KeyRate): CashOpportunityCost? }`

Rules (spec §7.4): events of held bonds dated in (today, today + 14 days]; amounts are for the whole position, null
when unknown (unset floating coupon, offers). Rate sensitivity for +1 p.p. = −D_mod × dirty value × 0.01; floaters use
their approximate duration; bonds without metrics are listed in `missing`. Cash opportunity cost uses the key rate
as a proxy (labelled as a proxy in output); none for non-positive cash.

- [ ] **Step 1: Write the failing tests**

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEventsTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position

class UpcomingEventsTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun date(text: String) = LocalDate.parse(text)

    private val corp = InstrumentUid("corp")
    private val floater = InstrumentUid("floater")
    private val share = InstrumentUid("share")

    private fun position(uid: InstrumentUid, quantity: String) =
        Position(uid, BigDecimal(quantity), rub("1"), null, null, null, null)

    private fun schedule(secid: String, coupons: List<Coupon>, amortizations: List<Amortization>, offers: List<Offer> = emptyList()) =
        BondSchedule(secid, CurrencyCode.RUB, coupons, amortizations, offers, Instant.parse("2026-10-31T10:00:00Z"))

    @Test
    fun `events of held bonds within fourteen days`() {
        val schedules = mapOf(
            corp to schedule(
                "RU000A10F397",
                coupons = listOf(
                    Coupon(date("2026-11-01"), null, null, BigDecimal("13.15"), null),
                    Coupon(date("2026-11-06"), null, null, BigDecimal("13.59"), null),
                    Coupon(date("2026-12-06"), null, null, BigDecimal("13.15"), null),
                ),
                amortizations = listOf(
                    Amortization(date("2026-11-06"), BigDecimal("225"), maturity = false),
                    Amortization(date("2026-11-14"), BigDecimal("775"), maturity = true),
                    Amortization(date("2026-11-10"), BigDecimal.ZERO, maturity = false),
                ),
            ),
            floater to schedule(
                "RU000A10EF52",
                coupons = listOf(Coupon(date("2026-11-03"), null, null, null, null)),
                amortizations = emptyList(),
                offers = listOf(Offer(date("2026-11-12"), "Оферта", null)),
            ),
        )
        val positions = listOf(position(corp, "10"), position(floater, "3"), position(share, "5"))

        UpcomingEvents.of(positions, schedules, today = date("2026-11-01")) shouldContainExactly listOf(
            BondEvent(date("2026-11-03"), EventKind.COUPON, floater, null),
            BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("135.9")),
            BondEvent(date("2026-11-06"), EventKind.AMORTIZATION, corp, rub("2250")),
            BondEvent(date("2026-11-12"), EventKind.OFFER, floater, null),
            BondEvent(date("2026-11-14"), EventKind.MATURITY, corp, rub("7750")),
        )
    }

    @Test
    fun `cash opportunity cost at the key rate`() {
        val cost = CashOpportunityCost.of(rub("42650.47"), KeyRate(date("2026-10-30"), BigDecimal("14")))!!

        cost.perYear shouldBe rub("5971.0658")
        cost.perMonth shouldBe rub("497.588816667")
        CashOpportunityCost.of(rub("0"), KeyRate(date("2026-10-30"), BigDecimal("14"))) shouldBe null
    }
}
```

`analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivityTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

class RateSensitivityTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val ofz = InstrumentUid("ofz")
    private val floater = InstrumentUid("floater")
    private val unknown = InstrumentUid("unknown")

    @Test
    fun `value change for plus one percentage point`() {
        val fixed = FixedBondMetrics(YieldBasis.MATURITY, LocalDate.parse("2035-07-18"), Ratio.ofPercent("15.8"),
            BigDecimal("6.006429"), BigDecimal("5.184526"))
        val exposures = listOf(
            BondExposure(ofz, rub("10000"), fixed),
            BondExposure(floater, rub("2000"), FloaterMetrics(LocalDate.parse("2026-11-03"), BigDecimal("0.5"))),
            BondExposure(unknown, rub("500"), null),
        )

        val sensitivity = RateSensitivityCalculator.of(exposures, CurrencyCode.RUB)

        sensitivity.byInstrument shouldBe mapOf(ofz to rub("-518.4526"), floater to rub("-10"))
        sensitivity.total shouldBe rub("-528.4526")
        sensitivity.missing shouldBe listOf(unknown)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.portfolio.*'`
Expected: FAIL — compilation errors (`UpcomingEvents`, `RateSensitivityCalculator`, `CashOpportunityCost` unresolved).

- [ ] **Step 3: Write the implementation**

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEvents.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position

enum class EventKind { COUPON, AMORTIZATION, MATURITY, OFFER }

/** A bond event of a held position; [amount] is for the whole position, null when unknown. */
data class BondEvent(val date: LocalDate, val kind: EventKind, val instrumentUid: InstrumentUid, val amount: Money?)

/** Spec §7.4: coupons, amortizations, maturities and offers of held bonds in the coming days. */
object UpcomingEvents {

    fun of(positions: List<Position>, schedules: Map<InstrumentUid, BondSchedule>, today: LocalDate, days: Long = 14): List<BondEvent> {
        val until = today.plusDays(days)
        fun inWindow(date: LocalDate) = date > today && date <= until
        return positions.flatMap { position ->
            val schedule = schedules[position.instrumentUid] ?: return@flatMap emptyList()
            val uid = position.instrumentUid
            fun total(perBond: BigDecimal?) = perBond?.let { Money(it * position.quantity, schedule.faceUnit) }
            val coupons = schedule.coupons.filter { inWindow(it.date) }
                .map { BondEvent(it.date, EventKind.COUPON, uid, total(it.value)) }
            val repayments = schedule.amortizations.filter { inWindow(it.date) && it.value.signum() > 0 }
                .map { BondEvent(it.date, if (it.maturity) EventKind.MATURITY else EventKind.AMORTIZATION, uid, total(it.value)) }
            val offers = schedule.offers.filter { inWindow(it.date) }.map { BondEvent(it.date, EventKind.OFFER, uid, null) }
            coupons + repayments + offers
        }.sortedWith(compareBy({ it.date }, { it.kind }))
    }
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivity.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import ru.enzolu.invest.analytics.bond.BondMetrics
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum

/** A held bond: dirty value of the position (clean + accrued) and its metrics, null when not computable. */
data class BondExposure(val instrumentUid: InstrumentUid, val dirtyValue: Money, val metrics: BondMetrics?)

/** Value change for a +1 p.p. parallel rate move; [missing] bonds have no duration. */
data class RateSensitivity(val total: Money, val byInstrument: Map<InstrumentUid, Money>, val missing: List<InstrumentUid>)

/** Spec §7.4: −D_mod × dirty value × 0.01 per bond; floaters use their approximate duration. */
object RateSensitivityCalculator {
    private val ONE_PP = BigDecimal("0.01")

    fun of(exposures: List<BondExposure>, currency: CurrencyCode): RateSensitivity {
        val (known, missing) = exposures.partition { it.metrics != null && it.dirtyValue.currency == currency }
        val changes = known.associate { it.instrumentUid to -(it.dirtyValue * (duration(it.metrics!!) * ONE_PP)) }
        return RateSensitivity(changes.values.sum(currency), changes, missing.map { it.instrumentUid })
    }

    private fun duration(metrics: BondMetrics): BigDecimal = when (metrics) {
        is FixedBondMetrics -> metrics.modifiedYears
        is FloaterMetrics -> metrics.durationYears
    }
}
```

`analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CashOpportunityCost.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.MathContext
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Money

/** Interest the cash would earn at the key rate (spec §7.4); a proxy, and labelled so in output. */
data class CashOpportunityCost(val cash: Money, val keyRate: KeyRate, val perYear: Money, val perMonth: Money) {
    companion object {
        private val MONTHS = BigDecimal(12)

        /** Null when there is no positive cash. */
        fun of(cash: Money, keyRate: KeyRate): CashOpportunityCost? {
            if (cash.amount.signum() <= 0) return null
            val perYear = cash * keyRate.percent.movePointLeft(2)
            val perMonth = Money(perYear.amount.divide(MONTHS, MathContext.DECIMAL128), cash.currency)
            return CashOpportunityCost(cash, keyRate, perYear, perMonth)
        }
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEvents.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivity.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CashOpportunityCost.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/UpcomingEventsTest.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/RateSensitivityTest.kt
git commit -m "Add upcoming bond events, rate sensitivity and cash opportunity cost"
```

---
### Task 9: Storage — market bars, key rate, CBR FX, G-curve

**Files:**
- Create: `storage/src/main/resources/db/changelog/changes/007-market-bar.sql`
- Create: `storage/src/main/resources/db/changelog/changes/008-key-rate.sql`
- Create: `storage/src/main/resources/db/changelog/changes/009-official-fx-rate.sql`
- Create: `storage/src/main/resources/db/changelog/changes/010-g-curve-point.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcMarketBarRepository.kt`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcMacroRepositories.kt`
- Modify: `.claude/rules/kotlin-spring.md`
- Test: `storage/src/test/kotlin/ru/enzolu/invest/storage/MarketBarRepositoryTest.kt`
- Test: `storage/src/test/kotlin/ru/enzolu/invest/storage/MacroRepositoriesTest.kt`

**Interfaces:**
- Consumes: `DailyBar`, `QuoteUnit`, `KeyRate`, `OfficialFx`, `GCurvePoint`, `canonical()`, `MarketBarRepository`,
  `KeyRateRepository`, `FxRateRepository`, `GCurveRepository` (Task 1).
- Produces: Spring beans `JdbcMarketBarRepository`, `JdbcKeyRateRepository`, `JdbcFxRateRepository`,
  `JdbcGCurveRepository` (package `ru.enzolu.invest.storage.market`) implementing the ports.

Market tables are plain value tables written by upsert and read by range, so the adapters use Spring `JdbcClient`
(autoconfigured by `spring-boot-jdbc`, already on the classpath through the JPA starter) instead of JPA entities
(spec deviation 8). Every read applies `canonical()` to decimals.

- [ ] **Step 1: Write the failing tests**

`storage/src/test/kotlin/ru/enzolu/invest/storage/MarketBarRepositoryTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.port.MarketBarRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class MarketBarRepositoryTest @Autowired constructor(private val repository: MarketBarRepository) {

    private fun date(text: String) = LocalDate.parse(text)

    private fun sber(date: String, close: String) =
        DailyBar("SBER", "TQBR", date(date), BigDecimal(close), QuoteUnit.CURRENCY, BigDecimal("4416114588.63"))

    private val ofz = DailyBar(
        "SU26233RMFS5", "TQOB", date("2026-10-30"), BigDecimal("56.66"), QuoteUnit.PERCENT_OF_NOMINAL,
        BigDecimal("390900837.49"), accruedInterest = BigDecimal("15.54"), yieldPercent = BigDecimal("15.81"), durationDays = 2188,
    )

    private val imoex = DailyBar("IMOEX", "SNDX", date("2026-10-30"), BigDecimal("2509.26"), QuoteUnit.POINTS, null)

    @Test
    fun `saves bars and reads a range oldest first`() {
        repository.saveAll(listOf(sber("2026-10-30", "296.4"), sber("2026-10-28", "298.6"), sber("2026-10-29", "294.45"), ofz, imoex))

        repository.findRange("SBER", "TQBR", date("2026-10-29"), date("2026-10-30")) shouldContainExactly
            listOf(sber("2026-10-29", "294.45"), sber("2026-10-30", "296.4"))
        repository.findRange("SU26233RMFS5", "TQOB", date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(ofz)
        repository.findRange("IMOEX", "SNDX", date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(imoex)
    }

    @Test
    fun `saving a bar again replaces it`() {
        repository.saveAll(listOf(sber("2026-10-30", "296.25")))
        repository.saveAll(listOf(sber("2026-10-30", "296.4")))

        repository.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")) shouldContainExactly
            listOf(sber("2026-10-30", "296.4"))
    }

    @Test
    fun `latest date per series`() {
        repository.saveAll(listOf(sber("2026-10-28", "298.6"), sber("2026-10-30", "296.4"), ofz))

        repository.latestDate("SBER", "TQBR") shouldBe date("2026-10-30")
        repository.latestDate("SBER", "SMAL") shouldBe null
    }
}
```

`storage/src/test/kotlin/ru/enzolu/invest/storage/MacroRepositoriesTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class MacroRepositoriesTest @Autowired constructor(
    private val keyRates: KeyRateRepository,
    private val fxRates: FxRateRepository,
    private val gCurve: GCurveRepository,
) {

    private fun date(text: String) = LocalDate.parse(text)

    @Test
    fun `key rates are upserted by date and read oldest first`() {
        keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14")), KeyRate(date("2026-10-23"), BigDecimal("16.5"))))
        keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14.5"))))

        keyRates.findRange(date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(
            KeyRate(date("2026-10-23"), BigDecimal("16.5")),
            KeyRate(date("2026-10-30"), BigDecimal("14.5")),
        )
        keyRates.latestDate() shouldBe date("2026-10-30")
    }

    @Test
    fun `official FX rates are keyed by date and currency`() {
        val usd = OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761"))
        val cny = OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844"))
        val usdNext = OfficialFx(date("2026-10-31"), CurrencyCode.USD, BigDecimal("80.5573"))
        fxRates.saveAll(listOf(usdNext, usd, cny))

        fxRates.findRange(date("2026-10-30"), date("2026-10-31")) shouldContainExactly listOf(cny, usd, usdNext)
        fxRates.latestDate() shouldBe date("2026-10-31")
    }

    @Test
    fun `G-curve points by date and the newest dates`() {
        val points = listOf(
            GCurvePoint(date("2026-10-30"), BigDecimal("10"), BigDecimal("16.5553")),
            GCurvePoint(date("2026-10-30"), BigDecimal("0.25"), BigDecimal("13.2776")),
            GCurvePoint(date("2026-10-29"), BigDecimal("1"), BigDecimal("14.1")),
        )
        gCurve.saveAll(points)

        gCurve.findOn(date("2026-10-30")) shouldContainExactly listOf(points[1], points[0])
        gCurve.latestDates(2) shouldContainExactly listOf(date("2026-10-30"), date("2026-10-29"))
        gCurve.latestDates(1) shouldContainExactly listOf(date("2026-10-30"))
    }

    @Test
    fun `empty tables have no latest date`() {
        keyRates.latestDate() shouldBe null
        fxRates.latestDate() shouldBe null
        gCurve.latestDates(2) shouldBe emptyList()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :storage:test --tests 'ru.enzolu.invest.storage.MarketBarRepositoryTest' --tests 'ru.enzolu.invest.storage.MacroRepositoriesTest'`
Expected: FAIL — `NoSuchBeanDefinitionException` for `MarketBarRepository` (no adapter yet) or compilation errors.

- [ ] **Step 3: Write the changesets**

`storage/src/main/resources/db/changelog/changes/007-market-bar.sql`:

```sql
--liquibase formatted sql

--changeset invest:007-market-bar
create table market_bar (
    secid            text           not null,
    board            text           not null,
    trading_date     date           not null,
    close            numeric(24, 9) not null check (close > 0),
    unit             text           not null check (unit in ('CURRENCY', 'PERCENT_OF_NOMINAL', 'POINTS')),
    traded_value     numeric(24, 9),
    accrued_interest numeric(24, 9),
    yield_percent    numeric(24, 9),
    duration_days    integer,
    primary key (secid, board, trading_date)
);
--rollback drop table market_bar;
```

`storage/src/main/resources/db/changelog/changes/008-key-rate.sql`:

```sql
--liquibase formatted sql

--changeset invest:008-key-rate
create table key_rate (
    rate_date date           primary key,
    percent   numeric(24, 9) not null check (percent > 0)
);
--rollback drop table key_rate;
```

`storage/src/main/resources/db/changelog/changes/009-official-fx-rate.sql`:

```sql
--liquibase formatted sql

--changeset invest:009-official-fx-rate
create table official_fx_rate (
    rate_date    date           not null,
    currency     text           not null,
    rub_per_unit numeric(24, 9) not null check (rub_per_unit > 0),
    primary key (rate_date, currency)
);
--rollback drop table official_fx_rate;
```

`storage/src/main/resources/db/changelog/changes/010-g-curve-point.sql`:

```sql
--liquibase formatted sql

--changeset invest:010-g-curve-point
create table g_curve_point (
    trading_date  date           not null,
    tenor_years   numeric(24, 9) not null check (tenor_years > 0),
    yield_percent numeric(24, 9) not null,
    primary key (trading_date, tenor_years)
);
--rollback drop table g_curve_point;
```

Append to `storage/src/main/resources/db/changelog/db.changelog-master.yaml` (after the `006` entry):

```yaml
  - include:
      file: db/changelog/changes/007-market-bar.sql
  - include:
      file: db/changelog/changes/008-key-rate.sql
  - include:
      file: db/changelog/changes/009-official-fx-rate.sql
  - include:
      file: db/changelog/changes/010-g-curve-point.sql
```

- [ ] **Step 4: Write the adapters**

`storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcMarketBarRepository.kt`:

```kotlin
package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.LocalDate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.port.MarketBarRepository

@Repository
class JdbcMarketBarRepository(private val jdbc: JdbcClient) : MarketBarRepository {

    @Transactional
    override fun saveAll(bars: List<DailyBar>) {
        bars.forEach { bar ->
            jdbc.sql(
                """
                insert into market_bar
                    (secid, board, trading_date, close, unit, traded_value, accrued_interest, yield_percent, duration_days)
                values (:secid, :board, :date, :close, :unit, :tradedValue, :accrued, :yield, :duration)
                on conflict (secid, board, trading_date) do update set
                    close = excluded.close, unit = excluded.unit, traded_value = excluded.traded_value,
                    accrued_interest = excluded.accrued_interest, yield_percent = excluded.yield_percent,
                    duration_days = excluded.duration_days
                """,
            )
                .param("secid", bar.secid)
                .param("board", bar.board)
                .param("date", bar.date)
                .param("close", bar.close)
                .param("unit", bar.unit.name)
                .param("tradedValue", bar.tradedValue, Types.NUMERIC)
                .param("accrued", bar.accruedInterest, Types.NUMERIC)
                .param("yield", bar.yieldPercent, Types.NUMERIC)
                .param("duration", bar.durationDays, Types.INTEGER)
                .update()
        }
    }

    override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate): List<DailyBar> =
        jdbc.sql(
            """
            select * from market_bar
            where secid = :secid and board = :board and trading_date between :from and :to
            order by trading_date
            """,
        )
            .param("secid", secid)
            .param("board", board)
            .param("from", from)
            .param("to", to)
            .query(BAR)
            .list()

    override fun latestDate(secid: String, board: String): LocalDate? =
        jdbc.sql("select trading_date from market_bar where secid = :secid and board = :board order by trading_date desc limit 1")
            .param("secid", secid)
            .param("board", board)
            .query(RowMapper { rs, _ -> rs.getObject("trading_date", LocalDate::class.java) })
            .list()
            .firstOrNull()

    private companion object {
        val BAR = RowMapper<DailyBar> { rs, _ ->
            DailyBar(
                secid = rs.getString("secid"),
                board = rs.getString("board"),
                date = rs.getObject("trading_date", LocalDate::class.java),
                close = rs.getBigDecimal("close").canonical(),
                unit = QuoteUnit.valueOf(rs.getString("unit")),
                tradedValue = rs.getBigDecimal("traded_value")?.canonical(),
                accruedInterest = rs.getBigDecimal("accrued_interest")?.canonical(),
                yieldPercent = rs.getBigDecimal("yield_percent")?.canonical(),
                durationDays = rs.getObject("duration_days", Int::class.javaObjectType),
            )
        }
    }
}
```

`storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcMacroRepositories.kt`:

```kotlin
package ru.enzolu.invest.storage.market

import java.time.LocalDate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository

private val DATE = RowMapper { rs, _ -> rs.getObject(1, LocalDate::class.java) }

@Repository
class JdbcKeyRateRepository(private val jdbc: JdbcClient) : KeyRateRepository {

    @Transactional
    override fun saveAll(rates: List<KeyRate>) {
        rates.forEach {
            jdbc.sql(
                """
                insert into key_rate (rate_date, percent) values (:date, :percent)
                on conflict (rate_date) do update set percent = excluded.percent
                """,
            ).param("date", it.date).param("percent", it.percent).update()
        }
    }

    override fun findRange(from: LocalDate, to: LocalDate): List<KeyRate> =
        jdbc.sql("select rate_date, percent from key_rate where rate_date between :from and :to order by rate_date")
            .param("from", from)
            .param("to", to)
            .query(RowMapper { rs, _ -> KeyRate(rs.getObject("rate_date", LocalDate::class.java), rs.getBigDecimal("percent").canonical()) })
            .list()

    override fun latestDate(): LocalDate? =
        jdbc.sql("select rate_date from key_rate order by rate_date desc limit 1").query(DATE).list().firstOrNull()
}

@Repository
class JdbcFxRateRepository(private val jdbc: JdbcClient) : FxRateRepository {

    @Transactional
    override fun saveAll(rates: List<OfficialFx>) {
        rates.forEach {
            jdbc.sql(
                """
                insert into official_fx_rate (rate_date, currency, rub_per_unit) values (:date, :currency, :rate)
                on conflict (rate_date, currency) do update set rub_per_unit = excluded.rub_per_unit
                """,
            ).param("date", it.date).param("currency", it.currency.code).param("rate", it.rubPerUnit).update()
        }
    }

    override fun findRange(from: LocalDate, to: LocalDate): List<OfficialFx> =
        jdbc.sql(
            """
            select rate_date, currency, rub_per_unit from official_fx_rate
            where rate_date between :from and :to order by rate_date, currency
            """,
        )
            .param("from", from)
            .param("to", to)
            .query(
                RowMapper { rs, _ ->
                    OfficialFx(
                        rs.getObject("rate_date", LocalDate::class.java),
                        CurrencyCode(rs.getString("currency")),
                        rs.getBigDecimal("rub_per_unit").canonical(),
                    )
                },
            )
            .list()

    override fun latestDate(): LocalDate? =
        jdbc.sql("select rate_date from official_fx_rate order by rate_date desc limit 1").query(DATE).list().firstOrNull()
}

@Repository
class JdbcGCurveRepository(private val jdbc: JdbcClient) : GCurveRepository {

    @Transactional
    override fun saveAll(points: List<GCurvePoint>) {
        points.forEach {
            jdbc.sql(
                """
                insert into g_curve_point (trading_date, tenor_years, yield_percent) values (:date, :tenor, :yield)
                on conflict (trading_date, tenor_years) do update set yield_percent = excluded.yield_percent
                """,
            ).param("date", it.date).param("tenor", it.tenorYears).param("yield", it.yieldPercent).update()
        }
    }

    override fun findOn(date: LocalDate): List<GCurvePoint> =
        jdbc.sql("select trading_date, tenor_years, yield_percent from g_curve_point where trading_date = :date order by tenor_years")
            .param("date", date)
            .query(
                RowMapper { rs, _ ->
                    GCurvePoint(
                        rs.getObject("trading_date", LocalDate::class.java),
                        rs.getBigDecimal("tenor_years").canonical(),
                        rs.getBigDecimal("yield_percent").canonical(),
                    )
                },
            )
            .list()

    override fun latestDates(limit: Int): List<LocalDate> =
        jdbc.sql("select distinct trading_date from g_curve_point order by trading_date desc limit :limit")
            .param("limit", limit)
            .query(DATE)
            .list()
}
```

- [ ] **Step 5: Update the Spring rule**

In `.claude/rules/kotlin-spring.md`, replace the bullet that starts with
`- Repository adapters are named \`Jpa<Port>\`` with:

```markdown
- Repository adapters are named `Jpa<Port>` (JPA entities) or `Jdbc<Port>` (Spring `JdbcClient`, for plain value
  tables such as market data) and implement the port from `ru.enzolu.invest.domain.port`;
  Spring Data interfaces are named `<Entity>JpaRepository` and stay inside `storage`.
- `JdbcClient` adapters pass nullable values with an explicit SQL type (`param(name, value, Types.NUMERIC)`), pass
  `Instant` as `OffsetDateTime` in UTC, read decimals with `canonical()`, and wrap multi-row writes in `@Transactional`.
```

- [ ] **Step 6: Run tests to verify they pass**

Run: `./gradlew :storage:test`
Expected: PASS (new and existing storage tests). If the context fails with "No qualifying bean of type JdbcClient",
add `implementation("org.springframework.boot:spring-boot-starter-jdbc")` to `storage/build.gradle.kts` and rerun.

- [ ] **Step 7: Commit**

```bash
git add storage/src/main/resources/db/changelog storage/src/main/kotlin/ru/enzolu/invest/storage/market storage/src/test/kotlin/ru/enzolu/invest/storage/MarketBarRepositoryTest.kt storage/src/test/kotlin/ru/enzolu/invest/storage/MacroRepositoriesTest.kt .claude/rules/kotlin-spring.md
git commit -m "Store market bars, key rate, CBR FX rates and the G-curve"
```

(If Step 6 needed the JDBC starter, add `storage/build.gradle.kts` to the `git add`.)

---
### Task 10: Storage — security info and bond schedules

**Files:**
- Create: `storage/src/main/resources/db/changelog/changes/011-security-info.sql`
- Create: `storage/src/main/resources/db/changelog/changes/012-bond-schedule.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/json/BondScheduleJson.kt`
- Create: `storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcReferenceRepositories.kt`
- Test: `storage/src/test/kotlin/ru/enzolu/invest/storage/ReferenceRepositoriesTest.kt`

**Interfaces:**
- Consumes: `SecurityInfo`, `BondSchedule`, `Coupon`, `Amortization`, `Offer`, `canonical()`,
  `SecurityInfoRepository`, `BondScheduleRepository` (Task 1); `storageJson` (existing, `storage/json/JsonDtos.kt`).
- Produces: Spring beans `JdbcSecurityInfoRepository`, `JdbcBondScheduleRepository`.

- [ ] **Step 1: Write the failing test**

`storage/src/test/kotlin/ru/enzolu/invest/storage/ReferenceRepositoriesTest.kt`:

```kotlin
package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ReferenceRepositoriesTest @Autowired constructor(
    private val infos: SecurityInfoRepository,
    private val schedules: BondScheduleRepository,
) {

    private fun date(text: String) = LocalDate.parse(text)

    private val fetchedAt = Instant.parse("2026-11-01T10:15:30Z")

    private val ofzInfo = SecurityInfo(
        secid = "SU26233RMFS5",
        emitterId = "1228",
        bondType = "Облигация с фиксированным (известным) купоном",
        bondSubtype = "До погашения",
        hasDefault = false,
        hasTechnicalDefault = false,
        fetchedAt = fetchedAt,
    )

    private val sberInfo = SecurityInfo("SBER", "484", null, null, false, false, fetchedAt)

    private val schedule = BondSchedule(
        secid = "RU000A10F397",
        faceUnit = CurrencyCode.RUB,
        coupons = listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-07"), BigDecimal("13.59"), BigDecimal("16.5")),
            Coupon(date("2027-01-05"), null, null, null, BigDecimal("16")),
        ),
        amortizations = listOf(
            Amortization(date("2027-07-06"), BigDecimal("225"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("0"), maturity = true),
        ),
        offers = listOf(Offer(date("2028-06-06"), "Оферта по усмотрению эмитента", null)),
        fetchedAt = fetchedAt,
    )

    @Test
    fun `security info is upserted by secid`() {
        infos.upsert(ofzInfo.copy(emitterId = "1"))
        infos.upsert(ofzInfo)
        infos.upsert(sberInfo)

        infos.findBySecids(listOf("SU26233RMFS5", "SBER", "GAZP")) shouldContainExactlyInAnyOrder listOf(ofzInfo, sberInfo)
        infos.findBySecids(emptyList()) shouldBe emptyList()
    }

    @Test
    fun `bond schedule round-trips through jsonb and is replaced on upsert`() {
        schedules.upsert(schedule.copy(coupons = emptyList()))
        schedules.upsert(schedule)

        schedules.findBySecids(listOf("RU000A10F397", "SU26233RMFS5")) shouldBe listOf(schedule)
        schedules.findBySecids(emptyList()) shouldBe emptyList()
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :storage:test --tests 'ru.enzolu.invest.storage.ReferenceRepositoriesTest'`
Expected: FAIL — `NoSuchBeanDefinitionException` for `SecurityInfoRepository`.

- [ ] **Step 3: Write the changesets**

`storage/src/main/resources/db/changelog/changes/011-security-info.sql`:

```sql
--liquibase formatted sql

--changeset invest:011-security-info
create table security_info (
    secid                 text        primary key,
    emitter_id            text,
    bond_type             text,
    bond_subtype          text,
    has_default           boolean     not null,
    has_technical_default boolean     not null,
    fetched_at            timestamptz not null
);
--rollback drop table security_info;
```

`storage/src/main/resources/db/changelog/changes/012-bond-schedule.sql`:

```sql
--liquibase formatted sql

--changeset invest:012-bond-schedule
create table bond_schedule (
    secid      text        primary key,
    face_unit  text        not null,
    schedule   jsonb       not null,
    fetched_at timestamptz not null
);
--rollback drop table bond_schedule;
```

Append to `storage/src/main/resources/db/changelog/db.changelog-master.yaml`:

```yaml
  - include:
      file: db/changelog/changes/011-security-info.sql
  - include:
      file: db/changelog/changes/012-bond-schedule.sql
```

- [ ] **Step 4: Write the JSON mapping**

`storage/src/main/kotlin/ru/enzolu/invest/storage/json/BondScheduleJson.kt`:

```kotlin
package ru.enzolu.invest.storage.json

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.Serializable
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.canonical

/** jsonb body of `bond_schedule.schedule`; secid, face unit and fetch time are columns. Dates are ISO strings. */
@Serializable
internal data class BondScheduleJson(
    val coupons: List<CouponJson>,
    val amortizations: List<AmortizationJson>,
    val offers: List<OfferJson>,
)

@Serializable
internal data class CouponJson(
    val date: String,
    val recordDate: String? = null,
    val startDate: String? = null,
    val value: String? = null,
    val ratePercent: String? = null,
)

@Serializable
internal data class AmortizationJson(val date: String, val value: String, val maturity: Boolean)

@Serializable
internal data class OfferJson(val date: String, val type: String? = null, val pricePercent: String? = null)

internal fun Coupon.toJson() = CouponJson(
    date.toString(), recordDate?.toString(), startDate?.toString(), value?.toPlainString(), ratePercent?.toPlainString(),
)

internal fun CouponJson.toDomain() = Coupon(
    LocalDate.parse(date),
    recordDate?.let(LocalDate::parse),
    startDate?.let(LocalDate::parse),
    value?.let { BigDecimal(it).canonical() },
    ratePercent?.let { BigDecimal(it).canonical() },
)

internal fun Amortization.toJson() = AmortizationJson(date.toString(), value.toPlainString(), maturity)

internal fun AmortizationJson.toDomain() = Amortization(LocalDate.parse(date), BigDecimal(value).canonical(), maturity)

internal fun Offer.toJson() = OfferJson(date.toString(), type, pricePercent?.toPlainString())

internal fun OfferJson.toDomain() = Offer(LocalDate.parse(date), type, pricePercent?.let { BigDecimal(it).canonical() })
```

- [ ] **Step 5: Write the adapters**

`storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcReferenceRepositories.kt`:

```kotlin
package ru.enzolu.invest.storage.market

import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.storage.json.BondScheduleJson
import ru.enzolu.invest.storage.json.storageJson
import ru.enzolu.invest.storage.json.toDomain
import ru.enzolu.invest.storage.json.toJson

@Repository
class JdbcSecurityInfoRepository(private val jdbc: JdbcClient) : SecurityInfoRepository {

    override fun upsert(info: SecurityInfo) {
        jdbc.sql(
            """
            insert into security_info
                (secid, emitter_id, bond_type, bond_subtype, has_default, has_technical_default, fetched_at)
            values (:secid, :emitterId, :bondType, :bondSubtype, :hasDefault, :hasTechnicalDefault, :fetchedAt)
            on conflict (secid) do update set
                emitter_id = excluded.emitter_id, bond_type = excluded.bond_type, bond_subtype = excluded.bond_subtype,
                has_default = excluded.has_default, has_technical_default = excluded.has_technical_default,
                fetched_at = excluded.fetched_at
            """,
        )
            .param("secid", info.secid)
            .param("emitterId", info.emitterId, java.sql.Types.VARCHAR)
            .param("bondType", info.bondType, java.sql.Types.VARCHAR)
            .param("bondSubtype", info.bondSubtype, java.sql.Types.VARCHAR)
            .param("hasDefault", info.hasDefault)
            .param("hasTechnicalDefault", info.hasTechnicalDefault)
            .param("fetchedAt", OffsetDateTime.ofInstant(info.fetchedAt, ZoneOffset.UTC))
            .update()
    }

    override fun findBySecids(secids: Collection<String>): List<SecurityInfo> {
        if (secids.isEmpty()) return emptyList()
        return jdbc.sql("select * from security_info where secid in (:secids) order by secid")
            .param("secids", secids.toList())
            .query(
                RowMapper { rs, _ ->
                    SecurityInfo(
                        secid = rs.getString("secid"),
                        emitterId = rs.getString("emitter_id"),
                        bondType = rs.getString("bond_type"),
                        bondSubtype = rs.getString("bond_subtype"),
                        hasDefault = rs.getBoolean("has_default"),
                        hasTechnicalDefault = rs.getBoolean("has_technical_default"),
                        fetchedAt = rs.getObject("fetched_at", OffsetDateTime::class.java).toInstant(),
                    )
                },
            )
            .list()
    }
}

@Repository
class JdbcBondScheduleRepository(private val jdbc: JdbcClient) : BondScheduleRepository {

    override fun upsert(schedule: BondSchedule) {
        val body = BondScheduleJson(
            coupons = schedule.coupons.map { it.toJson() },
            amortizations = schedule.amortizations.map { it.toJson() },
            offers = schedule.offers.map { it.toJson() },
        )
        jdbc.sql(
            """
            insert into bond_schedule (secid, face_unit, schedule, fetched_at)
            values (:secid, :faceUnit, cast(:schedule as jsonb), :fetchedAt)
            on conflict (secid) do update set
                face_unit = excluded.face_unit, schedule = excluded.schedule, fetched_at = excluded.fetched_at
            """,
        )
            .param("secid", schedule.secid)
            .param("faceUnit", schedule.faceUnit.code)
            .param("schedule", storageJson.encodeToString(BondScheduleJson.serializer(), body))
            .param("fetchedAt", OffsetDateTime.ofInstant(schedule.fetchedAt, ZoneOffset.UTC))
            .update()
    }

    override fun findBySecids(secids: Collection<String>): List<BondSchedule> {
        if (secids.isEmpty()) return emptyList()
        return jdbc.sql("select secid, face_unit, schedule::text as schedule, fetched_at from bond_schedule where secid in (:secids) order by secid")
            .param("secids", secids.toList())
            .query(
                RowMapper { rs, _ ->
                    val body = storageJson.decodeFromString(BondScheduleJson.serializer(), rs.getString("schedule"))
                    BondSchedule(
                        secid = rs.getString("secid"),
                        faceUnit = CurrencyCode(rs.getString("face_unit")),
                        coupons = body.coupons.map { it.toDomain() },
                        amortizations = body.amortizations.map { it.toDomain() },
                        offers = body.offers.map { it.toDomain() },
                        fetchedAt = rs.getObject("fetched_at", OffsetDateTime::class.java).toInstant(),
                    )
                },
            )
            .list()
    }
}
```

`Instant` values with nanoseconds lose precision in `timestamptz` (microseconds); callers pass `Instant`s from
`Clock`, which on macOS and Linux can carry nanoseconds. `MoexIssClient` (Task 11) truncates `fetchedAt` to seconds.

- [ ] **Step 6: Run tests to verify they pass**

Run: `./gradlew :storage:test`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add storage/src/main/resources/db/changelog storage/src/main/kotlin/ru/enzolu/invest/storage/json/BondScheduleJson.kt storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcReferenceRepositories.kt storage/src/test/kotlin/ru/enzolu/invest/storage/ReferenceRepositoriesTest.kt
git commit -m "Store MOEX security info and bond schedules"
```

---
### Task 11: `market-data` module — MOEX ISS client

**Files:**
- Modify: `settings.gradle.kts`
- Create: `market-data/build.gradle.kts`
- Create: `market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/IssTable.kt`
- Create: `market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClient.kt`
- Test: `market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/IssTableTest.kt`
- Test: `market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClientTest.kt`

**Interfaces:**
- Consumes: `MoexPort`, `MarketDataException`, `MoexMarket`, `QuoteUnit`, `DailyBar`, `GCurvePoint`, `BondSchedule`,
  `Coupon`, `Amortization`, `Offer`, `SecurityInfo`, `canonical()` (Task 1).
- Produces: `class MoexIssClient(builder: RestClient.Builder, baseUrl: String, clock: Clock) : MoexPort`
  (package `ru.enzolu.invest.marketdata.moex`). `internal class IssTable` stays inside the module.

ISS facts the client relies on (verified against `https://iss.moex.com` on 2026-11-01; test bodies below are trimmed
real responses):
- `iss.meta=off` returns blocks `{"<block>": {"columns": [...], "data": [[...], ...]}}`; numbers are JSON numbers
  whose literal text is exact (`16.0000000000`), so decimals are read from the literal, never through `Double`.
- History pages hold 100 rows; block `history.cursor` has columns `INDEX`, `TOTAL`, `PAGESIZE`; the next page is
  `start=INDEX+PAGESIZE` while that is below `TOTAL`.
- Shares, funds and bonds report the main-session close in `LEGALCLOSEPRICE` (null on days without trades); indices
  use `CLOSE`. Bond `ACCINT` is accrued interest per bond, `YIELDCLOSE` percent per year, `DURATION` days.
- `zcyc.json` block `yearyields` has `tradedate`, `tradetime`, `period` (years), `value` (percent); empty on weekends.
- `bondization.json` with `limit=unlimited` returns the full schedule; amortization `data_source` is `maturity` for
  the redemption at maturity and `amortization` otherwise; face unit `SUR` is the legacy code of RUB; future floating
  coupons have `value` null.
- `securities/{secid}.json` block `description` is name/value pairs; an unknown secid returns empty `data`.

- [ ] **Step 1: Create the module**

In `settings.gradle.kts`, add after `include(":broker-tinvest")`:

```kotlin
include(":market-data")
```

`market-data/build.gradle.kts`:

```kotlin
plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":domain"))
    // RestClient.Builder is part of the public constructors (app passes a configured builder). No Spring context.
    api("org.springframework:spring-web")
    implementation(libs.kotlinxSerializationJson)

    testImplementation("org.springframework:spring-test")
}
```

- [ ] **Step 2: Write the failing tests**

`market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/IssTableTest.kt`:

```kotlin
package ru.enzolu.invest.marketdata.moex

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test

class IssTableTest {

    private val body = """
        {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE", "DURATION", "SECID"],
          "data": [["2026-10-30", 56.6600, 390900837.49, 2188, "SU26233RMFS5"], ["0000-00-00", null, 0, null, null]]},
         "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 2, 100]]}}
    """.trimIndent()

    @Test
    fun `reads cells by column name with exact canonical decimals`() {
        val history = IssTable.parse(body).getValue("history")
        val row = history.rows[0]

        history.date(row, "TRADEDATE") shouldBe LocalDate.parse("2026-10-30")
        history.decimal(row, "LEGALCLOSEPRICE") shouldBe BigDecimal("56.66")
        history.decimal(row, "VALUE") shouldBe BigDecimal("390900837.49")
        history.int(row, "DURATION") shouldBe 2188
        history.string(row, "SECID") shouldBe "SU26233RMFS5"
    }

    @Test
    fun `nulls and the zero date read as null`() {
        val history = IssTable.parse(body).getValue("history")
        val row = history.rows[1]

        history.date(row, "TRADEDATE") shouldBe null
        history.decimal(row, "LEGALCLOSEPRICE") shouldBe null
        history.decimal(row, "VALUE") shouldBe BigDecimal.ZERO
        history.int(row, "DURATION") shouldBe null
        history.string(row, "SECID") shouldBe null
    }

    @Test
    fun `cursor block is a table too`() {
        val cursor = IssTable.parse(body).getValue("history.cursor")
        cursor.int(cursor.rows.single(), "TOTAL") shouldBe 2
    }

    @Test
    fun `unknown column is an error`() {
        val history = IssTable.parse(body).getValue("history")
        shouldThrow<IllegalArgumentException> { history.string(history.rows[0], "CLOSE") }.message shouldBe
            "ISS block has no column CLOSE"
    }
}
```

`market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClientTest.kt`:

```kotlin
package ru.enzolu.invest.marketdata.moex

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.MarketDataException

class MoexIssClientTest {
    private val base = "https://iss.test"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val clock = Clock.fixed(Instant.parse("2026-11-01T10:15:30.123456789Z"), ZoneOffset.UTC)
    private val client = MoexIssClient(builder, base, clock)

    @AfterEach
    fun verify() = server.verify()

    private fun date(text: String) = LocalDate.parse(text)

    private fun expect(url: String, body: String) {
        server.expect(requestTo(url))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body))
    }

    private fun historyUrl(market: String, board: String, secid: String, columns: String, start: Int) =
        "$base/iss/history/engines/stock/markets/$market/boards/$board/securities/$secid.json" +
            "?iss.meta=off&iss.only=history,history.cursor&history.columns=$columns" +
            "&from=2026-10-28&till=2026-10-30&start=$start"

    @Test
    fun `index history reads CLOSE in points`() {
        expect(
            historyUrl("index", "SNDX", "IMOEX", "TRADEDATE,CLOSE,VALUE", 0),
            """
            {"history": {"columns": ["TRADEDATE", "CLOSE", "VALUE"], "data": [
              ["2026-10-28", 2522.93, 88502731758.42], ["2026-10-29", 2496.26, 73762327115.14],
              ["2026-10-30", 2509.26, 79437512352]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 3, 100]]}}
            """,
        )

        client.history(MoexMarket.INDEX, "SNDX", "IMOEX", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("IMOEX", "SNDX", date("2026-10-28"), BigDecimal("2522.93"), QuoteUnit.POINTS, BigDecimal("88502731758.42")),
            DailyBar("IMOEX", "SNDX", date("2026-10-29"), BigDecimal("2496.26"), QuoteUnit.POINTS, BigDecimal("73762327115.14")),
            DailyBar("IMOEX", "SNDX", date("2026-10-30"), BigDecimal("2509.26"), QuoteUnit.POINTS, BigDecimal("79437512352")),
        )
    }

    @Test
    fun `bond history carries accrued interest, yield and duration`() {
        expect(
            historyUrl("bonds", "TQOB", "SU26233RMFS5", "TRADEDATE,LEGALCLOSEPRICE,VALUE,ACCINT,YIELDCLOSE,DURATION", 0),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE", "ACCINT", "YIELDCLOSE", "DURATION"], "data": [
              ["2026-10-30", 56.66, 390900837.49, 15.54, 15.81, 2188]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 1, 100]]}}
            """,
        )

        client.history(MoexMarket.BONDS, "TQOB", "SU26233RMFS5", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar(
                "SU26233RMFS5", "TQOB", date("2026-10-30"), BigDecimal("56.66"), QuoteUnit.PERCENT_OF_NOMINAL,
                BigDecimal("390900837.49"), BigDecimal("15.54"), BigDecimal("15.81"), 2188,
            ),
        )
    }

    @Test
    fun `share history follows the cursor and skips days without a close`() {
        val columns = "TRADEDATE,LEGALCLOSEPRICE,VALUE"
        expect(
            historyUrl("shares", "TQBR", "SBER", columns, 0),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": [
              ["2026-10-28", 298.6, 7652910893.95], ["2026-10-29", null, 0]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 3, 2]]}}
            """,
        )
        expect(
            historyUrl("shares", "TQBR", "SBER", columns, 2),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": [
              ["2026-10-30", 296.4, 4416114588.63]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[2, 3, 2]]}}
            """,
        )

        client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("SBER", "TQBR", date("2026-10-28"), BigDecimal("298.6"), QuoteUnit.CURRENCY, BigDecimal("7652910893.95")),
            DailyBar("SBER", "TQBR", date("2026-10-30"), BigDecimal("296.4"), QuoteUnit.CURRENCY, BigDecimal("4416114588.63")),
        )
    }

    @Test
    fun `G-curve reads year yields of the date`() {
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-10-30",
            """
            {"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": [
              ["2026-10-30", "18:54:59", 0.25, 13.2776], ["2026-10-30", "18:54:59", 0.50, 13.5586],
              ["2026-10-30", "18:54:59", 10.00, 16.5553]]}}
            """,
        )

        client.gCurve(date("2026-10-30")) shouldContainExactly listOf(
            GCurvePoint(date("2026-10-30"), BigDecimal("0.25"), BigDecimal("13.2776")),
            GCurvePoint(date("2026-10-30"), BigDecimal("0.5"), BigDecimal("13.5586")),
            GCurvePoint(date("2026-10-30"), BigDecimal("10"), BigDecimal("16.5553")),
        )
    }

    @Test
    fun `G-curve keeps only the latest publication of the day and is empty on weekends`() {
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-10-30",
            """
            {"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": [
              ["2026-10-30", "12:00:00", 1.00, 14.1], ["2026-10-30", "18:54:59", 1.00, 14.0602]]}}
            """,
        )
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-11-01",
            """{"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": []}}""",
        )

        client.gCurve(date("2026-10-30")) shouldContainExactly
            listOf(GCurvePoint(date("2026-10-30"), BigDecimal("1"), BigDecimal("14.0602")))
        client.gCurve(date("2026-11-01")) shouldBe emptyList()
    }

    private fun bondizationUrl(secid: String) =
        "$base/iss/securities/$secid/bondization.json?iss.meta=off&iss.only=coupons,amortizations,offers&limit=unlimited" +
            "&coupons.columns=coupondate,recorddate,startdate,faceunit,value,valueprc" +
            "&amortizations.columns=amortdate,faceunit,value,data_source&offers.columns=offerdate,offertype,price"

    @Test
    fun `bond schedule of an amortizing floater`() {
        expect(
            bondizationUrl("RU000A10F397"),
            """
            {"coupons": {"columns": ["coupondate", "recorddate", "startdate", "faceunit", "value", "valueprc"], "data": [
              ["2026-11-06", "2026-11-05", "2026-10-06", "RUB", 13.59, 16.0000000000],
              ["2030-06-06", "2030-06-05", "2030-05-06", "RUB", null, 16.0000000000]]},
             "amortizations": {"columns": ["amortdate", "faceunit", "value", "data_source"], "data": [
              ["2027-07-06", "RUB", 225, "amortization"], ["2030-06-06", "RUB", 0, "amortization"]]},
             "offers": {"columns": ["offerdate", "offertype", "price"], "data": [
              ["2028-06-06", "Оферта", null]]}}
            """,
        )

        val schedule = client.bondSchedule("RU000A10F397")

        schedule.secid shouldBe "RU000A10F397"
        schedule.faceUnit shouldBe CurrencyCode.RUB
        schedule.coupons shouldContainExactly listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-06"), BigDecimal("13.59"), BigDecimal("16")),
            Coupon(date("2030-06-06"), date("2030-06-05"), date("2030-05-06"), null, BigDecimal("16")),
        )
        schedule.amortizations shouldContainExactly listOf(
            Amortization(date("2027-07-06"), BigDecimal("225"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("0"), maturity = false),
        )
        schedule.offers shouldContainExactly listOf(Offer(date("2028-06-06"), "Оферта", null))
        schedule.fetchedAt shouldBe Instant.parse("2026-11-01T10:15:30Z")
    }

    @Test
    fun `bond schedule maps SUR to RUB and marks the maturity redemption`() {
        expect(
            bondizationUrl("SU26233RMFS5"),
            """
            {"coupons": {"columns": ["coupondate", "recorddate", "startdate", "faceunit", "value", "valueprc"], "data": [
              ["2027-01-27", "2027-01-26", "2026-07-29", "SUR", 30.42, 6.1]]},
             "amortizations": {"columns": ["amortdate", "faceunit", "value", "data_source"], "data": [
              ["2035-07-18", "SUR", 1000, "maturity"]]},
             "offers": {"columns": ["offerdate", "offertype", "price"], "data": []}}
            """,
        )

        val schedule = client.bondSchedule("SU26233RMFS5")

        schedule.faceUnit shouldBe CurrencyCode.RUB
        schedule.amortizations shouldContainExactly listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true))
        schedule.offers shouldBe emptyList()
    }

    private fun descriptionUrl(secid: String) =
        "$base/iss/securities/$secid.json?iss.meta=off&iss.only=description&description.columns=name,value"

    @Test
    fun `security info reads the description pairs`() {
        expect(
            descriptionUrl("SU26233RMFS5"),
            """
            {"description": {"columns": ["name", "value"], "data": [
              ["SECID", "SU26233RMFS5"], ["NAME", "ОФЗ-ПД 26233 18/07/2035"], ["MATDATE", "2035-07-18"],
              ["HASDEFAULT", "0"], ["HASTECHNICALDEFAULT", "1"], ["FACEVALUE", "1000"],
              ["BOND_TYPE", "Облигация с фиксированным (известным) купоном"], ["BOND_SUBTYPE", "До погашения"],
              ["EMITTER_ID", "1228"]]}}
            """,
        )

        val info = client.securityInfo("SU26233RMFS5")!!

        info.secid shouldBe "SU26233RMFS5"
        info.emitterId shouldBe "1228"
        info.bondType shouldBe "Облигация с фиксированным (известным) купоном"
        info.bondSubtype shouldBe "До погашения"
        info.hasDefault shouldBe false
        info.hasTechnicalDefault shouldBe true
        info.fetchedAt shouldBe Instant.parse("2026-11-01T10:15:30Z")
    }

    @Test
    fun `unknown secid has no security info`() {
        expect(descriptionUrl("NOSUCH1"), """{"description": {"columns": ["name", "value"], "data": []}}""")
        client.securityInfo("NOSUCH1") shouldBe null
    }

    @Test
    fun `HTTP and parse failures become MarketDataException`() {
        server.expect(requestTo(historyUrl("shares", "TQBR", "SBER", "TRADEDATE,LEGALCLOSEPRICE,VALUE", 0)))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))
        expect(descriptionUrl("SBER"), "<html>maintenance</html>")

        shouldThrow<MarketDataException> {
            client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30"))
        }.message shouldStartWith "MOEX ISS history of SBER failed: "
        shouldThrow<MarketDataException> { client.securityInfo("SBER") }.message shouldStartWith
            "MOEX ISS description of SBER failed: "
    }
}
```

- [ ] **Step 3: Run tests to verify they fail**

Run: `./gradlew :market-data:test`
Expected: FAIL — compilation errors: `IssTable` and `MoexIssClient` are unresolved.

- [ ] **Step 4: Write the implementation**

`market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/IssTable.kt`:

```kotlin
package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.enzolu.invest.domain.market.canonical

/** One MOEX ISS data block (`columns` + `data` rows) with cells addressed by column name. */
internal class IssTable(private val columns: List<String>, val rows: List<JsonArray>) {

    fun string(row: JsonArray, column: String): String? = cell(row, column)?.content

    /** Exact decimal from the JSON literal, never through `Double`. */
    fun decimal(row: JsonArray, column: String): BigDecimal? = cell(row, column)?.let { BigDecimal(it.content).canonical() }

    /** ISS writes unknown dates as `0000-00-00`; they read as null. */
    fun date(row: JsonArray, column: String): LocalDate? =
        string(row, column)?.takeUnless { it == "0000-00-00" }?.let(LocalDate::parse)

    fun int(row: JsonArray, column: String): Int? = cell(row, column)?.let { BigDecimal(it.content).intValueExact() }

    private fun cell(row: JsonArray, column: String): JsonPrimitive? {
        val index = columns.indexOf(column)
        require(index >= 0) { "ISS block has no column $column" }
        val element = row[index]
        return if (element is JsonNull) null else element.jsonPrimitive
    }

    companion object {
        /** Blocks of an ISS JSON response requested with `iss.meta=off`, by block name. */
        fun parse(body: String): Map<String, IssTable> =
            Json.parseToJsonElement(body).jsonObject.mapValues { (_, block) ->
                val table = block.jsonObject
                IssTable(
                    columns = table.getValue("columns").jsonArray.map { it.jsonPrimitive.content },
                    rows = table.getValue("data").jsonArray.map { it.jsonArray },
                )
            }
    }
}
```

`market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClient.kt`:

```kotlin
package ru.enzolu.invest.marketdata.moex

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort

/**
 * Read-only MOEX ISS client (public data, no credentials). The [builder] must carry a request factory with timeouts;
 * every failure, including an unexpected response shape, is a [MarketDataException].
 */
class MoexIssClient(builder: RestClient.Builder, baseUrl: String, private val clock: Clock) : MoexPort {

    private val rest = builder.baseUrl(baseUrl).build()

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> =
        call("history of $secid") {
            val closeColumn = if (market == MoexMarket.INDEX) "CLOSE" else "LEGALCLOSEPRICE"
            val bondColumns = if (market == MoexMarket.BONDS) ",ACCINT,YIELDCLOSE,DURATION" else ""
            val bars = mutableListOf<DailyBar>()
            var start = 0
            while (true) {
                val blocks = get(
                    "/iss/history/engines/stock/markets/{market}/boards/{board}/securities/{secid}.json" +
                        "?iss.meta=off&iss.only=history,history.cursor&history.columns=TRADEDATE,$closeColumn,VALUE$bondColumns" +
                        "&from={from}&till={till}&start={start}",
                    market.path, board, secid, from, till, start,
                )
                val history = blocks.getValue("history")
                history.rows.forEach { row ->
                    val close = history.decimal(row, closeColumn)
                    if (close != null && close.signum() > 0) {
                        val bond = market == MoexMarket.BONDS
                        bars += DailyBar(
                            secid = secid,
                            board = board,
                            date = history.date(row, "TRADEDATE")!!,
                            close = close,
                            unit = market.unit,
                            tradedValue = history.decimal(row, "VALUE"),
                            accruedInterest = if (bond) history.decimal(row, "ACCINT") else null,
                            yieldPercent = if (bond) history.decimal(row, "YIELDCLOSE") else null,
                            durationDays = if (bond) history.int(row, "DURATION") else null,
                        )
                    }
                }
                val cursor = blocks.getValue("history.cursor")
                val page = cursor.rows.single()
                val next = cursor.int(page, "INDEX")!! + cursor.int(page, "PAGESIZE")!!
                if (next >= cursor.int(page, "TOTAL")!!) break
                start = next
            }
            bars
        }

    override fun gCurve(date: LocalDate): List<GCurvePoint> = call("G-curve on $date") {
        val yields = get("/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date={date}", date).getValue("yearyields")
        val latest = yields.rows.maxOfOrNull { yields.string(it, "tradetime")!! }
        yields.rows
            .filter { yields.string(it, "tradetime") == latest }
            .map { GCurvePoint(yields.date(it, "tradedate")!!, yields.decimal(it, "period")!!, yields.decimal(it, "value")!!) }
    }

    override fun bondSchedule(secid: String): BondSchedule = call("bond schedule of $secid") {
        val blocks = get(
            "/iss/securities/{secid}/bondization.json?iss.meta=off&iss.only=coupons,amortizations,offers&limit=unlimited" +
                "&coupons.columns=coupondate,recorddate,startdate,faceunit,value,valueprc" +
                "&amortizations.columns=amortdate,faceunit,value,data_source&offers.columns=offerdate,offertype,price",
            secid,
        )
        val coupons = blocks.getValue("coupons")
        val amortizations = blocks.getValue("amortizations")
        val offers = blocks.getValue("offers")
        val faceUnit = coupons.rows.firstNotNullOfOrNull { coupons.string(it, "faceunit") }
            ?: amortizations.rows.firstNotNullOfOrNull { amortizations.string(it, "faceunit") }
            ?: throw MarketDataException("MOEX ISS has no bond schedule for $secid")
        BondSchedule(
            secid = secid,
            faceUnit = if (faceUnit == "SUR") CurrencyCode.RUB else CurrencyCode.of(faceUnit),
            coupons = coupons.rows.mapNotNull { row ->
                coupons.date(row, "coupondate")?.let { date ->
                    Coupon(
                        date = date,
                        recordDate = coupons.date(row, "recorddate"),
                        startDate = coupons.date(row, "startdate"),
                        value = coupons.decimal(row, "value"),
                        ratePercent = coupons.decimal(row, "valueprc"),
                    )
                }
            },
            amortizations = amortizations.rows.mapNotNull { row ->
                val date = amortizations.date(row, "amortdate")
                val value = amortizations.decimal(row, "value")
                if (date == null || value == null) {
                    null
                } else {
                    Amortization(date, value, maturity = amortizations.string(row, "data_source") == "maturity")
                }
            },
            offers = offers.rows.mapNotNull { row ->
                offers.date(row, "offerdate")?.let { Offer(it, offers.string(row, "offertype"), offers.decimal(row, "price")) }
            },
            fetchedAt = now(),
        )
    }

    override fun securityInfo(secid: String): SecurityInfo? = call("description of $secid") {
        val description = get(
            "/iss/securities/{secid}.json?iss.meta=off&iss.only=description&description.columns=name,value",
            secid,
        ).getValue("description")
        val fields = description.rows.associate { description.string(it, "name")!! to description.string(it, "value") }
        if (fields.isEmpty()) {
            null
        } else {
            SecurityInfo(
                secid = secid,
                emitterId = fields["EMITTER_ID"],
                bondType = fields["BOND_TYPE"],
                bondSubtype = fields["BOND_SUBTYPE"],
                hasDefault = fields["HASDEFAULT"] == "1",
                hasTechnicalDefault = fields["HASTECHNICALDEFAULT"] == "1",
                fetchedAt = now(),
            )
        }
    }

    private fun get(uri: String, vararg variables: Any): Map<String, IssTable> {
        val body = rest.get().uri(uri, *variables).retrieve().body(String::class.java)
            ?: throw MarketDataException("MOEX ISS returned an empty body")
        return IssTable.parse(body)
    }

    /** `timestamptz` keeps microseconds; whole seconds keep stored and fetched values equal. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.SECONDS)

    private fun <T> call(what: String, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        throw MarketDataException("MOEX ISS $what failed: ${e.message}", e)
    }
}
```

The column list is part of the URI template text (not a variable), so its commas stay unencoded; ISS needs them
literal.

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :market-data:test`
Expected: PASS. If a `requestTo` URL mismatch shows only percent-encoding differences, the template text was changed:
keep the comma-separated lists inside the template string, as above.

- [ ] **Step 6: Commit**

```bash
git add settings.gradle.kts market-data/build.gradle.kts market-data/src
git commit -m "Add the market-data module with a MOEX ISS client"
```

---
### Task 12: `market-data` — CBR client (official FX rates and key rate)

**Files:**
- Create: `market-data/src/main/kotlin/ru/enzolu/invest/marketdata/cbr/CbrClient.kt`
- Test: `market-data/src/test/kotlin/ru/enzolu/invest/marketdata/cbr/CbrClientTest.kt`

**Interfaces:**
- Consumes: `CbrPort`, `MarketDataException`, `OfficialFx`, `KeyRate`, `canonical()` (Task 1); module build from Task 11.
- Produces: `class CbrClient(builder: RestClient.Builder, baseUrl: String) : CbrPort`
  (package `ru.enzolu.invest.marketdata.cbr`).

CBR facts (verified 2026-11-01 against `https://www.cbr.ru`):
- `GET /scripts/XML_daily.asp?date_req=dd/MM/yyyy` returns windows-1251 XML
  `<ValCurs Date="30.10.2026" ...><Valute ID="R01235"><CharCode>USD</CharCode><Nominal>1</Nominal>
  <Value>80,6761</Value><VunitRate>80,6761</VunitRate></Valute>...`; decimals use a comma; `VunitRate` is RUB per
  one unit (KZT: Nominal 100, Value 17,6499, VunitRate 0,176499). On a non-working day the file carries the date of
  the rates in effect (request 01/11/2026 → `Date="31.10.2026"`), which the client keeps.
- Key rate: `POST /DailyInfoWebServ/DailyInfo.asmx`, `Content-Type: text/xml; charset=utf-8`,
  `SOAPAction: "http://web.cbr.ru/KeyRateXML"`, body `<KeyRateXML xmlns="http://web.cbr.ru/"><fromDate>…</fromDate>
  <ToDate>…</ToDate></KeyRateXML>` in a SOAP 1.1 envelope. The answer lists `<KR><DT>2026-10-30T00:00:00+03:00</DT>
  <Rate>14.00</Rate></KR>` per working day, newest first.

XML is parsed with the JDK DOM parser with DOCTYPE declarations disallowed (no external entities). The parser reads
the encoding from the XML declaration, so the client passes raw bytes, never a decoded `String`.

- [ ] **Step 1: Write the failing test**

`market-data/src/test/kotlin/ru/enzolu/invest/marketdata/cbr/CbrClientTest.kt`:

```kotlin
package ru.enzolu.invest.marketdata.cbr

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.math.BigDecimal
import java.nio.charset.Charset
import java.time.LocalDate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.MarketDataException

class CbrClientTest {
    private val base = "https://cbr.test"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = CbrClient(builder, base)

    @AfterEach
    fun verify() = server.verify()

    private fun date(text: String) = LocalDate.parse(text)

    private fun windows1251(xml: String) = withStatus(HttpStatus.OK)
        .contentType(MediaType.parseMediaType("application/xml; charset=windows-1251"))
        .body(xml.toByteArray(Charset.forName("windows-1251")))

    @Test
    fun `daily rates are per unit, decoded from windows-1251 and dated by CBR`() {
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=01/11/2026"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                windows1251(
                    """<?xml version="1.0" encoding="windows-1251"?><ValCurs Date="31.10.2026" name="Foreign Currency Market">""" +
                        """<Valute ID="R01235"><NumCode>840</NumCode><CharCode>USD</CharCode><Nominal>1</Nominal><Name>Доллар США</Name><Value>80,5573</Value><VunitRate>80,5573</VunitRate></Valute>""" +
                        """<Valute ID="R01335"><NumCode>398</NumCode><CharCode>KZT</CharCode><Nominal>100</Nominal><Name>Тенге</Name><Value>17,6499</Value><VunitRate>0,176499</VunitRate></Valute>""" +
                        """<Valute ID="R01820"><NumCode>392</NumCode><CharCode>JPY</CharCode><Nominal>100</Nominal><Name>Иен</Name><Value>52,1234</Value></Valute>""" +
                        """</ValCurs>""",
                ),
            )

        client.fxRates(date("2026-11-01")) shouldContainExactly listOf(
            OfficialFx(date("2026-10-31"), CurrencyCode.USD, BigDecimal("80.5573")),
            OfficialFx(date("2026-10-31"), CurrencyCode("KZT"), BigDecimal("0.176499")),
            OfficialFx(date("2026-10-31"), CurrencyCode("JPY"), BigDecimal("0.521234")),
        )
    }

    private val keyRateRequest =
        """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<soap:Body><KeyRateXML xmlns="http://web.cbr.ru/"><fromDate>2026-10-28</fromDate><ToDate>2026-10-30</ToDate>""" +
            """</KeyRateXML></soap:Body></soap:Envelope>"""

    @Test
    fun `key rates come from the SOAP service oldest first`() {
        server.expect(requestTo("$base/DailyInfoWebServ/DailyInfo.asmx"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("SOAPAction", "\"http://web.cbr.ru/KeyRateXML\""))
            .andExpect(content().contentType("text/xml;charset=UTF-8"))
            .andExpect(content().string(keyRateRequest))
            .andRespond(
                withStatus(HttpStatus.OK).contentType(MediaType.parseMediaType("text/xml; charset=utf-8")).body(
                    """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" """ +
                        """xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema"><soap:Body>""" +
                        """<KeyRateXMLResponse xmlns="http://web.cbr.ru/"><KeyRateXMLResult><KeyRate xmlns="">""" +
                        """<KR><DT>2026-10-30T00:00:00+03:00</DT><Rate>14.00</Rate></KR>""" +
                        """<KR><DT>2026-10-29T00:00:00+03:00</DT><Rate>14.00</Rate></KR>""" +
                        """<KR><DT>2026-10-28T00:00:00+03:00</DT><Rate>16.50</Rate></KR>""" +
                        """</KeyRate></KeyRateXMLResult></KeyRateXMLResponse></soap:Body></soap:Envelope>""",
                ),
            )

        client.keyRates(date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            KeyRate(date("2026-10-28"), BigDecimal("16.5")),
            KeyRate(date("2026-10-29"), BigDecimal("14")),
            KeyRate(date("2026-10-30"), BigDecimal("14")),
        )
    }

    @Test
    fun `failures and DOCTYPE payloads become MarketDataException`() {
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=30/10/2026"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=29/10/2026")).andRespond(
            windows1251(
                """<?xml version="1.0" encoding="windows-1251"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>""" +
                    """<ValCurs Date="29.10.2026">&e;</ValCurs>""",
            ),
        )

        shouldThrow<MarketDataException> { client.fxRates(date("2026-10-30")) }.message shouldStartWith
            "CBR official rates on 2026-10-30 failed: "
        shouldThrow<MarketDataException> { client.fxRates(date("2026-10-29")) }.message shouldStartWith
            "CBR official rates on 2026-10-29 failed: "
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :market-data:test --tests 'ru.enzolu.invest.marketdata.cbr.CbrClientTest'`
Expected: FAIL — compilation error: `CbrClient` is unresolved.

- [ ] **Step 3: Write the implementation**

`market-data/src/main/kotlin/ru/enzolu/invest/marketdata/cbr/CbrClient.kt`:

```kotlin
package ru.enzolu.invest.marketdata.cbr

import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.MathContext
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.w3c.dom.Document
import org.w3c.dom.Element
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MarketDataException

/**
 * Read-only Bank of Russia client (public data, no credentials). The [builder] must carry a request factory with
 * timeouts; every failure is a [MarketDataException].
 */
class CbrClient(builder: RestClient.Builder, baseUrl: String) : CbrPort {

    private val rest = builder.baseUrl(baseUrl).build()

    override fun fxRates(date: LocalDate): List<OfficialFx> = call("official rates on $date") {
        // The date goes into the template text: as a URI variable its slashes would be encoded as %2F.
        val bytes = rest.get().uri("/scripts/XML_daily.asp?date_req=${REQUEST_DATE.format(date)}")
            .retrieve().body(ByteArray::class.java) ?: throw MarketDataException("CBR returned an empty body")
        val root = parse(bytes).documentElement
        val ratesDate = LocalDate.parse(root.getAttribute("Date"), CBR_DATE)
        root.elements("Valute").map { valute ->
            val unitRate = valute.childText("VunitRate")?.let(::decimal)
                ?: decimal(valute.childText("Value")!!).divide(BigDecimal(valute.childText("Nominal")!!), MathContext.DECIMAL128)
            OfficialFx(ratesDate, CurrencyCode(valute.childText("CharCode")!!), unitRate.canonical())
        }
    }

    override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> = call("key rate $from..$till") {
        val request = """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<soap:Body><KeyRateXML xmlns="http://web.cbr.ru/"><fromDate>$from</fromDate><ToDate>$till</ToDate>""" +
            """</KeyRateXML></soap:Body></soap:Envelope>"""
        val bytes = rest.post().uri("/DailyInfoWebServ/DailyInfo.asmx")
            .contentType(MediaType("text", "xml", StandardCharsets.UTF_8))
            .header("SOAPAction", "\"http://web.cbr.ru/KeyRateXML\"")
            .body(request)
            .retrieve().body(ByteArray::class.java) ?: throw MarketDataException("CBR returned an empty body")
        parse(bytes).documentElement.elements("KR")
            .map { KeyRate(OffsetDateTime.parse(it.childText("DT")!!).toLocalDate(), BigDecimal(it.childText("Rate")!!).canonical()) }
            .sortedBy { it.date }
    }

    private fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.childText(tag: String): String? = elements(tag).firstOrNull()?.textContent?.trim()

    private fun decimal(text: String) = BigDecimal(text.replace(',', '.'))

    private fun <T> call(what: String, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        // DOM parsing throws checked SAXException and IOException, so catch Exception, not RuntimeException.
        throw MarketDataException("CBR $what failed: ${e.message}", e)
    }

    private companion object {
        val REQUEST_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        val CBR_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :market-data:test`
Expected: PASS (MOEX and CBR tests).

- [ ] **Step 5: Commit**

```bash
git add market-data/src
git commit -m "Add the CBR client for official FX rates and the key rate"
```

---
### Task 13: `MarketDataSync` — collect market and macro data

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/collect/MarketDataSync.kt`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketFakes.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt`

**Interfaces:**
- Consumes: `MoexPort`, `CbrPort`, `MarketDataException`, `MoexMarket`, `DailyBar`, `GCurvePoint`, `KeyRate`,
  `OfficialFx`, `BondSchedule`, `SecurityInfo`, the six market repository ports (Task 1); `AccountRepository`,
  `PortfolioSnapshotRepository`, `InstrumentRepository`, `Instrument`, `InstrumentType`, `moscowDate()` (domain);
  test fakes `InMemoryAccounts`, `InMemorySnapshots`, `InMemoryInstruments`, `rub`, `SBER`, `sberInstrument` (existing
  `digest/src/test/.../collect/Fakes.kt`).
- Produces (package `ru.enzolu.invest.digest.collect`):
  - `data class MarketStore(val bars: MarketBarRepository, val keyRates: KeyRateRepository, val fxRates: FxRateRepository, val gCurve: GCurveRepository, val securityInfo: SecurityInfoRepository, val bondSchedules: BondScheduleRepository)`
  - `data class MarketSeries(val market: MoexMarket, val board: String, val secid: String)`
  - `data class MarketSyncReport(val savedBars: Int, val warnings: List<String>)`
  - `class MarketDataSync(moex: MoexPort, cbr: CbrPort, store: MarketStore, accounts: AccountRepository, snapshots: PortfolioSnapshotRepository, instruments: InstrumentRepository, clock: Clock)`
    with `fun sync(): MarketSyncReport` and `companion object { val INDICES: List<MarketSeries>; fun seriesOf(instrument: Instrument): MarketSeries? }`
  - Test fakes (public, reused by Task 14): `InMemoryBars`, `InMemoryKeyRates`, `InMemoryFxRates`, `InMemoryGCurve`,
    `InMemorySecurityInfo`, `InMemoryBondSchedules`, `fun inMemoryMarketStore(): MarketStore`.

Rules (spec §8.1, §17; deviations 1, 3, 10):
- Series: the indices (`SNDX`: IMOEX, RGBI, RGBITR, MOEXFN, MOEXOG, MOEXCH, MOEXEU, MOEXMM, MOEXCN; `RTSI`: MCFTR,
  MOEXIT, MOEXRE) plus every instrument of the latest stored snapshots of active accounts whose `classCode` is a MOEX
  board (`MoexMarket.ofBoard`); the MOEX secid is the T-Invest ticker. Instruments outside MOEX (TRUR@ on SPBRU) get
  no series.
- Bars: from the latest stored date (re-fetched, so a corrected close replaces the stored one) or, for a new series,
  from today − 400 days (≥ 250 trading days for the 250-day drawdown), till today (Moscow date).
- Bond schedules (held bonds on bond boards) and security info (every held MOEX instrument; `EMITTER_ID` feeds the
  issuer allocation) are refreshed when missing or fetched more than 7 days ago.
- G-curve: each weekday from the latest stored date (re-fetched) or today − 10 days, never earlier than today − 10.
- CBR official rates: each calendar day from the latest stored date or today − 10 days, never earlier than today − 10.
- Key rate: from the latest stored date or today − 400 days, till today.
- A `MarketDataException` from one request is logged and returned as a warning; the other requests still run.
  Repository failures propagate. Syncs are serialized by a lock (the startup sync and the scheduled job may overlap).

- [ ] **Step 1: Write the test fakes**

`digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketFakes.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository

class InMemoryBars : MarketBarRepository {
    private val rows = mutableMapOf<Triple<String, String, LocalDate>, DailyBar>()

    override fun saveAll(bars: List<DailyBar>) {
        bars.forEach { rows[Triple(it.secid, it.board, it.date)] = it }
    }

    override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate) =
        rows.values.filter { it.secid == secid && it.board == board && it.date in from..to }.sortedBy { it.date }

    override fun latestDate(secid: String, board: String) =
        rows.values.filter { it.secid == secid && it.board == board }.maxOfOrNull { it.date }
}

class InMemoryKeyRates : KeyRateRepository {
    private val rows = sortedMapOf<LocalDate, KeyRate>()

    override fun saveAll(rates: List<KeyRate>) {
        rates.forEach { rows[it.date] = it }
    }

    override fun findRange(from: LocalDate, to: LocalDate) = rows.values.filter { it.date in from..to }

    override fun latestDate(): LocalDate? = rows.keys.lastOrNull()
}

class InMemoryFxRates : FxRateRepository {
    private val rows = mutableMapOf<Pair<LocalDate, String>, OfficialFx>()

    override fun saveAll(rates: List<OfficialFx>) {
        rates.forEach { rows[it.date to it.currency.code] = it }
    }

    override fun findRange(from: LocalDate, to: LocalDate) =
        rows.values.filter { it.date in from..to }.sortedWith(compareBy({ it.date }, { it.currency.code }))

    override fun latestDate() = rows.values.maxOfOrNull { it.date }
}

class InMemoryGCurve : GCurveRepository {
    private val rows = mutableMapOf<Pair<LocalDate, java.math.BigDecimal>, GCurvePoint>()

    override fun saveAll(points: List<GCurvePoint>) {
        points.forEach { rows[it.date to it.tenorYears] = it }
    }

    override fun findOn(date: LocalDate) = rows.values.filter { it.date == date }.sortedBy { it.tenorYears }

    override fun latestDates(limit: Int) = rows.values.map { it.date }.distinct().sortedDescending().take(limit)
}

class InMemorySecurityInfo : SecurityInfoRepository {
    private val rows = mutableMapOf<String, SecurityInfo>()

    override fun upsert(info: SecurityInfo) {
        rows[info.secid] = info
    }

    override fun findBySecids(secids: Collection<String>) = secids.mapNotNull { rows[it] }
}

class InMemoryBondSchedules : BondScheduleRepository {
    private val rows = mutableMapOf<String, BondSchedule>()

    override fun upsert(schedule: BondSchedule) {
        rows[schedule.secid] = schedule
    }

    override fun findBySecids(secids: Collection<String>) = secids.mapNotNull { rows[it] }
}

fun inMemoryMarketStore() = MarketStore(
    InMemoryBars(), InMemoryKeyRates(), InMemoryFxRates(), InMemoryGCurve(), InMemorySecurityInfo(), InMemoryBondSchedules(),
)
```

- [ ] **Step 2: Write the failing test**

`digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

data class HistoryCall(val board: String, val secid: String, val from: LocalDate, val till: LocalDate)

/** Answers one bar on `till` per history request and records every call. */
class FakeMoex : MoexPort {
    val historyCalls = mutableListOf<HistoryCall>()
    val gCurveCalls = mutableListOf<LocalDate>()
    val scheduleCalls = mutableListOf<String>()
    val infoCalls = mutableListOf<String>()
    var failing = setOf<String>()

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
        historyCalls += HistoryCall(board, secid, from, till)
        if (secid in failing) throw MarketDataException("MOEX ISS history of $secid failed: 502 Bad Gateway")
        return listOf(DailyBar(secid, board, till, BigDecimal.ONE, market.unit, null))
    }

    override fun gCurve(date: LocalDate): List<GCurvePoint> {
        gCurveCalls += date
        return listOf(GCurvePoint(date, BigDecimal.ONE, BigDecimal("14")))
    }

    override fun bondSchedule(secid: String): BondSchedule {
        scheduleCalls += secid
        return BondSchedule(secid, CurrencyCode.RUB, emptyList(), emptyList(), emptyList(), Instant.parse("2026-10-30T16:05:00Z"))
    }

    override fun securityInfo(secid: String): SecurityInfo? {
        infoCalls += secid
        return SecurityInfo(secid, "1", null, null, false, false, Instant.parse("2026-10-30T16:05:00Z"))
    }
}

class FakeCbr : CbrPort {
    val fxCalls = mutableListOf<LocalDate>()
    val keyRateCalls = mutableListOf<Pair<LocalDate, LocalDate>>()
    var failKeyRate = false

    override fun fxRates(date: LocalDate): List<OfficialFx> {
        fxCalls += date
        return listOf(OfficialFx(date, CurrencyCode.USD, BigDecimal("80.6761")))
    }

    override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> {
        keyRateCalls += from to till
        if (failKeyRate) throw MarketDataException("CBR key rate failed: timeout")
        return listOf(KeyRate(till, BigDecimal("14")))
    }
}

class MarketDataSyncTest {
    // Friday 2026-10-30 19:05 MSK.
    private var now = Instant.parse("2026-10-30T16:05:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
        override fun instant() = now
    }
    private val moex = FakeMoex()
    private val cbr = FakeCbr()
    private val store = inMemoryMarketStore()
    private val accounts = InMemoryAccounts()
    private val snapshots = InMemorySnapshots()
    private val instruments = InMemoryInstruments()
    private val sync = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock)

    private fun date(text: String) = LocalDate.parse(text)

    private val ofz = InstrumentUid("ofz-uid")
    private val trur = InstrumentUid("trur-uid")

    private fun instrument(uid: InstrumentUid, ticker: String, classCode: String, type: InstrumentType) = Instrument(
        uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = ticker,
        sector = null, lot = 1, currency = CurrencyCode.RUB,
        nominal = if (type == InstrumentType.BOND) Money.of("1000", CurrencyCode.RUB) else null,
        flags = emptySet(), emitterId = null, updatedAt = now,
    )

    private fun hold() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Брокерский счёт", true)).id!!
        instruments.upsert(sberInstrument(now))
        instruments.upsert(instrument(ofz, "SU26233RMFS5", "TQOB", InstrumentType.BOND))
        instruments.upsert(instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF))
        fun position(uid: InstrumentUid) = Position(uid, BigDecimal.ONE, rub("100"), rub("100"), rub("100"), null, null)
        snapshots.save(
            PortfolioSnapshot(
                accountId, date("2026-10-30"), now, rub("400"), rub("100"),
                listOf(position(SBER), position(ofz), position(trur)),
            ),
        )
    }

    @Test
    fun `first sync backfills indices and held MOEX instruments`() {
        hold()

        val report = sync.sync()

        report.warnings shouldBe emptyList()
        report.savedBars shouldBe 14
        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder
            MarketDataSync.INDICES.map { it.secid } + listOf("SBER", "SU26233RMFS5")
        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2025-09-25"), date("2026-10-30"))
        moex.historyCalls shouldContain HistoryCall("RTSI", "MCFTR", date("2025-09-25"), date("2026-10-30"))
        moex.historyCalls.map { it.secid } shouldNotContain "TRUR@"
        moex.scheduleCalls shouldContainExactly listOf("SU26233RMFS5")
        moex.infoCalls shouldContainExactlyInAnyOrder listOf("SBER", "SU26233RMFS5")
        moex.gCurveCalls shouldContainExactly listOf(
            date("2026-10-20"), date("2026-10-21"), date("2026-10-22"), date("2026-10-23"),
            date("2026-10-26"), date("2026-10-27"), date("2026-10-28"), date("2026-10-29"), date("2026-10-30"),
        )
        cbr.fxCalls shouldBe (0L..10L).map { date("2026-10-20").plusDays(it) }
        cbr.keyRateCalls shouldContainExactly listOf(date("2025-09-25") to date("2026-10-30"))
        store.bars.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")).size shouldBe 1
    }

    @Test
    fun `next sync is incremental and keeps fresh reference data`() {
        hold()
        sync.sync()
        moex.historyCalls.clear(); moex.gCurveCalls.clear(); moex.scheduleCalls.clear(); moex.infoCalls.clear()
        cbr.fxCalls.clear(); cbr.keyRateCalls.clear()
        now = Instant.parse("2026-11-02T16:05:00Z") // Monday

        sync.sync()

        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2026-10-30"), date("2026-11-02"))
        moex.gCurveCalls shouldContainExactly listOf(date("2026-10-30"), date("2026-11-02"))
        cbr.fxCalls shouldContainExactly listOf(date("2026-10-30"), date("2026-10-31"), date("2026-11-01"), date("2026-11-02"))
        cbr.keyRateCalls shouldContainExactly listOf(date("2026-10-30") to date("2026-11-02"))
        moex.scheduleCalls shouldBe emptyList()
        moex.infoCalls shouldBe emptyList()
    }

    @Test
    fun `reference data older than seven days is refreshed`() {
        hold()
        sync.sync()
        moex.scheduleCalls.clear(); moex.infoCalls.clear()
        now = Instant.parse("2026-11-06T16:05:01Z")

        sync.sync()

        moex.scheduleCalls shouldContainExactly listOf("SU26233RMFS5")
        moex.infoCalls shouldContainExactlyInAnyOrder listOf("SBER", "SU26233RMFS5")
    }

    @Test
    fun `a failing source becomes a warning and the rest still syncs`() {
        hold()
        moex.failing = setOf("IMOEX")
        cbr.failKeyRate = true

        val report = sync.sync()

        report.warnings shouldContainExactly listOf(
            "MOEX ISS history of IMOEX failed: 502 Bad Gateway",
            "CBR key rate failed: timeout",
        )
        store.bars.latestDate("SBER", "TQBR") shouldBe date("2026-10-30")
        store.fxRates.latestDate() shouldBe date("2026-10-30")
    }

    @Test
    fun `without snapshots only indices and macro data sync`() {
        sync.sync()

        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder MarketDataSync.INDICES.map { it.secid }
        moex.scheduleCalls shouldBe emptyList()
    }

    @Test
    fun `series of an instrument follows its MOEX board`() {
        MarketDataSync.seriesOf(sberInstrument(now)) shouldBe MarketSeries(MoexMarket.SHARES, "TQBR", "SBER")
        MarketDataSync.seriesOf(instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF)) shouldBe null
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.collect.MarketDataSyncTest'`
Expected: FAIL — compilation errors: `MarketStore`, `MarketDataSync`, `MarketSeries` are unresolved.

- [ ] **Step 4: Write the implementation**

`digest/src/main/kotlin/ru/enzolu/invest/digest/collect/MarketDataSync.kt`:

```kotlin
package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.domain.time.moscowDate

/** The market data repositories, grouped because collect and analysis use them together. */
data class MarketStore(
    val bars: MarketBarRepository,
    val keyRates: KeyRateRepository,
    val fxRates: FxRateRepository,
    val gCurve: GCurveRepository,
    val securityInfo: SecurityInfoRepository,
    val bondSchedules: BondScheduleRepository,
)

/** A MOEX series the bot keeps daily bars for. */
data class MarketSeries(val market: MoexMarket, val board: String, val secid: String)

/** Outcome of one sync; every failed request is one warning. */
data class MarketSyncReport(val savedBars: Int, val warnings: List<String>)

/** Spec §8.1 for market and macro data: MOEX ISS history, G-curve, bond reference data; CBR rates. */
class MarketDataSync(
    private val moex: MoexPort,
    private val cbr: CbrPort,
    private val store: MarketStore,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val instruments: InstrumentRepository,
    private val clock: Clock,
) {
    private val lock = ReentrantLock()

    fun sync(): MarketSyncReport = lock.withLock {
        val today = clock.instant().moscowDate()
        val warnings = mutableListOf<String>()
        fun attempt(block: () -> Unit) {
            try {
                block()
            } catch (e: MarketDataException) {
                log.warn("{}", e.message)
                warnings += e.message ?: e.javaClass.simpleName
            }
        }

        val held = heldInstruments()
        val heldSeries = held.associateWith { seriesOf(it) }.filterValues { it != null }.mapValues { it.value!! }
        var savedBars = 0
        (INDICES + heldSeries.values).distinct().forEach { series ->
            attempt { savedBars += syncBars(series, today) }
        }

        val staleBefore = clock.instant().minus(REFERENCE_MAX_AGE)
        val bondSecids = heldSeries.filter { (instrument, series) ->
            instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS
        }.values.map { it.secid }
        val freshSchedules = store.bondSchedules.findBySecids(bondSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (bondSecids - freshSchedules).forEach { secid -> attempt { store.bondSchedules.upsert(moex.bondSchedule(secid)) } }

        val infoSecids = heldSeries.values.map { it.secid }
        val freshInfos = store.securityInfo.findBySecids(infoSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (infoSecids - freshInfos).forEach { secid ->
            attempt {
                val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
                store.securityInfo.upsert(info)
            }
        }

        daysFrom(store.gCurve.latestDates(1).firstOrNull(), today, RECENT_DAYS)
            .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }
            .forEach { day -> attempt { store.gCurve.saveAll(moex.gCurve(day)) } }
        daysFrom(store.fxRates.latestDate(), today, RECENT_DAYS)
            .forEach { day -> attempt { store.fxRates.saveAll(cbr.fxRates(day)) } }
        attempt {
            val from = store.keyRates.latestDate() ?: today.minusDays(BACKFILL_DAYS)
            store.keyRates.saveAll(cbr.keyRates(from, today))
        }

        log.info("Market data synced: {} bars, {} warnings", savedBars, warnings.size)
        MarketSyncReport(savedBars, warnings)
    }

    private fun syncBars(series: MarketSeries, today: LocalDate): Int {
        val from = store.bars.latestDate(series.secid, series.board) ?: today.minusDays(BACKFILL_DAYS)
        val bars = moex.history(series.market, series.board, series.secid, from, today)
        store.bars.saveAll(bars)
        return bars.size
    }

    private fun heldInstruments(): List<Instrument> {
        val uids = accounts.findAllActive()
            .mapNotNull { account -> snapshots.findLatest(account.id!!) }
            .flatMap { snapshot -> snapshot.positions.map { it.instrumentUid } }
            .toSet()
        return instruments.findByUids(uids)
    }

    /** Days from [latest] (re-fetched) or `today − maxDays` till [today], never earlier than `today − maxDays`. */
    private fun daysFrom(latest: LocalDate?, today: LocalDate, maxDays: Long): List<LocalDate> {
        val earliest = today.minusDays(maxDays)
        var day = if (latest == null || latest < earliest) earliest else latest
        val days = mutableListOf<LocalDate>()
        while (day <= today) {
            days += day
            day = day.plusDays(1)
        }
        return days
    }

    companion object {
        private val log = LoggerFactory.getLogger(MarketDataSync::class.java)
        private const val BACKFILL_DAYS = 400L
        private const val RECENT_DAYS = 10L
        private val REFERENCE_MAX_AGE: Duration = Duration.ofDays(7)

        /** Spec §7.1 indices (deviation 3: MOEXTL dropped; MCFTR, MOEXIT and MOEXRE are on board RTSI). */
        val INDICES: List<MarketSeries> =
            listOf("IMOEX", "RGBI", "RGBITR", "MOEXFN", "MOEXOG", "MOEXCH", "MOEXEU", "MOEXMM", "MOEXCN")
                .map { MarketSeries(MoexMarket.INDEX, "SNDX", it) } +
                listOf("MCFTR", "MOEXIT", "MOEXRE").map { MarketSeries(MoexMarket.INDEX, "RTSI", it) }

        /** MOEX series of a held instrument: T-Invest classCode is the MOEX board and the ticker is the secid. */
        fun seriesOf(instrument: Instrument): MarketSeries? =
            MoexMarket.ofBoard(instrument.classCode)?.let { MarketSeries(it, instrument.classCode, instrument.ticker) }
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS (new and existing digest tests).

- [ ] **Step 6: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/collect/MarketDataSync.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketFakes.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt
git commit -m "Collect MOEX and CBR market data for indices and held instruments"
```

---
### Task 14: Portfolio analysis — freshness, positions, bonds, income, returns

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/Freshness.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysis.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/FreshnessTest.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysisTest.kt`

**Interfaces:**
- Consumes: `MarketStore`, `MarketDataSync.INDICES`, `MarketDataSync.seriesOf`, `MarketSeries`, `AccountSync`
  (Task 13, plan 2); `InstrumentStats` (Task 5); `BondMath`, `BondMetrics`, `FixedBondMetrics`, `FloaterMetrics`
  (Task 4); `AllocationCalculator`, `Allocation` (Task 6); `OperationLedger`, `CashFlowSummary`,
  `RealizedPnlCalculator`, `RealizedReport` (Task 7); `UpcomingEvents`, `BondEvent`, `EventKind`, `BondExposure`,
  `RateSensitivityCalculator`, `RateSensitivity`, `CashOpportunityCost` (Task 8); `Xirr`, `Twr`, `DayValue`,
  `TwrResult` (Task 3); `BigMath` (Task 2); `BondSchedule`, `SecurityInfo`, `KeyRate`, `OfficialFx` (Task 1);
  test fakes from Task 13 and plan 2.
- Produces (package `ru.enzolu.invest.digest.analysis`):
  - `enum class Freshness { FRESH, LAGGING, STALE, NO_DATA }`
  - `object MarketCalendar { fun isTradingDay(date: LocalDate): Boolean; fun previousTradingDay(date: LocalDate): LocalDate; fun expectedCloseDate(now: Instant): LocalDate; fun tradingDaysBetween(from: LocalDate, to: LocalDate): Int; fun freshness(lastClose: LocalDate?, now: Instant, bond: Boolean): Freshness }`
  - `data class BondView(val schedule: BondSchedule?, val info: SecurityInfo?, val metrics: BondMetrics?, val moexYieldPercent: BigDecimal?, val yieldMismatch: Pp?)`
  - `data class PositionView(val position: Position, val instrument: Instrument?, val series: MarketSeries?, val stats: InstrumentStats?, val freshness: Freshness, val bond: BondView?)`
  - `data class Returns(val xirr: Ratio?, val twr: TwrResult?, val mcftr: Ratio?)`
  - `data class AccountAnalysis(val sync: AccountSync, val positions: List<PositionView>, val allocation: Allocation?, val fxDate: LocalDate?, val incomeTotal: CashFlowSummary, val incomeYear: CashFlowSummary, val realized: RealizedReport, val returns: Returns, val events: List<BondEvent>, val rateSensitivity: RateSensitivity, val cashCost: CashOpportunityCost?)`
  - `class PortfolioAnalysis(store: MarketStore, operations: OperationRepository, snapshots: PortfolioSnapshotRepository, instruments: InstrumentRepository, clock: Clock)` with `fun analyze(sync: AccountSync): AccountAnalysis`

Rules (spec §6.5, §7.2–§7.4; deviations 1, 2, 5, 6, 7, 10):
- Freshness: the expected close is today's on a weekday from 19:00 MSK, otherwise the previous weekday's. A share,
  fund or index close is `FRESH` only on that date; a bond close up to 5 trading days older is `LAGGING`; older is
  `STALE`; no history (or an instrument outside MOEX) is `NO_DATA`.
- Valuation and settlement date: the snapshot (T-API prices) and its `tradingDate`. Statistics use MOEX closes up to
  that date (400 calendar days).
- Bond metrics: dirty price per bond = T-API `currentPrice` + accrued interest / quantity, in the face currency
  (otherwise none); `BondFlag.FLOATING` selects floater metrics. The MOEX `YIELDCLOSE` of the last bar is a cross-check:
  `yieldMismatch` is set when |our YTM − MOEX yield| > 0.5 p.p.
- Issuer groups: MOEX `EMITTER_ID` from stored security info. FX: the newest CBR rate per currency within 10 days
  before the snapshot date; used only when the snapshot is in RUB (CBR rates are RUB per unit).
- Income: whole stored history and the calendar year (from 1 January 00:00 MSK). Realized P&L: shares and funds
  among all traded instruments, including sold-out ones.
- XIRR since the first stored operation. TWR over stored snapshots of the account (the snapshot being analysed replaces
  a stored one of the same date) with external flows by date; MCFTR change over the TWR window from the closes on or
  before its ends.
- Upcoming events and rate sensitivity cover held bonds; cash opportunity cost uses the newest key rate within 30 days
  (RUB snapshots only).

- [ ] **Step 1: Write the failing tests**

`digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/FreshnessTest.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test

class FreshnessTest {

    private fun date(text: String) = LocalDate.parse(text)

    // 2026-10-30 is a Friday; Moscow is UTC+3.
    private val fridayEvening = Instant.parse("2026-10-30T16:05:00Z")

    @Test
    fun `the close of a weekday is expected from 19-00 MSK`() {
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-30T15:59:00Z")) shouldBe date("2026-10-29")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-30T16:00:00Z")) shouldBe date("2026-10-30")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-31T09:00:00Z")) shouldBe date("2026-10-30")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-11-02T07:00:00Z")) shouldBe date("2026-10-30")
    }

    @Test
    fun `trading days between skip weekends`() {
        MarketCalendar.tradingDaysBetween(date("2026-10-23"), date("2026-10-30")) shouldBe 5
        MarketCalendar.tradingDaysBetween(date("2026-10-30"), date("2026-10-30")) shouldBe 0
        MarketCalendar.previousTradingDay(date("2026-11-02")) shouldBe date("2026-10-30")
    }

    @Test
    fun `shares need the expected close, bonds may lag five trading days`() {
        MarketCalendar.freshness(date("2026-10-30"), fridayEvening, bond = false) shouldBe Freshness.FRESH
        MarketCalendar.freshness(date("2026-10-29"), fridayEvening, bond = false) shouldBe Freshness.STALE
        MarketCalendar.freshness(date("2026-10-26"), fridayEvening, bond = true) shouldBe Freshness.LAGGING
        MarketCalendar.freshness(date("2026-10-23"), fridayEvening, bond = true) shouldBe Freshness.LAGGING
        MarketCalendar.freshness(date("2026-10-22"), fridayEvening, bond = true) shouldBe Freshness.STALE
        MarketCalendar.freshness(null, fridayEvening, bond = true) shouldBe Freshness.NO_DATA
    }
}
```

`digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysisTest.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.math.MathContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.InMemoryInstruments
import ru.enzolu.invest.digest.collect.InMemoryOperations
import ru.enzolu.invest.digest.collect.InMemorySnapshots
import ru.enzolu.invest.digest.collect.SBER
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.digest.collect.rub
import ru.enzolu.invest.digest.collect.sberInstrument
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioAnalysisTest {
    // Friday 2026-10-30 19:05 MSK.
    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val store = inMemoryMarketStore()
    private val operations = InMemoryOperations()
    private val snapshots = InMemorySnapshots()
    private val instruments = InMemoryInstruments()
    private val analysis = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC))

    private fun date(text: String) = LocalDate.parse(text)

    private val ofz = InstrumentUid("ofz-uid")
    private val corp = InstrumentUid("corp-uid")
    private val trur = InstrumentUid("trur-uid")
    private val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true)

    private fun instrument(uid: InstrumentUid, ticker: String, classCode: String, type: InstrumentType, flags: Set<BondFlag> = emptySet()) =
        Instrument(
            uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = ticker,
            sector = if (type == InstrumentType.BOND) "government" else null, lot = 1, currency = CurrencyCode.RUB,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null, flags = flags, emitterId = null, updatedAt = now,
        )

    private val known = mapOf(
        SBER to sberInstrument(now),
        ofz to instrument(ofz, "SU26233RMFS5", "TQOB", InstrumentType.BOND),
        corp to instrument(corp, "RU000A10F397", "TQCB", InstrumentType.BOND, setOf(BondFlag.FLOATING, BondFlag.AMORTIZING)),
        trur to instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF),
    )

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = date("2026-10-30"), takenAt = now,
        totalValue = rub("48307.16"), cash = rub("42650.47"),
        positions = listOf(
            Position(SBER, BigDecimal("10"), rub("2964"), rub("296.4"), rub("280"), null, rub("164")),
            Position(ofz, BigDecimal("1"), rub("567.15"), rub("567.15"), rub("600"), rub("15.54"), rub("-32.85")),
            Position(corp, BigDecimal("2"), rub("2000"), rub("1000"), rub("1000"), rub("10"), rub("0")),
            Position(trur, BigDecimal("10"), rub("100"), rub("10"), rub("10"), null, rub("0")),
        ),
    )

    private val sync = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, 0)

    private val fetchedAt = Instant.parse("2026-10-30T10:00:00Z")

    /** OFZ 26233: 6.1 % semiannual coupons of 30.42 RUB, maturity 2035-07-18 (MOEX ISS bondization). */
    private val ofzSchedule = BondSchedule(
        "SU26233RMFS5", CurrencyCode.RUB,
        listOf(
            "2027-01-27", "2027-07-28", "2028-01-26", "2028-07-26", "2029-01-24", "2029-07-25", "2030-01-23",
            "2030-07-24", "2031-01-22", "2031-07-23", "2032-01-21", "2032-07-21", "2033-01-19", "2033-07-20",
            "2034-01-18", "2034-07-19", "2035-01-17", "2035-07-18",
        ).map { Coupon(date(it), null, null, BigDecimal("30.42"), BigDecimal("6.1")) },
        listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true)),
        emptyList(),
        fetchedAt,
    )

    private val corpSchedule = BondSchedule(
        "RU000A10F397", CurrencyCode.RUB,
        listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-06"), BigDecimal("13.59"), BigDecimal("16")),
            Coupon(date("2026-12-06"), date("2026-12-04"), date("2026-11-06"), null, BigDecimal("16")),
        ),
        listOf(
            Amortization(date("2027-07-06"), BigDecimal("500"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("500"), maturity = true),
        ),
        emptyList(),
        fetchedAt,
    )

    private fun bar(secid: String, board: String, date: String, close: String, unit: QuoteUnit = QuoteUnit.CURRENCY, yieldPercent: String? = null) =
        DailyBar(secid, board, date(date), BigDecimal(close), unit, null, yieldPercent = yieldPercent?.let(::BigDecimal))

    private fun operation(id: String, ts: String, type: OperationType, amount: String, uid: InstrumentUid? = null,
                          quantity: String? = null, state: OperationState = OperationState.EXECUTED) = Operation(
        brokerOpId = id, accountId = 1, parentBrokerOpId = null, ts = Instant.parse(ts), type = type, rawType = type.name,
        state = state, instrumentUid = uid, quantity = quantity?.let(::BigDecimal), price = null, amount = rub(amount),
    )

    private fun given(ofzYield: String = "15.81") {
        known.values.forEach(instruments::upsert)
        store.bars.saveAll(
            listOf(
                bar("SBER", "TQBR", "2026-10-29", "294.45"),
                bar("SBER", "TQBR", "2026-10-30", "296.4"),
                bar("SU26233RMFS5", "TQOB", "2026-10-26", "56.5", QuoteUnit.PERCENT_OF_NOMINAL, ofzYield),
                bar("MCFTR", "RTSI", "2026-10-28", "7283.1", QuoteUnit.POINTS),
                bar("MCFTR", "RTSI", "2026-10-30", "7244.19", QuoteUnit.POINTS),
            ),
        )
        store.securityInfo.upsert(SecurityInfo("SBER", "484", null, null, false, false, fetchedAt))
        store.securityInfo.upsert(SecurityInfo("SU26233RMFS5", "1228", null, null, false, false, fetchedAt))
        store.bondSchedules.upsert(ofzSchedule)
        store.bondSchedules.upsert(corpSchedule)
        store.keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14"))))
        store.fxRates.saveAll(listOf(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761"))))
        snapshots.save(snapshot.copy(tradingDate = date("2026-10-28"), totalValue = rub("45000")))
        snapshots.save(snapshot.copy(tradingDate = date("2026-10-29"), totalValue = rub("46000")))
        snapshots.save(snapshot.copy(totalValue = rub("1"))) // replaced by the analysed snapshot of the same date
        operations.saveAll(
            listOf(
                operation("in-1", "2025-01-10T09:00:00Z", OperationType.INPUT, "50000"),
                operation("out-1", "2025-12-01T09:00:00Z", OperationType.OUTPUT, "-1000"),
                operation("buy-1", "2026-03-02T09:00:00Z", OperationType.BUY, "-4200", SBER, "15"),
                operation("fee-1", "2026-03-02T09:00:00Z", OperationType.BROKER_FEE, "-10"),
                operation("in-2", "2026-05-05T09:00:00Z", OperationType.INPUT, "1000", state = OperationState.CANCELED),
                operation("sell-1", "2026-06-01T09:00:00Z", OperationType.SELL, "1500", SBER, "5"),
                operation("cpn-1", "2026-07-29T09:00:00Z", OperationType.COUPON, "30.42", ofz),
            ),
        )
    }

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String) {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `positions get statistics, freshness and bond metrics`() {
        given()

        val result = analysis.analyze(sync)
        val views = result.positions.associateBy { it.position.instrumentUid }

        views.getValue(SBER).stats!!.lastClose shouldBe BigDecimal("296.4")
        views.getValue(SBER).freshness shouldBe Freshness.FRESH
        views.getValue(SBER).bond shouldBe null

        val ofzView = views.getValue(ofz)
        ofzView.freshness shouldBe Freshness.LAGGING
        val metrics = ofzView.bond!!.metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.ytm.value.shouldBeNear("0.1580462207", "1e-9")
        ofzView.bond!!.moexYieldPercent shouldBe BigDecimal("15.81")
        ofzView.bond!!.yieldMismatch shouldBe null
        ofzView.bond!!.info!!.emitterId shouldBe "1228"

        val corpView = views.getValue(corp)
        corpView.freshness shouldBe Freshness.NO_DATA
        corpView.bond!!.metrics.shouldBeInstanceOf<FloaterMetrics>().nextCoupon shouldBe date("2026-11-06")

        views.getValue(trur).series shouldBe null
        views.getValue(trur).freshness shouldBe Freshness.NO_DATA
    }

    @Test
    fun `allocation, events, rate sensitivity and cash cost`() {
        given()

        val result = analysis.analyze(sync)

        result.allocation!!.byIssuer.map { it.key } shouldContainAll listOf("484", "1228")
        result.fxDate shouldBe date("2026-10-30")
        result.events shouldContainExactly listOf(BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("27.18")))
        result.rateSensitivity.missing shouldBe emptyList()
        result.rateSensitivity.total.isNegative() shouldBe true
        result.cashCost!!.perYear shouldBe rub("5971.0658")
    }

    @Test
    fun `income, realized P&L and returns come from executed operations and stored snapshots`() {
        given()

        val result = analysis.analyze(sync)

        result.incomeTotal.deposits shouldBe rub("50000")
        result.incomeTotal.withdrawals shouldBe rub("-1000")
        result.incomeYear.deposits shouldBe rub("0")
        result.incomeYear.coupons shouldBe rub("30.42")
        result.incomeYear.fees shouldBe rub("-10")
        result.realized.total shouldBe rub("100")

        result.returns.xirr!!.value.shouldBeNear("-0.007789762289", "1e-11")
        val twr = result.returns.twr!!
        twr.from shouldBe date("2026-10-28")
        twr.to shouldBe date("2026-10-30")
        twr.totalReturn.value.shouldBeNear("0.073492444444", "1e-11")
        result.returns.mcftr shouldBe Ratio(BigDecimal("7244.19").divide(BigDecimal("7283.1"), MathContext.DECIMAL128) - BigDecimal.ONE)
    }

    @Test
    fun `a MOEX yield far from ours is flagged and a bond without a schedule has no metrics`() {
        given(ofzYield = "17.5")
        val withoutSchedule = inMemoryMarketStore()

        val flagged = analysis.analyze(sync).positions.single { it.position.instrumentUid == ofz }.bond!!
        flagged.yieldMismatch!!.value.shouldBeNear("-1.6953778", "1e-6")

        val bare = PortfolioAnalysis(withoutSchedule, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC)).analyze(sync)
        bare.positions.single { it.position.instrumentUid == ofz }.bond!!.metrics shouldBe null
        bare.rateSensitivity.missing shouldContainExactly listOf(ofz, corp)
        bare.allocation!!.byIssuer.map { it.key } shouldContainAll listOf("SBER", "SU26233RMFS5")
    }
}
```

Expected values: TWR = 48307.16 / 45000 − 1 = 0.0734924444… (no flows in the window); XIRR of −50 000 on 2025-01-10,
+1 000 on 2025-12-01 and +48 307.16 on 2026-10-30 = −0.0077897622887 (Python bisection, ACT/365); the mismatch is
15.80462207 % − 17.5 % = −1.69537793 p.p.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.analysis.*'`
Expected: FAIL — compilation errors: `MarketCalendar`, `Freshness`, `PortfolioAnalysis` are unresolved.

- [ ] **Step 3: Write the implementation**

`digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/Freshness.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import ru.enzolu.invest.domain.time.MOSCOW

/** Age of the last main-session close against the close expected now (spec §6.5). */
enum class Freshness { FRESH, LAGGING, STALE, NO_DATA }

/** Weekday trading calendar (spec deviation 10): a weekday's main-session close is expected from 19:00 MSK. */
object MarketCalendar {
    private val CLOSE_EXPECTED: LocalTime = LocalTime.of(19, 0)
    private const val BOND_LAG_DAYS = 5

    fun isTradingDay(date: LocalDate): Boolean = date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

    fun previousTradingDay(date: LocalDate): LocalDate {
        var day = date.minusDays(1)
        while (!isTradingDay(day)) day = day.minusDays(1)
        return day
    }

    fun expectedCloseDate(now: Instant): LocalDate {
        val moscow = now.atZone(MOSCOW)
        val today = moscow.toLocalDate()
        return if (isTradingDay(today) && moscow.toLocalTime() >= CLOSE_EXPECTED) today else previousTradingDay(today)
    }

    /** Trading days after [from] up to and including [to]; 0 when [from] is not before [to]. */
    fun tradingDaysBetween(from: LocalDate, to: LocalDate): Int {
        var count = 0
        var day = from.plusDays(1)
        while (day <= to) {
            if (isTradingDay(day)) count++
            day = day.plusDays(1)
        }
        return count
    }

    /** Shares, funds and indices are fresh only with the expected close; bonds may lag up to 5 trading days. */
    fun freshness(lastClose: LocalDate?, now: Instant, bond: Boolean): Freshness {
        if (lastClose == null) return Freshness.NO_DATA
        val lag = tradingDaysBetween(lastClose, expectedCloseDate(now))
        return when {
            lag == 0 -> Freshness.FRESH
            bond && lag <= BOND_LAG_DAYS -> Freshness.LAGGING
            else -> Freshness.STALE
        }
    }
}
```

`digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysis.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.bond.BondMath
import ru.enzolu.invest.analytics.bond.BondMetrics
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.Allocation
import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.BondExposure
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.CashOpportunityCost
import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RateSensitivityCalculator
import ru.enzolu.invest.analytics.portfolio.RealizedPnlCalculator
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.analytics.portfolio.UpcomingEvents
import ru.enzolu.invest.analytics.returns.DayValue
import ru.enzolu.invest.analytics.returns.Twr
import ru.enzolu.invest.analytics.returns.TwrResult
import ru.enzolu.invest.analytics.returns.Xirr
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

/** Bond data of a held bond; [yieldMismatch] = our YTM − MOEX yield when it exceeds 0.5 p.p. */
data class BondView(
    val schedule: BondSchedule?,
    val info: SecurityInfo?,
    val metrics: BondMetrics?,
    val moexYieldPercent: BigDecimal?,
    val yieldMismatch: Pp?,
)

data class PositionView(
    val position: Position,
    val instrument: Instrument?,
    /** MOEX series; null outside MOEX boards. */
    val series: MarketSeries?,
    val stats: InstrumentStats?,
    val freshness: Freshness,
    /** Set for bonds only. */
    val bond: BondView?,
)

/** XIRR since the first operation, TWR since the first stored snapshot, MCFTR over the TWR window. */
data class Returns(val xirr: Ratio?, val twr: TwrResult?, val mcftr: Ratio?)

data class AccountAnalysis(
    val sync: AccountSync,
    val positions: List<PositionView>,
    val allocation: Allocation?,
    /** Date of the CBR rates used for conversion; null without rates. */
    val fxDate: LocalDate?,
    val incomeTotal: CashFlowSummary,
    val incomeYear: CashFlowSummary,
    val realized: RealizedReport,
    val returns: Returns,
    val events: List<BondEvent>,
    val rateSensitivity: RateSensitivity,
    val cashCost: CashOpportunityCost?,
)

/** Spec §7.2–§7.4 metrics of one account from its snapshot, stored operations, snapshots and market data. */
class PortfolioAnalysis(
    private val store: MarketStore,
    private val operations: OperationRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val instruments: InstrumentRepository,
    private val clock: Clock,
) {

    fun analyze(sync: AccountSync): AccountAnalysis {
        val snapshot = sync.snapshot
        val date = snapshot.tradingDate
        val base = snapshot.totalValue.currency
        val rub = base == CurrencyCode.RUB
        val now = clock.instant()

        val fxRows = store.fxRates.findRange(date.minusDays(FX_LOOKBACK_DAYS), date)
        val fx = fxRows.groupBy { it.currency }.mapValues { (_, rates) -> rates.maxBy { it.date }.toFxRate() }

        val series = snapshot.positions.associate { position ->
            position.instrumentUid to sync.instruments[position.instrumentUid]?.let(MarketDataSync::seriesOf)
        }
        val secids = series.values.filterNotNull().map { it.secid }
        val infos = store.securityInfo.findBySecids(secids).associateBy { it.secid }
        val schedules = store.bondSchedules.findBySecids(secids).associateBy { it.secid }

        val views = snapshot.positions.map { position ->
            val instrument = sync.instruments[position.instrumentUid]
            val positionSeries = series[position.instrumentUid]
            positionView(position, instrument, positionSeries, positionSeries?.let { infos[it.secid] },
                positionSeries?.let { schedules[it.secid] }, date, now)
        }
        val issuers = views.mapNotNull { view ->
            view.series?.let { infos[it.secid]?.emitterId }?.let { view.position.instrumentUid to it }
        }.toMap()

        val bonds = views.filter { it.instrument?.type == InstrumentType.BOND }
        val bondSchedules = bonds.mapNotNull { view -> view.bond?.schedule?.let { view.position.instrumentUid to it } }.toMap()
        val exposures = bonds.map { BondExposure(it.position.instrumentUid, dirtyValue(it.position), it.bond?.metrics) }
        val keyRate = store.keyRates.findRange(date.minusDays(KEY_RATE_LOOKBACK_DAYS), date).lastOrNull()

        val ops = operations.findSince(snapshot.accountId, Instant.EPOCH)
        val yearStart = date.withDayOfYear(1).atStartOfDay(MOSCOW).toInstant()
        val tradedFunds = instruments.findByUids(ops.mapNotNull { it.instrumentUid }.toSet())
            .filter { it.type == InstrumentType.SHARE || it.type == InstrumentType.ETF }
            .map { it.uid }
            .toSet()

        return AccountAnalysis(
            sync = sync,
            positions = views,
            allocation = AllocationCalculator.of(snapshot, sync.instruments, issuers, if (rub) fx else emptyMap()),
            fxDate = fxRows.maxOfOrNull { it.date },
            incomeTotal = OperationLedger.summarize(ops, base),
            incomeYear = OperationLedger.summarize(ops, base, yearStart),
            realized = RealizedPnlCalculator.of(ops, tradedFunds, base),
            returns = returns(snapshot, ops),
            events = UpcomingEvents.of(bonds.map { it.position }, bondSchedules, date),
            rateSensitivity = RateSensitivityCalculator.of(exposures, base),
            cashCost = keyRate?.takeIf { rub }?.let { CashOpportunityCost.of(snapshot.cash, it) },
        )
    }

    private fun positionView(
        position: Position,
        instrument: Instrument?,
        series: MarketSeries?,
        info: SecurityInfo?,
        schedule: BondSchedule?,
        date: LocalDate,
        now: Instant,
    ): PositionView {
        val bars = series?.let { store.bars.findRange(it.secid, it.board, date.minusDays(HISTORY_DAYS), date) }.orEmpty()
        val stats = InstrumentStats.of(bars)
        val isBond = instrument?.type == InstrumentType.BOND
        val freshness = if (series == null) Freshness.NO_DATA else MarketCalendar.freshness(stats?.lastDate, now, isBond)
        val bond = if (isBond) bondView(position, instrument!!, schedule, info, bars.lastOrNull(), date) else null
        return PositionView(position, instrument, series, stats, freshness, bond)
    }

    private fun bondView(
        position: Position,
        instrument: Instrument,
        schedule: BondSchedule?,
        info: SecurityInfo?,
        lastBar: DailyBar?,
        date: LocalDate,
    ): BondView {
        val price = position.currentPrice
        val metrics = if (
            schedule != null && price != null && price.currency == schedule.faceUnit &&
            price.amount.signum() > 0 && position.quantity.signum() > 0
        ) {
            val accruedPerBond = position.accruedInterest?.amount?.divide(position.quantity, BigMath.MC) ?: BigDecimal.ZERO
            BondMath.metrics(schedule, BondFlag.FLOATING in instrument.flags, date, price.amount + accruedPerBond)
        } else {
            null
        }
        val moexYield = lastBar?.yieldPercent?.takeIf { it.signum() > 0 }
        val mismatch = (metrics as? FixedBondMetrics)
            ?.let { fixed -> moexYield?.let { fixed.ytm - Ratio.ofPercent(it.toPlainString()) } }
            ?.takeIf { it.value.abs() > YIELD_TOLERANCE_PP }
        return BondView(schedule, info, metrics, moexYield, mismatch)
    }

    private fun returns(snapshot: PortfolioSnapshot, ops: List<Operation>): Returns {
        val base = snapshot.totalValue.currency
        val xirr = Xirr.of(OperationLedger.xirrFlows(ops, snapshot.totalValue, snapshot.tradingDate))
        val flows = OperationLedger.externalFlowsByDate(ops, base)
        val history = snapshots.findRange(snapshot.accountId, LocalDate.of(2000, 1, 1), snapshot.tradingDate)
            .filter { it.tradingDate < snapshot.tradingDate && it.totalValue.currency == base } + snapshot
        val twr = Twr.of(history.map { DayValue(it.tradingDate, it.totalValue.amount, flows[it.tradingDate] ?: BigDecimal.ZERO) })
        return Returns(xirr, twr, twr?.let { benchmark(it.from, it.to) })
    }

    /** MCFTR change from the close on or before [from] to the close on or before [to]. */
    private fun benchmark(from: LocalDate, to: LocalDate): Ratio? {
        val bars = store.bars.findRange(MCFTR.secid, MCFTR.board, from.minusDays(BENCHMARK_LOOKBACK_DAYS), to)
        val start = bars.lastOrNull { it.date <= from } ?: return null
        val end = bars.last()
        if (end.date <= start.date) return null
        return Ratio(end.close.divide(start.close, BigMath.MC) - BigDecimal.ONE)
    }

    private fun dirtyValue(position: Position): Money =
        position.accruedInterest?.let { position.marketValue + it } ?: position.marketValue

    private companion object {
        const val HISTORY_DAYS = 400L
        const val FX_LOOKBACK_DAYS = 10L
        const val KEY_RATE_LOOKBACK_DAYS = 30L
        const val BENCHMARK_LOOKBACK_DAYS = 10L
        val YIELD_TOLERANCE_PP = BigDecimal("0.5")
        val MCFTR = MarketDataSync.INDICES.single { it.secid == "MCFTR" }
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/analysis digest/src/test/kotlin/ru/enzolu/invest/digest/analysis
git commit -m "Analyse portfolio positions, bonds, income and returns"
```

---
### Task 15: Market overview and its renderer

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/MarketOverview.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/MarketRenderer.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/MarketOverviewTest.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/RuFormatTest.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/MarketRendererTest.kt`

**Interfaces:**
- Consumes: `MarketStore`, `MarketDataSync.INDICES`, `MarketSeries` (Task 13); `Freshness`, `MarketCalendar`
  (Task 14); `InstrumentStats` (Task 5); `BigMath` (Task 2); `KeyRate`, `OfficialFx`, `GCurvePoint` (Task 1);
  `RuFormat`, `escapeHtml` (existing).
- Produces:
  - Package `ru.enzolu.invest.digest.analysis`:
    - `data class IndexQuote(val series: MarketSeries, val stats: InstrumentStats?, val freshness: Freshness)`
    - `data class KeyRateView(val percent: BigDecimal, val since: LocalDate?, val previousPercent: BigDecimal?)`
    - `data class FxQuote(val rate: OfficialFx, val change: Ratio?)`
    - `data class CurveTenor(val tenorYears: BigDecimal, val yieldPercent: BigDecimal, val change: Pp?)`
    - `data class MarketSnapshot(val takenAt: Instant, val indices: List<IndexQuote>, val keyRate: KeyRateView?, val fx: List<FxQuote>, val curveDate: LocalDate?, val curve: List<CurveTenor>)`
    - `class MarketOverview(store: MarketStore, clock: Clock)` with `fun snapshot(): MarketSnapshot`
  - Package `ru.enzolu.invest.digest.render`:
    - `RuFormat` gains `number(value: BigDecimal, scale: Int): String`, `change(ratio: Ratio): String`,
      `pp(pp: Pp): String`, `percentValue(percent: BigDecimal): String` (two decimals),
      `rate(percent: BigDecimal): String` (up to two decimals), `date(date: LocalDate): String`.
    - `class MarketRenderer` with `fun render(snapshot: MarketSnapshot): String`

Rules (spec §7.1, deviation 3): main indices IMOEX, MCFTR, RGBI, RGBITR get a line each (close, day change); sector
indices share one line (day change). Closes come from the last 30 days of stored bars; a close that is not the
expected one is shown with its date, a missing one as «нет данных». Key rate: the newest stored rate, the date it took
effect and the previous rate when the 400-day window contains a change. CBR rates: USD, CNY, EUR (when stored) with
the change against the previous stored date within 10 days. G-curve: the newest stored date at 1, 3, 5 and 10 years,
change in p.p. against the previous stored date.

- [ ] **Step 1: Write the failing tests**

`digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/MarketOverviewTest.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.math.MathContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

class MarketOverviewTest {
    // Friday 2026-10-30 19:05 MSK.
    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val store = inMemoryMarketStore()
    private val overview = MarketOverview(store, Clock.fixed(now, ZoneOffset.UTC))

    private fun date(text: String) = LocalDate.parse(text)

    private fun index(secid: String, board: String, date: String, close: String) =
        DailyBar(secid, board, date(date), BigDecimal(close), QuoteUnit.POINTS, null)

    private fun ratio(to: String, from: String) =
        Ratio(BigDecimal(to).divide(BigDecimal(from), MathContext.DECIMAL128) - BigDecimal.ONE)

    @Test
    fun `indices in catalogue order with day change and freshness`() {
        store.bars.saveAll(
            listOf(
                index("IMOEX", "SNDX", "2026-10-29", "2496.26"),
                index("IMOEX", "SNDX", "2026-10-30", "2509.26"),
                index("MOEXFN", "SNDX", "2026-10-29", "10000"),
            ),
        )

        val indices = overview.snapshot().indices

        indices.map { it.series } shouldContainExactly MarketDataSync.INDICES
        val imoex = indices.single { it.series.secid == "IMOEX" }
        imoex.stats!!.dayChange shouldBe ratio("2509.26", "2496.26")
        imoex.freshness shouldBe Freshness.FRESH
        indices.single { it.series.secid == "MOEXFN" }.freshness shouldBe Freshness.STALE
        indices.single { it.series.secid == "RGBI" }.let {
            it.stats shouldBe null
            it.freshness shouldBe Freshness.NO_DATA
        }
    }

    @Test
    fun `key rate with the date it took effect and the previous rate`() {
        store.keyRates.saveAll(
            listOf("2026-10-22", "2026-10-23").map { KeyRate(date(it), BigDecimal("16.5")) } +
                listOf("2026-10-26", "2026-10-27", "2026-10-30").map { KeyRate(date(it), BigDecimal("14")) },
        )

        overview.snapshot().keyRate shouldBe KeyRateView(BigDecimal("14"), date("2026-10-26"), BigDecimal("16.5"))
    }

    @Test
    fun `an unchanged key rate has no start date`() {
        store.keyRates.saveAll(listOf(KeyRate(date("2026-10-29"), BigDecimal("14")), KeyRate(date("2026-10-30"), BigDecimal("14"))))

        overview.snapshot().keyRate shouldBe KeyRateView(BigDecimal("14"), null, null)
    }

    @Test
    fun `CBR rates of USD, CNY and EUR with change`() {
        store.fxRates.saveAll(
            listOf(
                OfficialFx(date("2026-10-29"), CurrencyCode.USD, BigDecimal("80.7")),
                OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")),
                OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")),
                OfficialFx(date("2026-10-30"), CurrencyCode("KZT"), BigDecimal("0.176499")),
            ),
        )

        overview.snapshot().fx shouldContainExactly listOf(
            FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")), ratio("80.6761", "80.7")),
            FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")), null),
        )
    }

    @Test
    fun `G-curve tenors with change against the previous date`() {
        store.gCurve.saveAll(
            listOf("0.25" to "13.2776", "1" to "14.0602", "3" to "15.4191", "5" to "16.0512", "10" to "16.5553")
                .map { (tenor, value) -> GCurvePoint(date("2026-10-30"), BigDecimal(tenor), BigDecimal(value)) } +
                GCurvePoint(date("2026-10-29"), BigDecimal("1"), BigDecimal("14.1")),
        )

        val snapshot = overview.snapshot()

        snapshot.curveDate shouldBe date("2026-10-30")
        snapshot.curve shouldContainExactly listOf(
            CurveTenor(BigDecimal("1"), BigDecimal("14.0602"), Pp(BigDecimal("-0.0398"))),
            CurveTenor(BigDecimal("3"), BigDecimal("15.4191"), null),
            CurveTenor(BigDecimal("5"), BigDecimal("16.0512"), null),
            CurveTenor(BigDecimal("10"), BigDecimal("16.5553"), null),
        )
    }

    @Test
    fun `an empty store gives an overview without data`() {
        val snapshot = overview.snapshot()

        snapshot.takenAt shouldBe now
        snapshot.keyRate shouldBe null
        snapshot.fx shouldBe emptyList()
        snapshot.curveDate shouldBe null
        snapshot.curve shouldBe emptyList()
    }
}
```

Add to `digest/src/test/kotlin/ru/enzolu/invest/digest/render/RuFormatTest.kt` (imports `java.time.LocalDate`,
`ru.enzolu.invest.domain.money.Pp`):

```kotlin
    @Test
    fun `numbers, changes, percentage points, rates and dates`() {
        RuFormat.number(BigDecimal("2509.26"), 2) shouldBe nb("2_509,26")
        RuFormat.number(BigDecimal("80.6761"), 4) shouldBe "80,6761"
        RuFormat.change(Ratio.ofPercent("0.52")) shouldBe "+0,5 %"
        RuFormat.change(Ratio.ofPercent("-1.26")) shouldBe "-1,3 %"
        RuFormat.change(Ratio.ZERO) shouldBe "0,0 %"
        RuFormat.pp(Pp(BigDecimal("-0.0398"))) shouldBe "-0,04 п.п."
        RuFormat.pp(Pp(BigDecimal("1.5"))) shouldBe "+1,50 п.п."
        RuFormat.percentValue(BigDecimal("14.0602")) shouldBe "14,06 %"
        RuFormat.rate(BigDecimal("14")) shouldBe "14 %"
        RuFormat.rate(BigDecimal("16.5")) shouldBe "16,5 %"
        RuFormat.date(LocalDate.parse("2026-10-30")) shouldBe "30.10.2026"
    }
```

`digest/src/test/kotlin/ru/enzolu/invest/digest/render/MarketRendererTest.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.digest.analysis.CurveTenor
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.FxQuote
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.KeyRateView
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

class MarketRendererTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    private fun date(text: String) = LocalDate.parse(text)

    private fun stats(date: String, close: String, change: String) =
        InstrumentStats(date(date), BigDecimal(close), Ratio.ofPercent(change), null, null, null, null)

    private fun quote(secid: String, date: String, close: String, change: String, freshness: Freshness) =
        IndexQuote(MarketDataSync.INDICES.single { it.secid == secid }, stats(date, close, change), freshness)

    /** Every catalogue index; the ones not in [known] have no data. */
    private fun quotes(vararg known: IndexQuote): List<IndexQuote> =
        MarketDataSync.INDICES.map { series -> known.firstOrNull { it.series == series } ?: IndexQuote(series, null, Freshness.NO_DATA) }

    @Test
    fun `full overview`() {
        val snapshot = MarketSnapshot(
            takenAt = Instant.parse("2026-10-30T16:05:00Z"),
            indices = quotes(
                quote("IMOEX", "2026-10-30", "2509.26", "0.52", Freshness.FRESH),
                quote("MCFTR", "2026-10-30", "7244.19", "0.83", Freshness.FRESH),
                quote("RGBI", "2026-10-29", "115.4", "-0.12", Freshness.STALE),
                quote("MOEXFN", "2026-10-30", "10000", "0.3", Freshness.FRESH),
                quote("MOEXOG", "2026-10-29", "9000", "-0.1", Freshness.STALE),
            ),
            keyRate = KeyRateView(BigDecimal("14"), date("2026-10-26"), BigDecimal("16.5")),
            fx = listOf(
                FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")), Ratio.ofPercent("-0.03")),
                FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")), null),
            ),
            curveDate = date("2026-10-30"),
            curve = listOf(
                CurveTenor(BigDecimal("1"), BigDecimal("14.0602"), Pp(BigDecimal("-0.0398"))),
                CurveTenor(BigDecimal("3"), BigDecimal("15.4191"), null),
                CurveTenor(BigDecimal("5"), BigDecimal("16.0512"), null),
                CurveTenor(BigDecimal("10"), BigDecimal("16.5553"), null),
            ),
        )

        MarketRenderer().render(snapshot) shouldBe nb(
            """
            <b>Рынок</b> · 30.10.2026 19:05 МСК
            <b>Индексы</b> · закрытие основной сессии
            • IMOEX 2_509,26 (+0,5 %)
            • MCFTR 7_244,19 (+0,8 %)
            • RGBI 115,40 (-0,1 %) · закрытие 29.10.2026
            • RGBITR нет данных
            Отраслевые: MOEXFN +0,3 % · MOEXOG -0,1 % (29.10.2026) · MOEXCH нет данных · MOEXEU нет данных · MOEXMM нет данных · MOEXCN нет данных · MOEXIT нет данных · MOEXRE нет данных
            <b>ЦБ</b>
            Ключевая ставка: 14 % с 26.10.2026 (было 16,5 %)
            USD 80,6761 ₽ (0,0 %) · CNY 12,0844 ₽ — курсы на 30.10.2026
            <b>Кривая ОФЗ</b> · 30.10.2026
            1 год 14,06 % (-0,04 п.п.) · 3 года 15,42 % · 5 лет 16,05 % · 10 лет 16,56 %
            """.trimIndent(),
        )
    }

    @Test
    fun `overview without data`() {
        val snapshot = MarketSnapshot(Instant.parse("2026-10-31T09:00:00Z"), quotes(), null, emptyList(), null, emptyList())

        MarketRenderer().render(snapshot) shouldBe """
            <b>Рынок</b> · 31.10.2026 12:00 МСК
            <b>Индексы</b> · закрытие основной сессии
            • IMOEX нет данных
            • MCFTR нет данных
            • RGBI нет данных
            • RGBITR нет данных
            Отраслевые: MOEXFN нет данных · MOEXOG нет данных · MOEXCH нет данных · MOEXEU нет данных · MOEXMM нет данных · MOEXCN нет данных · MOEXIT нет данных · MOEXRE нет данных
            <b>ЦБ</b>
            Ключевая ставка: нет данных
            Курсы ЦБ: нет данных
            Кривая ОФЗ: нет данных
        """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test`
Expected: FAIL — compilation errors: `MarketOverview`, `MarketRenderer`, the new `RuFormat` functions are unresolved.

- [ ] **Step 3: Write the implementation**

`digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/MarketOverview.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.time.moscowDate

data class IndexQuote(val series: MarketSeries, val stats: InstrumentStats?, val freshness: Freshness)

/** Current key rate; [since] and [previousPercent] are set when the stored window contains the last change. */
data class KeyRateView(val percent: BigDecimal, val since: LocalDate?, val previousPercent: BigDecimal?)

/** CBR official rate with the change against the previous stored date. */
data class FxQuote(val rate: OfficialFx, val change: Ratio?)

/** G-curve yield at one tenor, percent; [change] against the previous stored date. */
data class CurveTenor(val tenorYears: BigDecimal, val yieldPercent: BigDecimal, val change: Pp?)

data class MarketSnapshot(
    val takenAt: Instant,
    val indices: List<IndexQuote>,
    val keyRate: KeyRateView?,
    val fx: List<FxQuote>,
    val curveDate: LocalDate?,
    val curve: List<CurveTenor>,
)

/** Spec §7.1 market and macro overview from stored market data. */
class MarketOverview(private val store: MarketStore, private val clock: Clock) {

    fun snapshot(): MarketSnapshot {
        val now = clock.instant()
        val today = now.moscowDate()
        val indices = MarketDataSync.INDICES.map { series ->
            val stats = InstrumentStats.of(store.bars.findRange(series.secid, series.board, today.minusDays(INDEX_DAYS), today))
            IndexQuote(series, stats, MarketCalendar.freshness(stats?.lastDate, now, bond = false))
        }
        val curveDates = store.gCurve.latestDates(2)
        return MarketSnapshot(
            takenAt = now,
            indices = indices,
            keyRate = keyRate(today),
            fx = fx(today),
            curveDate = curveDates.firstOrNull(),
            curve = curve(curveDates),
        )
    }

    private fun keyRate(today: LocalDate): KeyRateView? {
        val rates = store.keyRates.findRange(today.minusDays(KEY_RATE_DAYS), today)
        val current = rates.lastOrNull() ?: return null
        val run = rates.takeLastWhile { it.percent.compareTo(current.percent) == 0 }
        val previous = rates.getOrNull(rates.size - run.size - 1)
        return KeyRateView(current.percent, previous?.let { run.first().date }, previous?.percent)
    }

    private fun fx(today: LocalDate): List<FxQuote> {
        val rows = store.fxRates.findRange(today.minusDays(FX_DAYS), today)
        return FX_CURRENCIES.mapNotNull { currency ->
            val rates = rows.filter { it.currency == currency }.sortedBy { it.date }
            val last = rates.lastOrNull() ?: return@mapNotNull null
            val previous = rates.getOrNull(rates.size - 2)
            FxQuote(last, previous?.let { Ratio(last.rubPerUnit.divide(it.rubPerUnit, BigMath.MC) - BigDecimal.ONE) })
        }
    }

    private fun curve(dates: List<LocalDate>): List<CurveTenor> {
        val current = dates.firstOrNull()?.let(store.gCurve::findOn).orEmpty()
        val previous = dates.getOrNull(1)?.let(store.gCurve::findOn).orEmpty()
        return TENORS.mapNotNull { tenor ->
            val point = current.firstOrNull { it.tenorYears.compareTo(tenor) == 0 } ?: return@mapNotNull null
            val before = previous.firstOrNull { it.tenorYears.compareTo(tenor) == 0 }
            CurveTenor(point.tenorYears, point.yieldPercent, before?.let { Pp(point.yieldPercent - it.yieldPercent) })
        }
    }

    private companion object {
        const val INDEX_DAYS = 30L
        const val KEY_RATE_DAYS = 400L
        const val FX_DAYS = 10L
        val FX_CURRENCIES = listOf(CurrencyCode.USD, CurrencyCode.CNY, CurrencyCode("EUR"))
        val TENORS: List<BigDecimal> = listOf(1, 3, 5, 10).map { BigDecimal(it) }
    }
}
```

Add to `RuFormat` (imports `java.time.LocalDate`, `java.time.format.DateTimeFormatter`,
`ru.enzolu.invest.domain.money.Pp`):

```kotlin
    fun number(value: BigDecimal, scale: Int): String = decimal(value, scale)

    /** Signed change with one decimal: "+0,5 %", "-1,3 %", "0,0 %". */
    fun change(ratio: Ratio): String = (if (ratio.value.signum() > 0) "+" else "") + percent(ratio)

    fun pp(pp: Pp): String = (if (pp.value.signum() > 0) "+" else "") + "${decimal(pp.value, 2)} п.п."

    /** A value already in percent (yields): two decimals. */
    fun percentValue(percent: BigDecimal): String = "${decimal(percent, 2)} %"

    /** A rate in percent without trailing zeros: "14 %", "16,5 %". */
    fun rate(percent: BigDecimal): String = "${format("#,##0.##", percent)} %"

    fun date(date: LocalDate): String = DATE.format(date)

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
```

`DateTimeFormatter` is thread-safe, unlike `DecimalFormat`, so one shared instance is fine. `BigDecimal` has no
negative zero, so a change that rounds to zero prints `0,0 %` without a sign.

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/MarketRenderer.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.CurveTenor
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.domain.time.MOSCOW

/** `/market` text in Telegram HTML; every tag stays within one line. */
class MarketRenderer {

    fun render(snapshot: MarketSnapshot): String {
        val (main, sector) = snapshot.indices.partition { it.series.secid in MAIN_ORDER }
        val lines = mutableListOf(
            "<b>Рынок</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "<b>Индексы</b> · закрытие основной сессии",
        )
        main.sortedBy { MAIN_ORDER.indexOf(it.series.secid) }.forEach { lines += "• " + mainIndex(it) }
        lines += "Отраслевые: " + sector.joinToString(" · ") { sectorIndex(it) }
        lines += "<b>ЦБ</b>"
        lines += "Ключевая ставка: " + (snapshot.keyRate?.let { rate ->
            RuFormat.rate(rate.percent) + (rate.since?.let { since ->
                " с ${RuFormat.date(since)} (было ${RuFormat.rate(rate.previousPercent!!)})"
            } ?: "")
        } ?: NO_DATA)
        lines += if (snapshot.fx.isEmpty()) {
            "Курсы ЦБ: $NO_DATA"
        } else {
            snapshot.fx.joinToString(" · ") { quote ->
                "${quote.rate.currency.code} ${RuFormat.number(quote.rate.rubPerUnit, 4)} ₽" +
                    (quote.change?.let { " (${RuFormat.change(it)})" } ?: "")
            } + " — курсы на ${RuFormat.date(snapshot.fx.maxOf { it.rate.date })}"
        }
        if (snapshot.curveDate == null || snapshot.curve.isEmpty()) {
            lines += "Кривая ОФЗ: $NO_DATA"
        } else {
            lines += "<b>Кривая ОФЗ</b> · ${RuFormat.date(snapshot.curveDate)}"
            lines += snapshot.curve.joinToString(" · ") { tenor(it) }
        }
        return lines.joinToString("\n")
    }

    private fun mainIndex(quote: IndexQuote): String {
        val stats = quote.stats ?: return "${quote.series.secid} $NO_DATA"
        val change = stats.dayChange?.let { " (${RuFormat.change(it)})" } ?: ""
        val stale = if (quote.freshness == Freshness.FRESH) "" else " · закрытие ${RuFormat.date(stats.lastDate)}"
        return "${quote.series.secid} ${RuFormat.number(stats.lastClose, 2)}$change$stale"
    }

    private fun sectorIndex(quote: IndexQuote): String {
        val stats = quote.stats ?: return "${quote.series.secid} $NO_DATA"
        val change = stats.dayChange?.let { RuFormat.change(it) } ?: NO_DATA
        val stale = if (quote.freshness == Freshness.FRESH) "" else " (${RuFormat.date(stats.lastDate)})"
        return "${quote.series.secid} $change$stale"
    }

    private fun tenor(tenor: CurveTenor): String {
        val change = tenor.change?.let { " (${RuFormat.pp(it)})" } ?: ""
        return "${TENOR_LABELS[tenor.tenorYears.toInt()] ?: tenor.tenorYears.toPlainString()} " +
            "${RuFormat.percentValue(tenor.yieldPercent)}$change"
    }

    private companion object {
        const val NO_DATA = "нет данных"
        /** Spec §7.1 mandatory indices, in display order; the other catalogue indices are sector indices. */
        val MAIN_ORDER = listOf("IMOEX", "MCFTR", "RGBI", "RGBITR")
        val TENOR_LABELS = mapOf(1 to "1 год", 3 to "3 года", 5 to "5 лет", 10 to "10 лет")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
```

`MarketDataSync.INDICES` lists MCFTR after the SNDX indices, so main indices are sorted by `MAIN_ORDER`; sector indices
keep the catalogue order.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/MarketOverview.kt digest/src/main/kotlin/ru/enzolu/invest/digest/render digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/MarketOverviewTest.kt digest/src/test/kotlin/ru/enzolu/invest/digest/render
git commit -m "Add the market overview and its renderer"
```

---
### Task 16: Portfolio report renderer

**Files:**
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioRenderer.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/Labels.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioReport.kt`
- Test: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioReportTest.kt`

**Interfaces:**
- Consumes: `AccountAnalysis`, `PositionView`, `BondView`, `Returns`, `Freshness` (Task 14); `Allocation`, `Slice`,
  `AllocationCalculator.CASH`, `AllocationCalculator.UNKNOWN` (Task 6); `CashFlowSummary`, `RealizedReport` (Task 7);
  `BondEvent`, `EventKind`, `RateSensitivity`, `CashOpportunityCost` (Task 8); `FixedBondMetrics`, `FloaterMetrics`,
  `YieldBasis` (Task 4); `TwrResult` (Task 3); `InstrumentStats` (Task 5); `RuFormat` functions from Task 15;
  `PortfolioRenderer` (existing).
- Produces (package `ru.enzolu.invest.digest.render`):
  - `PortfolioRenderer` gains `internal fun title(stale: Boolean, empty: Boolean): String` and
    `internal fun accountLines(sync: AccountSync, suffix: (Position) -> String): MutableList<String>`; `render` keeps
    its output.
  - `RuFormat.signedMoney(money: Money): String`
  - `internal object Labels { fun assetClass(key: String): String; fun sector(key: String): String; fun event(kind: EventKind): String }`
  - `class PortfolioReport(portfolio: PortfolioRenderer)` with
    `fun render(analyses: List<AccountAnalysis>, stale: Boolean): String`

Output rules (Russian, Telegram HTML, every tag within one line; spec §7.2–§7.4, §13.1):
- Position line = the plan 2 line + ` · P&L <signed money>` (broker `expectedYield`) + ` · день <change>` (fresh close
  only) + bond part + freshness part + default flags. Bond part: ` · YTM 15,80 % · D 5,19` (fixed to maturity),
  ` · YTM к оферте dd.MM.yyyy … · D …` (offer), ` · флоатер, D≈0,02` (floater), ` · YTM нет данных` (no metrics);
  ` · ⚠️ MOEX 17,50 %` when the MOEX yield differs by more than 0.5 p.p. Freshness part: LAGGING ` · закрытие <date>`,
  STALE ` · ⚠️ закрытие <date>`, NO_DATA ` · история: нет данных` (MOEX instrument) or ` · вне MOEX` (no series).
  Flags: ` · ⚠️ дефолт`, ` · ⚠️ технический дефолт` from MOEX security info.
- Sections in order: «Структура» (classes, sectors, issuers, currencies; at most 5 slices, the rest as «прочие»; omitted
  without an allocation), «Доходность» (XIRR, TWR with MCFTR and drawdowns), «Доходы и расходы» (year to date, all
  time, realized P&L), «Облигации» (only with bond positions: +1 p.p. sensitivity, events in 14 days), «Деньги» (cash
  opportunity cost at the key rate, labelled as an estimate).

- [ ] **Step 1: Write the failing test**

`digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioReportTest.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.portfolio.Allocation
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.CashOpportunityCost
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.analytics.portfolio.Slice
import ru.enzolu.invest.analytics.returns.TwrResult
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.BondView
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.digest.analysis.Returns
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioReportTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun date(text: String) = LocalDate.parse(text)
    private fun pct(percent: String) = Ratio.ofPercent(percent)

    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val sber = InstrumentUid("sber-uid")
    private val corp = InstrumentUid("corp-uid")
    private val ofz = InstrumentUid("ofz-uid")
    private val trur = InstrumentUid("trur-uid")

    private fun instrument(uid: InstrumentUid, ticker: String, name: String, classCode: String, type: InstrumentType, flags: Set<BondFlag> = emptySet()) =
        Instrument(
            uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = name,
            sector = null, lot = 1, currency = CurrencyCode.RUB,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null, flags = flags, emitterId = null, updatedAt = now,
        )

    private val known = mapOf(
        sber to instrument(sber, "SBER", "Сбербанк", "TQBR", InstrumentType.SHARE),
        corp to instrument(corp, "RU000A10F397", "Флоатер", "TQCB", InstrumentType.BOND, setOf(BondFlag.FLOATING)),
        ofz to instrument(ofz, "SU26233RMFS5", "ОФЗ 26233", "TQOB", InstrumentType.BOND),
        trur to instrument(trur, "TRUR@", "Вечный портфель", "SPBRU", InstrumentType.ETF),
    )

    private val sberPosition = Position(sber, BigDecimal("10"), rub("2964"), rub("296.4"), rub("280"), null, rub("164"))
    private val corpPosition = Position(corp, BigDecimal("2"), rub("2000"), rub("1000"), rub("1000"), rub("10"), rub("0"))
    private val ofzPosition = Position(ofz, BigDecimal("1"), rub("567.15"), rub("567.15"), rub("600"), rub("15.54"), rub("-32.85"))
    private val trurPosition = Position(trur, BigDecimal("10"), rub("100"), rub("10"), rub("10"), null, rub("0"))

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = date("2026-10-30"), takenAt = now, totalValue = rub("48307.16"), cash = rub("42650.47"),
        positions = listOf(sberPosition, corpPosition, ofzPosition, trurPosition),
    )

    private val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true)

    private fun stats(date: String, close: String, change: String?) =
        InstrumentStats(date(date), BigDecimal(close), change?.let(::pct), null, null, null, null)

    private fun slice(key: String, label: String, percent: String) = Slice(key, label, rub("1"), pct(percent))

    private val emptyIncome = CashFlowSummary(rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), 0)

    private val fullAnalysis = AccountAnalysis(
        sync = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, 0),
        positions = listOf(
            PositionView(sberPosition, known[sber], MarketSeries(MoexMarket.SHARES, "TQBR", "SBER"),
                stats("2026-10-30", "296.4", "0.66"), Freshness.FRESH, null),
            PositionView(corpPosition, known[corp], MarketSeries(MoexMarket.BONDS, "TQCB", "RU000A10F397"), null, Freshness.NO_DATA,
                BondView(null, null, FloaterMetrics(date("2026-11-06"), BigDecimal("0.019178")), null, null)),
            PositionView(ofzPosition, known[ofz], MarketSeries(MoexMarket.BONDS, "TQOB", "SU26233RMFS5"),
                stats("2026-10-26", "56.5", "0.1"), Freshness.LAGGING,
                BondView(
                    null,
                    SecurityInfo("SU26233RMFS5", "1228", null, null, hasDefault = false, hasTechnicalDefault = true, fetchedAt = now),
                    FixedBondMetrics(YieldBasis.MATURITY, date("2035-07-18"), Ratio(BigDecimal("0.1580462207")), BigDecimal("6.006429"), BigDecimal("5.186692")),
                    BigDecimal("17.5"),
                    Pp(BigDecimal("-1.6953779")),
                )),
            PositionView(trurPosition, known[trur], null, null, Freshness.NO_DATA, null),
        ),
        allocation = Allocation(
            total = rub("48307.16"),
            byClass = listOf(slice("CASH", "CASH", "88.29"), slice("SHARE", "SHARE", "6.14"), slice("BOND", "BOND", "5.37"), slice("ETF", "ETF", "0.21")),
            bySector = listOf(slice("CASH", "CASH", "88.29"), slice("financial", "financial", "6.14"), slice("government", "government", "5.37"), slice("UNKNOWN", "UNKNOWN", "0.21")),
            byCurrency = listOf(slice("RUB", "RUB", "100")),
            byIssuer = listOf(
                slice("CASH", "CASH", "88.29"), slice("484", "SBER", "6.14"), slice("X1", "RU000A10F397", "4.16"),
                slice("1228", "SU26233RMFS5", "1.21"), slice("TRUR@", "TRUR@", "0.19"), slice("X2", "AAA, BBB", "0.01"),
            ),
            unconverted = emptyList(),
        ),
        fxDate = date("2026-10-30"),
        incomeTotal = CashFlowSummary(rub("50000"), rub("-1000"), rub("30.42"), rub("0"), rub("0"), rub("-10"), rub("0"), rub("-5"), 1),
        incomeYear = CashFlowSummary(rub("0"), rub("0"), rub("30.42"), rub("0"), rub("0"), rub("-10"), rub("0"), rub("0"), 0),
        realized = RealizedReport(rub("100"), emptyList(), emptyList()),
        returns = Returns(
            xirr = pct("-0.78"),
            twr = TwrResult(date("2026-10-28"), date("2026-10-30"), pct("7.3492"), pct("-0.98"), Ratio.ZERO),
            mcftr = pct("-0.534"),
        ),
        events = listOf(BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("27.18"))),
        rateSensitivity = RateSensitivity(rub("-30.62"), emptyMap(), emptyList()),
        cashCost = CashOpportunityCost(rub("42650.47"), KeyRate(date("2026-10-30"), BigDecimal("14")), rub("5971.0658"), rub("497.588816667")),
    )

    private val report = PortfolioReport(PortfolioRenderer())

    @Test
    fun `full account report`() {
        report.render(listOf(fullAnalysis), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 48_307,16 ₽ · деньги: 42_650,47 ₽
            • SBER Сбербанк — 10 шт · 2_964,00 ₽ · 6,1 % · P&amp;L +164,00 ₽ · день +0,7 %
            • RU000A10F397 Флоатер — 2 шт · 2_000,00 ₽ + НКД 10,00 ₽ · 4,2 % · P&amp;L 0,00 ₽ · флоатер, D≈0,02 · история: нет данных
            • SU26233RMFS5 ОФЗ 26233 — 1 шт · 567,15 ₽ + НКД 15,54 ₽ · 1,2 % · P&amp;L -32,85 ₽ · YTM 15,80 % · D 5,19 · ⚠️ MOEX 17,50 % · закрытие 26.10.2026 · ⚠️ технический дефолт
            • TRUR@ Вечный портфель — 10 шт · 100,00 ₽ · 0,2 % · P&amp;L 0,00 ₽ · вне MOEX
            <b>Структура</b>
            Классы: Деньги 88,3 % · Акции 6,1 % · Облигации 5,4 % · Фонды 0,2 %
            Секторы: Деньги 88,3 % · финансы 6,1 % · госбумаги 5,4 % · не указан 0,2 %
            Эмитенты: Деньги 88,3 % · SBER 6,1 % · RU000A10F397 4,2 % · SU26233RMFS5 1,2 % · TRUR@ 0,2 % · прочие 0,0 %
            Валюты: RUB 100,0 %
            <b>Доходность</b>
            XIRR с первой операции: -0,8 % годовых
            TWR с 28.10.2026: +7,3 % · MCFTR -0,5 % · просадка от пика: макс. -1,0 %, сейчас 0,0 %
            <b>Доходы и расходы</b>
            С начала года: купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 50_000,00 ₽ · выводы -1_000,00 ₽ · купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽ · прочее -5,00 ₽
            ⚠️ Не учтены операции в другой валюте: 1
            Реализованный результат по акциям и фондам (FIFO, без комиссий): +100,00 ₽
            <b>Облигации</b>
            При росте ставок на 1 п.п.: -30,62 ₽
            Ближайшие 14 дней: 06.11 купон RU000A10F397 27,18 ₽
            <b>Деньги</b>
            Упущенный доход по ключевой ставке 14 % (оценка): 497,59 ₽ в месяц, 5_971,07 ₽ в год
            """.trimIndent(),
        )
    }

    @Test
    fun `account without positions or market data`() {
        val bare = PortfolioSnapshot(1, date("2026-10-30"), now, rub("1000"), rub("1000"), emptyList())
        val analysis = AccountAnalysis(
            sync = AccountSync(account, bare, PortfolioConsistency.check(bare, emptyMap()), emptyMap(), 0),
            positions = emptyList(),
            allocation = null,
            fxDate = null,
            incomeTotal = emptyIncome,
            incomeYear = emptyIncome,
            realized = RealizedReport(rub("0"), emptyList(), listOf(InstrumentUid("gazp-uid"))),
            returns = Returns(null, null, null),
            events = emptyList(),
            rateSensitivity = RateSensitivity(rub("0"), emptyMap(), emptyList()),
            cashCost = null,
        )

        report.render(listOf(analysis), stale = true) shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 1 000,00 ₽ · деньги: 1 000,00 ₽
            <b>Доходность</b>
            XIRR с первой операции: нет данных
            TWR: нет данных (нужно два снимка или больше)
            <b>Доходы и расходы</b>
            С начала года: купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 0,00 ₽ · выводы 0,00 ₽ · купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            Реализованный результат по акциям и фондам (FIFO, без комиссий): 0,00 ₽ · ⚠️ не хватает покупок: gazp-uid
            <b>Деньги</b>
            Упущенный доход по ключевой ставке: нет данных
        """.trimIndent().replace("1 000", nb("1_000"))
    }

    @Test
    fun `no accounts`() {
        report.render(emptyList(), stale = false) shouldBe "<b>Портфель</b>\nСчетов нет."
    }

    @Test
    fun `signed money`() {
        RuFormat.signedMoney(rub("164")) shouldBe "+164,00 ₽"
        RuFormat.signedMoney(rub("-32.85")) shouldBe "-32,85 ₽"
        RuFormat.signedMoney(rub("0")) shouldBe "0,00 ₽"
    }
}
```

`P&L` is written `P&amp;L`: the report is Telegram HTML, so a literal `&` must be escaped.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.render.PortfolioReportTest'`
Expected: FAIL — compilation errors: `PortfolioReport`, `RuFormat.signedMoney` are unresolved.

- [ ] **Step 3: Refactor `PortfolioRenderer` without changing its output**

Replace the body of `PortfolioRenderer` above `position(...)` with:

```kotlin
    fun render(syncs: List<AccountSync>, stale: Boolean): String = buildString {
        append(title(stale, syncs.isEmpty()))
        syncs.forEach { append("\n\n").append(accountLines(it) { "" }.joinToString("\n")) }
    }

    internal fun title(stale: Boolean, empty: Boolean): String = buildString {
        append("<b>Портфель</b>")
        if (stale) append("\nT-Invest недоступен — показан последний сохранённый снимок.")
        if (empty) append("\nСчетов нет.")
    }

    /** Account header, position lines with [suffix] appended, and consistency warnings. */
    internal fun accountLines(sync: AccountSync, suffix: (Position) -> String): MutableList<String> {
        val snapshot = sync.snapshot
        val total = snapshot.totalValue
        val lines = mutableListOf(
            "<b>${escapeHtml(sync.account.name)}</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "Всего: ${RuFormat.money(total)} · деньги: ${RuFormat.money(snapshot.cash)}",
        )
        val (inBase, foreign) = snapshot.positions.partition { it.marketValue.currency == total.currency }
        (inBase.sortedByDescending { value(it).amount } + foreign)
            .forEach { lines += position(it, sync.instruments[it.instrumentUid], total) + suffix(it) }
        sync.consistency.problems.forEach { lines += problem(it) }
        if (!sync.consistency.totalChecked) lines += "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
        return lines
    }
```

The private `account(sync)` function is removed; `position`, `problem`, `value` and `TIME` stay as they are.

- [ ] **Step 4: Write `signedMoney`, the labels and the report**

Add to `RuFormat`:

```kotlin
    fun signedMoney(money: Money): String = (if (money.amount.signum() > 0) "+" else "") + money(money)
```

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/Labels.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.EventKind

/** Russian labels for allocation keys and bond events; unknown keys are shown as they are. */
internal object Labels {

    private val CLASSES = mapOf(
        "SHARE" to "Акции", "BOND" to "Облигации", "ETF" to "Фонды", "CURRENCY" to "Валюта",
    )

    /** T-Invest sector codes (lowercase, as stored in `instrument.sector`). */
    private val SECTORS = mapOf(
        "financial" to "финансы", "government" to "госбумаги", "it" to "ИТ", "energy" to "энергетика",
        "materials" to "сырьё", "industrials" to "промышленность", "consumer" to "потребительский",
        "health_care" to "здравоохранение", "telecom" to "телеком", "utilities" to "электроэнергетика",
        "real_estate" to "недвижимость", "municipal" to "муниципальные", "other" to "прочее",
    )

    fun assetClass(key: String): String = common(key) ?: CLASSES[key] ?: key

    fun sector(key: String): String = common(key) ?: SECTORS[key] ?: key

    fun event(kind: EventKind): String = when (kind) {
        EventKind.COUPON -> "купон"
        EventKind.AMORTIZATION -> "амортизация"
        EventKind.MATURITY -> "погашение"
        EventKind.OFFER -> "оферта"
    }

    private fun common(key: String): String? = when (key) {
        AllocationCalculator.CASH -> "Деньги"
        AllocationCalculator.UNKNOWN -> "не указан"
        else -> null
    }
}
```

`digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioReport.kt`:

```kotlin
package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.Slice
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.BondView
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio

/** Extended `/portfolio`: the plan 2 account block with per-position metrics, then the spec §7.4 sections. */
class PortfolioReport(private val portfolio: PortfolioRenderer) {

    fun render(analyses: List<AccountAnalysis>, stale: Boolean): String = buildString {
        append(portfolio.title(stale, analyses.isEmpty()))
        analyses.forEach { append("\n\n").append(account(it)) }
    }

    private fun account(analysis: AccountAnalysis): String {
        val views = analysis.positions.associateBy { it.position.instrumentUid }
        val lines = portfolio.accountLines(analysis.sync) { position -> views[position.instrumentUid]?.let(::details) ?: "" }
        analysis.allocation?.let { allocation ->
            lines += "<b>Структура</b>"
            lines += "Классы: " + slices(allocation.byClass) { Labels.assetClass(it.key) }
            lines += "Секторы: " + slices(allocation.bySector) { Labels.sector(it.key) }
            lines += "Эмитенты: " + slices(allocation.byIssuer) {
                if (it.key == AllocationCalculator.CASH) Labels.assetClass(it.key) else escapeHtml(it.label)
            }
            lines += "Валюты: " + slices(allocation.byCurrency) { if (it.key == AllocationCalculator.CASH) Labels.assetClass(it.key) else it.key } +
                (analysis.fxDate?.takeIf { allocation.byCurrency.size > 1 }?.let { " (курсы ЦБ на ${RuFormat.date(it)})" } ?: "")
            if (allocation.unconverted.isNotEmpty()) {
                lines += "⚠️ Без курса ЦБ, не учтены: " + tickers(analysis, allocation.unconverted)
            }
        }
        lines += returns(analysis)
        lines += income(analysis)
        if (analysis.positions.any { it.instrument?.type == InstrumentType.BOND }) lines += bonds(analysis)
        lines += cash(analysis)
        return lines.joinToString("\n")
    }

    private fun details(view: PositionView): String = buildString {
        view.position.expectedYield?.let { append(" · P&amp;L ${RuFormat.signedMoney(it)}") }
        if (view.freshness == Freshness.FRESH) view.stats?.dayChange?.let { append(" · день ${RuFormat.change(it)}") }
        view.bond?.let { append(bond(it)) }
        append(
            when (view.freshness) {
                Freshness.FRESH -> ""
                Freshness.LAGGING -> " · закрытие ${RuFormat.date(view.stats!!.lastDate)}"
                Freshness.STALE -> " · ⚠️ закрытие ${RuFormat.date(view.stats!!.lastDate)}"
                Freshness.NO_DATA -> if (view.series == null) " · вне MOEX" else " · история: нет данных"
            },
        )
        view.bond?.info?.let { info ->
            if (info.hasDefault) append(" · ⚠️ дефолт")
            if (info.hasTechnicalDefault) append(" · ⚠️ технический дефолт")
        }
    }

    private fun bond(bond: BondView): String = buildString {
        when (val metrics = bond.metrics) {
            is FixedBondMetrics -> {
                val basis = if (metrics.basis == YieldBasis.OFFER) " к оферте ${RuFormat.date(metrics.horizon)}" else ""
                append(" · YTM$basis ${RuFormat.percentValue(metrics.ytm.toPercent())} · D ${RuFormat.number(metrics.modifiedYears, 2)}")
            }
            is FloaterMetrics -> append(" · флоатер, D≈${RuFormat.number(metrics.durationYears, 2)}")
            null -> append(" · YTM нет данных")
        }
        if (bond.yieldMismatch != null && bond.moexYieldPercent != null) {
            append(" · ⚠️ MOEX ${RuFormat.percentValue(bond.moexYieldPercent)}")
        }
    }

    private fun slices(slices: List<Slice>, label: (Slice) -> String): String {
        val shown = slices.take(MAX_SLICES).map { "${label(it)} ${RuFormat.percent(it.weight)}" }
        val rest = slices.drop(MAX_SLICES)
        val others = if (rest.isEmpty()) emptyList() else listOf("прочие ${RuFormat.percent(rest.map { it.weight }.reduce(Ratio::plus))}")
        return (shown + others).joinToString(" · ")
    }

    private fun returns(analysis: AccountAnalysis): List<String> {
        val returns = analysis.returns
        val twr = returns.twr
        return listOf(
            "<b>Доходность</b>",
            "XIRR с первой операции: " + (returns.xirr?.let { "${RuFormat.percent(it)} годовых" } ?: NO_DATA),
            if (twr == null) {
                "TWR: $NO_DATA (нужно два снимка или больше)"
            } else {
                "TWR с ${RuFormat.date(twr.from)}: ${RuFormat.change(twr.totalReturn)} · MCFTR " +
                    (returns.mcftr?.let { RuFormat.change(it) } ?: NO_DATA) +
                    " · просадка от пика: макс. ${RuFormat.percent(twr.maxDrawdown)}, сейчас ${RuFormat.percent(twr.currentDrawdown)}"
            },
        )
    }

    private fun income(analysis: AccountAnalysis): List<String> {
        val lines = mutableListOf(
            "<b>Доходы и расходы</b>",
            "С начала года: " + flows(analysis.incomeYear, external = false),
            "За всё время: " + flows(analysis.incomeTotal, external = true),
        )
        val otherCurrency = maxOf(analysis.incomeYear.otherCurrencyCount, analysis.incomeTotal.otherCurrencyCount)
        if (otherCurrency > 0) lines += "⚠️ Не учтены операции в другой валюте: $otherCurrency"
        val realized = analysis.realized
        lines += "Реализованный результат по акциям и фондам (FIFO, без комиссий): ${RuFormat.signedMoney(realized.total)}" +
            (if (realized.unmatched.isEmpty()) "" else " · ⚠️ не хватает покупок: " + tickers(analysis, realized.unmatched))
        return lines
    }

    private fun flows(summary: CashFlowSummary, external: Boolean): String {
        val parts = mutableListOf<String>()
        if (external) {
            parts += "пополнения ${RuFormat.money(summary.deposits)}"
            parts += "выводы ${RuFormat.money(summary.withdrawals)}"
        }
        parts += "купоны ${RuFormat.money(summary.coupons)}"
        parts += "дивиденды ${RuFormat.money(summary.dividends)}"
        parts += "погашения ${RuFormat.money(summary.principalRepaid)}"
        parts += "комиссии ${RuFormat.money(summary.fees)}"
        parts += "налоги ${RuFormat.money(summary.taxes)}"
        if (!summary.other.isZero()) parts += "прочее ${RuFormat.money(summary.other)}"
        return parts.joinToString(" · ")
    }

    private fun bonds(analysis: AccountAnalysis): List<String> {
        val sensitivity = analysis.rateSensitivity
        val events = analysis.events.joinToString(" · ") { event ->
            "${SHORT_DATE.format(event.date)} ${Labels.event(event.kind)} ${ticker(analysis, event.instrumentUid)} " +
                (event.amount?.let { RuFormat.money(it) } ?: "сумма не объявлена")
        }
        return listOf(
            "<b>Облигации</b>",
            "При росте ставок на 1 п.п.: ${RuFormat.money(sensitivity.total)}" +
                (if (sensitivity.missing.isEmpty()) "" else " (без метрик: ${tickers(analysis, sensitivity.missing)})"),
            "Ближайшие 14 дней: " + events.ifEmpty { "событий нет" },
        )
    }

    private fun cash(analysis: AccountAnalysis): List<String> {
        val cost = analysis.cashCost
        return when {
            cost != null -> listOf(
                "<b>Деньги</b>",
                "Упущенный доход по ключевой ставке ${RuFormat.rate(cost.keyRate.percent)} (оценка): " +
                    "${RuFormat.money(cost.perMonth)} в месяц, ${RuFormat.money(cost.perYear)} в год",
            )
            analysis.sync.snapshot.cash.amount.signum() > 0 -> listOf("<b>Деньги</b>", "Упущенный доход по ключевой ставке: $NO_DATA")
            else -> emptyList()
        }
    }

    private fun ticker(analysis: AccountAnalysis, uid: InstrumentUid): String =
        escapeHtml(analysis.sync.instruments[uid]?.ticker ?: uid.value)

    private fun tickers(analysis: AccountAnalysis, uids: List<InstrumentUid>): String =
        uids.joinToString(", ") { ticker(analysis, it) }

    private companion object {
        const val NO_DATA = "нет данных"
        const val MAX_SLICES = 5
        val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM")
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :digest:test`
Expected: PASS, including the unchanged `PortfolioRendererTest`.

- [ ] **Step 6: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/render digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioReportTest.kt
git commit -m "Render the extended portfolio report"
```

---
### Task 17: Telegram — `/market`, extended `/portfolio`, fallback on any failure

**Files:**
- Modify: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/PortfolioCommand.kt`
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/MarketCommand.kt`
- Modify: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt`
- Modify: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt`
- Create: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/PortfolioCommandTest.kt`

**Interfaces:**
- Consumes: `AccountSync` (plan 2); `AccountAnalysis` (Task 14); `MarketSnapshot`, `IndexQuote`, `Freshness`,
  `MarketRenderer` (Tasks 14–15); `MarketDataSync.INDICES` (Task 13); `PortfolioReport` (Task 16);
  `PortfolioRenderer`, `escapeHtml` (plan 2).
- Produces (package `ru.enzolu.invest.telegram`):
  - `class PortfolioCommand(live: () -> List<AccountSync>, stored: () -> List<AccountSync>, analyze: (AccountSync) -> AccountAnalysis, report: PortfolioReport, plain: PortfolioRenderer)`
    with `fun run(): String`
  - `class MarketCommand(snapshot: () -> MarketSnapshot, renderer: MarketRenderer)` with `fun run(): String`
  - `class CommandRouter(portfolio: PortfolioCommand, market: MarketCommand)`

Rules (spec §13.1, §17; plan 2 carryover):
- `/portfolio`: live sync; **any** `Exception` from it (not only `BrokerException`: a mapping
  `IllegalArgumentException` used to end in «внутренняя ошибка») falls back to the stored snapshots with
  `\n\nПричина: <escaped message>`. A failure of `stored()` itself propagates (the poller answers with its generic
  error).
- Metrics are computed per account by `analyze` and rendered by `PortfolioReport`. When `analyze` or the report throws,
  the plan 2 text (`PortfolioRenderer`) is shown with `\n\nМетрики недоступны: внутренняя ошибка, подробности в логах.`
  The exception is logged with its stack trace (it is our bug, not a source failure; messages of internal exceptions
  never reach the chat).
- `/market` reads stored market data only (no network): `MarketOverview.snapshot()` rendered by `MarketRenderer`. The
  data is refreshed by the daily collection and the startup sync (Task 18).
- HELP lists `/portfolio`, `/market`, `/help` in that order.

- [ ] **Step 1: Write the failing tests**

Replace `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt` with:

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.port.BrokerException

class CommandRouterTest {

    private var liveCalls = 0
    private var live: () -> List<AccountSync> = { liveCalls++; emptyList() }
    private val plain = PortfolioRenderer()
    private val portfolio = PortfolioCommand(
        live = { live() },
        stored = { emptyList() },
        analyze = { error("no accounts, nothing to analyze") },
        report = PortfolioReport(plain),
        plain = plain,
    )
    private val emptyMarket = MarketSnapshot(
        takenAt = Instant.parse("2026-10-31T09:00:00Z"),
        indices = MarketDataSync.INDICES.map { IndexQuote(it, null, Freshness.NO_DATA) },
        keyRate = null, fx = emptyList(), curveDate = null, curve = emptyList(),
    )
    private val router = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()))

    @Test
    fun `help lists the commands`() {
        router.handle("/help") shouldBe """
            <b>Команды</b>
            /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
            /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
            /help — эта справка
        """.trimIndent()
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
        router.handle("/market@enzolu_invest_bot") shouldStartWith "<b>Рынок</b>"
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
    fun `portfolio falls back on any live sync failure, not only broker errors`() {
        live = { throw IllegalArgumentException("Unknown currency code: xau") }

        router.handle("/portfolio") shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.

            Причина: Unknown currency code: xau
        """.trimIndent()
    }

    @Test
    fun `market renders the stored overview`() {
        val reply = router.handle("/market")

        reply shouldStartWith "<b>Рынок</b> · 31.10.2026 12:00 МСК"
        reply shouldContain "Кривая ОФЗ: нет данных"
    }

    @Test
    fun `unknown command and free text get fixed replies`() {
        router.handle("/digest") shouldBe "Неизвестная команда. Список команд: /help"
        router.handle("Как дела у Сбера?") shouldBe
            "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
```

Create `telegram/src/test/kotlin/ru/enzolu/invest/telegram/PortfolioCommandTest.kt`:

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class PortfolioCommandTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val sync = AccountSync(
        account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true),
        snapshot = PortfolioSnapshot(
            accountId = 1, tradingDate = LocalDate.parse("2026-10-30"), takenAt = Instant.parse("2026-10-30T16:05:00Z"),
            totalValue = rub("500"), cash = rub("500"), positions = emptyList(),
        ),
        consistency = ConsistencyReport(emptyList(), totalChecked = true),
        instruments = emptyMap(),
        savedOperations = 0,
    )
    private val plain = PortfolioRenderer()

    @Test
    fun `a failing analysis falls back to the plain portfolio`() {
        val command = PortfolioCommand(
            live = { listOf(sync) },
            stored = { error("stored must not be read when live works") },
            analyze = { throw ArithmeticException("Division by zero") },
            report = PortfolioReport(plain),
            plain = plain,
        )

        command.run() shouldBe """
            <b>Портфель</b>

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 500,00 ₽ · деньги: 500,00 ₽

            Метрики недоступны: внутренняя ошибка, подробности в логах.
        """.trimIndent()
    }

    @Test
    fun `stale fallback with a failing analysis keeps both notes`() {
        val command = PortfolioCommand(
            live = { throw IllegalStateException("broken mapping") },
            stored = { listOf(sync) },
            analyze = { throw ArithmeticException("Division by zero") },
            report = PortfolioReport(plain),
            plain = plain,
        )

        command.run() shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 500,00 ₽ · деньги: 500,00 ₽

            Метрики недоступны: внутренняя ошибка, подробности в логах.

            Причина: broken mapping
        """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :telegram:test`
Expected: compilation FAILURE: `MarketCommand` is unresolved; `PortfolioCommand` has no parameters `analyze`,
`report`, `plain`; `CommandRouter` takes one argument.

- [ ] **Step 3: Implement the commands**

Replace `telegram/src/main/kotlin/ru/enzolu/invest/telegram/PortfolioCommand.kt` with:

```kotlin
package ru.enzolu.invest.telegram

import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.digest.render.escapeHtml

/**
 * `/portfolio`: live sync (which also stores today's snapshot) with metrics. Any live failure falls back to the last
 * stored snapshots; a failure of the metrics falls back to the plain plan 2 text.
 */
class PortfolioCommand(
    private val live: () -> List<AccountSync>,
    private val stored: () -> List<AccountSync>,
    private val analyze: (AccountSync) -> AccountAnalysis,
    private val report: PortfolioReport,
    private val plain: PortfolioRenderer,
) {
    fun run(): String {
        var reason: String? = null
        val syncs = try {
            live()
        } catch (e: Exception) {
            log.warn("Live portfolio sync failed, showing stored snapshot: {}", e.message)
            reason = e.message ?: e.javaClass.simpleName
            stored()
        }
        val stale = reason != null
        val body = try {
            report.render(syncs.map(analyze), stale)
        } catch (e: Exception) {
            log.error("Portfolio metrics failed, showing the plain portfolio", e)
            plain.render(syncs, stale) + "\n\n" + METRICS_FAILED
        }
        return if (reason == null) body else body + "\n\nПричина: ${escapeHtml(reason)}"
    }

    private companion object {
        val log = LoggerFactory.getLogger(PortfolioCommand::class.java)
        const val METRICS_FAILED = "Метрики недоступны: внутренняя ошибка, подробности в логах."
    }
}
```

Create `telegram/src/main/kotlin/ru/enzolu/invest/telegram/MarketCommand.kt`:

```kotlin
package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.render.MarketRenderer

/** `/market`: the overview of stored market data; no network calls (the daily collection keeps the data fresh). */
class MarketCommand(
    private val snapshot: () -> MarketSnapshot,
    private val renderer: MarketRenderer,
) {
    fun run(): String = renderer.render(snapshot())
}
```

In `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt` change the constructor, add the `/market`
branch and the HELP line:

```kotlin
/** Maps an incoming text to an HTML reply. Commands may carry a `@botname` suffix and arguments. */
class CommandRouter(
    private val portfolio: PortfolioCommand,
    private val market: MarketCommand,
) {

    fun handle(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return FREE_TEXT
        return when (trimmed.substringBefore(' ').substringBefore('@').lowercase()) {
            "/start", "/help" -> HELP
            "/portfolio" -> portfolio.run()
            "/market" -> market.run()
            else -> UNKNOWN
        }
    }

    private companion object {
        val HELP = """
            <b>Команды</b>
            /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
            /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
            /help — эта справка
        """.trimIndent()
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
```

`PortfolioRenderer`, `PortfolioReport` and `MarketRenderer` are public classes in `digest`; `telegram` already has
`api(project(":digest"))`, so no build change is needed.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :telegram:test`
Expected: PASS (all `CommandRouterTest`, `PortfolioCommandTest`, `MessageSplitterTest`, `TelegramPollerTest`,
`RestTelegramApiTest`). `:app` does not compile until Task 18 (the `TelegramConfig` wiring); do not run `./gradlew
build` here.

- [ ] **Step 5: Commit**

```bash
git add telegram/src/main/kotlin/ru/enzolu/invest/telegram/PortfolioCommand.kt \
  telegram/src/main/kotlin/ru/enzolu/invest/telegram/MarketCommand.kt \
  telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt \
  telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt \
  telegram/src/test/kotlin/ru/enzolu/invest/telegram/PortfolioCommandTest.kt
git commit -m "Add /market and portfolio metrics with fallback on any failure"
```

---

### Task 18: App wiring — market clients, daily collection job, startup sync

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/config/MarketDataConfig.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt`
- Create: `app/src/main/kotlin/ru/enzolu/invest/schedule/DailyCollectionJob.kt`
- Delete: `app/src/main/kotlin/ru/enzolu/invest/schedule/DailySnapshotJob.kt`
- Modify: `app/src/main/resources/application.yml`
- Create: `app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt`
- Delete: `app/src/test/kotlin/ru/enzolu/invest/PortfolioSyncIntegrationTest.kt` (replaced by the file above)
- Modify: `app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`,
  `app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt`,
  `app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt`

**Interfaces:**
- Consumes: `MoexIssClient(builder: RestClient.Builder, baseUrl: String, clock: Clock)` (Task 11);
  `CbrClient(builder: RestClient.Builder, baseUrl: String)` (Task 12); the six `Jdbc*Repository` beans (Tasks 9–10);
  `MarketStore`, `MarketDataSync`, `MarketSyncReport` (Task 13); `PortfolioAnalysis` (Task 14); `MarketOverview`,
  `MarketRenderer` (Task 15); `PortfolioReport` (Task 16); `PortfolioCommand`, `MarketCommand`, `CommandRouter`
  (Task 17); `PortfolioSync`, `PortfolioRenderer`, `BrokerException` (plan 2).
- Produces (app only):
  - `@ConfigurationProperties("invest.market") data class MarketProperties(val moexBaseUrl: String = "https://iss.moex.com", val cbrBaseUrl: String = "https://www.cbr.ru", val syncOnStartup: Boolean = true)`
  - `@Component class DailyCollectionJob(portfolio: PortfolioSync, market: MarketDataSync, properties: MarketProperties)`
    with `fun run()` (cron `0 5 19 * * MON-FRI`, Europe/Moscow) and `fun syncOnStartup()` (on `ApplicationReadyEvent`).

Rules (spec §8.1, §17; deviation 10; plan 2 carryover):
- The daily job collects the portfolio first (today's snapshot defines the held instruments), then market data. Each
  step catches `Exception`: one failing step never skips the other. `BrokerException` is logged by message (it is
  already a summary); any other exception with its stack trace.
- On startup, when `invest.market.sync-on-startup` is true, one market sync runs on a virtual thread so the bot answers
  meanwhile; the first run backfills about 400 days (13 series, a few minutes). `MarketDataSync` holds a lock, so a
  scheduled run that overlaps waits.
- MOEX and CBR clients: `JdkClientHttpRequestFactory` over `HttpClient` with connect timeout 10 s and read timeout
  30 s, no redirects (JDK default `NEVER`), a separate `RestClient.Builder` per client (builders are mutable).
- App tests set `invest.market.sync-on-startup=false`; the integration test replaces `MoexPort` and `CbrPort` with
  `@Primary` fakes. Nothing in tests calls MOEX or CBR.
- No new environment variables: base URLs and the startup flag have defaults in `application.yml`; `.env.example` is
  unchanged.

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt` (it keeps the plan 2 portfolio
assertions and adds market data and analysis):

```kotlin
package ru.enzolu.invest

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.schedule.DailyCollectionJob
import ru.enzolu.invest.storage.PostgresTestcontainer

/** Real Spring wiring and PostgreSQL, fake T-Invest, MOEX and CBR: the daily collection end to end. */
@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
    ],
)
@Import(PostgresTestcontainer::class, DailyCollectionIntegrationTest.FakeSourcesConfig::class)
class DailyCollectionIntegrationTest @Autowired constructor(
    private val job: DailyCollectionJob,
    private val sync: PortfolioSync,
    private val analysis: PortfolioAnalysis,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
    private val bars: MarketBarRepository,
    private val keyRates: KeyRateRepository,
) {

    @TestConfiguration(proxyBeanMethods = false)
    class FakeSourcesConfig {
        @Bean
        @Primary
        fun fakeBroker(): BrokerPort = FakeBroker()

        @Bean
        @Primary
        fun fakeMoex(): MoexPort = MOEX

        @Bean
        @Primary
        fun fakeCbr(): CbrPort = FakeCbr()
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

    /** One bar per series dated `till`; [failure], when set, is thrown by every history call. */
    class FakeMoex : MoexPort {
        @Volatile var failure: RuntimeException? = null

        override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
            failure?.let { throw it }
            return listOf(DailyBar(secid, board, till, BigDecimal("100"), market.unit, null))
        }

        override fun gCurve(date: LocalDate): List<GCurvePoint> = emptyList()

        override fun bondSchedule(secid: String): BondSchedule = throw MarketDataException("no bonds in this test")

        override fun securityInfo(secid: String) =
            SecurityInfo(secid, null, null, null, false, false, Instant.now().truncatedTo(ChronoUnit.SECONDS))
    }

    class FakeCbr : CbrPort {
        override fun fxRates(date: LocalDate): List<OfficialFx> = emptyList()

        override fun keyRates(from: LocalDate, till: LocalDate) = listOf(KeyRate(KEY_RATE_DATE, BigDecimal("16.5")))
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

    @Test
    fun `daily job stores market data for indices and held instruments, and the analysis reads it`() {
        job.run()
        val today = Instant.now().moscowDate()

        bars.latestDate("IMOEX", "SNDX") shouldBe today
        bars.latestDate("MCFTR", "RTSI") shouldBe today
        bars.latestDate("SBER", "TQBR") shouldBe today
        keyRates.latestDate() shouldBe KEY_RATE_DATE

        val account = sync.latestStored().single { it.account.brokerAccountId == BROKER_ACCOUNT }
        val position = analysis.analyze(account).positions.single()
        position.stats shouldNotBe null
        position.stats!!.lastClose shouldBe BigDecimal("100")
    }

    @Test
    fun `a market data failure does not stop the portfolio collection`() {
        MOEX.failure = IllegalStateException("unexpected ISS answer")
        try {
            job.run()
        } finally {
            MOEX.failure = null
        }

        val accountId = accounts.findByBrokerAccountId(BROKER_ACCOUNT)!!.id!!
        snapshots.findLatest(accountId)!!.tradingDate shouldBe Instant.now().moscowDate()
    }

    private companion object {
        const val BROKER_ACCOUNT = "2000999001"
        val SBER = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13")
        val OP_TS: Instant = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val KEY_RATE_DATE: LocalDate = LocalDate.parse("2026-10-27")
        val MOEX = FakeMoex()

        fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    }
}
```

Delete the replaced test: `git rm app/src/test/kotlin/ru/enzolu/invest/PortfolioSyncIntegrationTest.kt`.

In `app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt` change the properties to:

```kotlin
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
    ],
```

In `app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt` add `"invest.market.sync-on-startup=false",` after
`"invest.telegram.base-url=http://127.0.0.1:9",`.

In `app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt` add:

```kotlin
    @Test
    fun `market defaults point at the public MOEX and CBR hosts`() {
        MarketProperties() shouldBe MarketProperties("https://iss.moex.com", "https://www.cbr.ru", syncOnStartup = true)
    }
```

with `import io.kotest.matchers.shouldBe`.

- [ ] **Step 2: Run tests to verify they fail**

Run (Colima running, environment from Global Constraints): `./gradlew :app:test`
Expected: compilation FAILURE: `DailyCollectionJob`, `MarketProperties` unresolved; `TelegramConfig` does not
compile against the Task 17 constructors.

- [ ] **Step 3: Implement the wiring**

In `app/build.gradle.kts` add after `implementation(project(":broker-tinvest"))`:

```kotlin
    implementation(project(":market-data"))
```

Append to `app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt`:

```kotlin
/** Public market data sources (no credentials) and the startup backfill switch. */
@ConfigurationProperties("invest.market")
data class MarketProperties(
    val moexBaseUrl: String = "https://iss.moex.com",
    val cbrBaseUrl: String = "https://www.cbr.ru",
    /** Runs one market sync after startup; the first run backfills about 400 days of history. */
    val syncOnStartup: Boolean = true,
)
```

Create `app/src/main/kotlin/ru/enzolu/invest/config/MarketDataConfig.kt`:

```kotlin
package ru.enzolu.invest.config

import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.marketdata.cbr.CbrClient
import ru.enzolu.invest.marketdata.moex.MoexIssClient

@Configuration(proxyBeanMethods = false)
class MarketDataConfig {

    @Bean
    fun moex(properties: MarketProperties, clock: Clock): MoexPort =
        MoexIssClient(restClientBuilder(), properties.moexBaseUrl, clock)

    @Bean
    fun cbr(properties: MarketProperties): CbrPort = CbrClient(restClientBuilder(), properties.cbrBaseUrl)

    /** A new builder per client: `RestClient.Builder` is mutable. Redirects stay off (JDK default). */
    private fun restClientBuilder(): RestClient.Builder {
        val http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
        val requestFactory = JdkClientHttpRequestFactory(http).apply { setReadTimeout(READ_TIMEOUT) }
        return RestClient.builder().requestFactory(requestFactory)
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
```

Replace `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt` with:

```kotlin
package ru.enzolu.invest.config

import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository

@Configuration(proxyBeanMethods = false)
class DigestConfig {
    @Bean
    fun portfolioSync(broker: BrokerPort, accounts: AccountRepository, instruments: InstrumentRepository,
        snapshots: PortfolioSnapshotRepository, operations: OperationRepository, clock: Clock) =
        PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)

    @Bean
    fun portfolioRenderer() = PortfolioRenderer()

    @Bean
    fun marketStore(bars: MarketBarRepository, keyRates: KeyRateRepository, fxRates: FxRateRepository,
        gCurve: GCurveRepository, securityInfo: SecurityInfoRepository, bondSchedules: BondScheduleRepository) =
        MarketStore(bars, keyRates, fxRates, gCurve, securityInfo, bondSchedules)

    @Bean
    fun marketDataSync(moex: MoexPort, cbr: CbrPort, store: MarketStore, accounts: AccountRepository,
        snapshots: PortfolioSnapshotRepository, instruments: InstrumentRepository, clock: Clock) =
        MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock)

    @Bean
    fun portfolioAnalysis(store: MarketStore, operations: OperationRepository, snapshots: PortfolioSnapshotRepository,
        instruments: InstrumentRepository, clock: Clock) =
        PortfolioAnalysis(store, operations, snapshots, instruments, clock)

    @Bean
    fun marketOverview(store: MarketStore, clock: Clock) = MarketOverview(store, clock)

    @Bean
    fun portfolioReport(renderer: PortfolioRenderer) = PortfolioReport(renderer)

    @Bean
    fun marketRenderer() = MarketRenderer()
}
```

In `app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt` replace the `commandRouter` bean and its imports:

```kotlin
    @Bean
    fun commandRouter(sync: PortfolioSync, analysis: PortfolioAnalysis, report: PortfolioReport,
        renderer: PortfolioRenderer, overview: MarketOverview, marketRenderer: MarketRenderer) = CommandRouter(
        PortfolioCommand(sync::syncAll, sync::latestStored, analysis::analyze, report, renderer),
        MarketCommand(overview::snapshot, marketRenderer),
    )
```

Imports to add: `ru.enzolu.invest.digest.analysis.MarketOverview`, `ru.enzolu.invest.digest.analysis.PortfolioAnalysis`,
`ru.enzolu.invest.digest.render.MarketRenderer`, `ru.enzolu.invest.digest.render.PortfolioReport`,
`ru.enzolu.invest.telegram.MarketCommand`. Also insert the missing blank line between the `telegramApi` and
`commandRouter` beans.

Delete the old job: `git rm app/src/main/kotlin/ru/enzolu/invest/schedule/DailySnapshotJob.kt`.

Create `app/src/main/kotlin/ru/enzolu/invest/schedule/DailyCollectionJob.kt`:

```kotlin
package ru.enzolu.invest.schedule

import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import ru.enzolu.invest.config.MarketProperties
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.BrokerException

/**
 * Evening collection on weekdays (spec deviation 4: no T-API trading calendar yet): the portfolio snapshot first,
 * because its positions define which instruments get market data, then market data. One failing step never skips
 * the other. The digest run (plan 5) replaces the schedule and reuses both steps.
 */
@Component
class DailyCollectionJob(
    private val portfolio: PortfolioSync,
    private val market: MarketDataSync,
    private val properties: MarketProperties,
) {

    @Scheduled(cron = "0 5 19 * * MON-FRI", zone = "Europe/Moscow")
    fun run() {
        collectPortfolio()
        collectMarket()
    }

    /** The first start backfills about 400 days; a virtual thread keeps the bot answering meanwhile. */
    @EventListener(ApplicationReadyEvent::class)
    fun syncOnStartup() {
        if (properties.syncOnStartup) Thread.ofVirtual().name("market-startup-sync").start { collectMarket() }
    }

    private fun collectPortfolio() {
        val synced = try {
            portfolio.syncAll()
        } catch (e: BrokerException) {
            log.error("Daily snapshot failed: {}", e.message)
            return
        } catch (e: Exception) {
            log.error("Daily snapshot failed", e)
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

    private fun collectMarket() {
        try {
            market.sync()
        } catch (e: Exception) {
            log.error("Market data sync failed", e)
        }
    }

    private companion object { val log = LoggerFactory.getLogger(DailyCollectionJob::class.java) }
}
```

`MarketDataSync.sync()` already logs the saved count and each warning; the job does not repeat them.

In `app/src/main/resources/application.yml` add under `invest:` after the `telegram:` block:

```yaml
  market:
    moex-base-url: https://iss.moex.com
    cbr-base-url: https://www.cbr.ru
    sync-on-startup: true
```

Do not add DEBUG logging for `org.springframework.web.client` or `jdk.httpclient`; keep the `NettyClientHandler`
INFO pin.

- [ ] **Step 4: Run the whole build**

Run (Colima running): `./gradlew build`
Expected: BUILD SUCCESSFUL; all modules' tests pass, including the three `DailyCollectionIntegrationTest` tests,
`InvestApplicationTest`, `TelegramWiringTest`. The log of the failure test contains
`Market data sync failed` with `IllegalStateException: unexpected ISS answer`; that is expected.

If a context fails with `NoUniqueBeanDefinitionException` for `MoexPort` or `CbrPort`, the fake beans lost `@Primary`.
If it fails with `No qualifying bean of type 'JdbcClient'`, add `implementation("org.springframework.boot:spring-boot-starter-jdbc")`
to `storage/build.gradle.kts` (Task 9 fallback) and rerun.

- [ ] **Step 5: Commit**

```bash
git add app/build.gradle.kts \
  app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt \
  app/src/main/kotlin/ru/enzolu/invest/config/MarketDataConfig.kt \
  app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt \
  app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt \
  app/src/main/kotlin/ru/enzolu/invest/schedule/DailyCollectionJob.kt \
  app/src/main/resources/application.yml \
  app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt \
  app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt \
  app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt \
  app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt
git commit -m "Wire market data, daily collection job and startup sync"
```

(`git rm` in Steps 1 and 3 already staged both deletions.)

---

### Task 19: Docs, rules and the live check

**Files:**
- Modify: `README.md`
- Modify: `CLAUDE.md`
- Create: `.claude/rules/market-data.md`
- Modify: `.claude/rules/testing.md`

**Interfaces:**
- Consumes: everything above; no code changes in this task except fixes found by the live check.
- Produces: user docs (Russian) and AI docs (English) that match the code.

- [ ] **Step 1: Update `README.md` (Russian)**

Replace the section `## Что умеет бот сейчас` with:

```markdown
## Что умеет бот сейчас

- `/portfolio` — портфель по всем открытым счетам: стоимость, деньги, позиции с долями и проверкой сходимости
  с итогом брокера. К каждой позиции — прибыль/убыток, изменение за день, для облигаций доходность к погашению
  или оферте и дюрация. Ниже — структура по классам активов и отраслям, доходность (XIRR, TWR, сравнение
  с MCFTR), купоны, дивиденды, комиссии и налоги, зафиксированный результат, ближайшие купоны и погашения,
  чувствительность облигаций к ставке, упущенный доход свободных денег по ключевой ставке.
  Заодно сохраняет снимок дня. Если T-Invest недоступен или ответил ошибкой — показывает последний сохранённый
  снимок и причину.
- `/market` — рынок: индексы Мосбиржи (закрытие основной сессии), ключевая ставка, курсы ЦБ, кривая ОФЗ.
  Показывает данные последнего сбора; устаревшие значения помечены датой.
- `/help` — список команд.
- По будням в 19:05 МСК бот сохраняет снимок портфеля, синхронизирует операции и загружает рыночные данные
  (Мосбиржа, ЦБ). При первом запуске он загружает историю примерно за 400 дней — это занимает несколько минут.

Источники рыночных данных — открытые API Мосбиржи (ISS) и Банка России; ключи не нужны.
```

- [ ] **Step 2: Update `CLAUDE.md` (English)**

Replace the `## Modules` table and the line after it with:

```markdown
| Module | Responsibility |
|---|---|
| `domain` | Pure Kotlin value types, model, ports (`BrokerPort`, `MoexPort`, `CbrPort`, repositories). No Spring. |
| `analytics` | Pure deterministic calculations: consistency check, decimal math, XIRR/TWR, bond math, instrument statistics, portfolio metrics. No Spring. |
| `storage` | JPA adapters (portfolio) and `JdbcClient` adapters (market data) for repository ports, Liquibase changelogs, `PostgresTestcontainer` test fixture |
| `broker-tinvest` | Read-only `BrokerPort` over the T-Invest gRPC contract jar and grpc-java. No Spring. |
| `market-data` | Read-only `MoexPort` (MOEX ISS) and `CbrPort` (Bank of Russia) over Spring `RestClient`. No Spring context. |
| `digest` | Collect steps (`PortfolioSync`, `MarketDataSync`), analysis (`PortfolioAnalysis`, `MarketOverview`) and Telegram HTML rendering. No Spring. |
| `telegram` | Bot API client (`RestClient`, long polling), commands, owner-chat whitelist |
| `app` | The only Spring Boot application: wiring, configuration, scheduling, Docker |

Planned modules (spec §5): `llm`, `assistant`.
```

The dependency rules paragraph stays as it is (`market-data` is an adapter: → `domain`).

- [ ] **Step 3: Create `.claude/rules/market-data.md`**

```markdown
# Market data (MOEX ISS, Bank of Russia)

Facts verified against the live services on 2026-11-01. Re-verify before relying on anything not listed here.

## MOEX ISS (`https://iss.moex.com`, no key)

- T-API `classCode` equals the MOEX board: TQBR, TQTF (shares/funds), TQOB, TQCB, TQIR (bonds). Indices: board
  `SNDX`, except MCFTR, MOEXIT, MOEXRE on `RTSI`. MOEXTL is discontinued (history ends 2026-03-19).
- Use `iss.meta=off` and `iss.only=<blocks>`; a block is `{"columns": [...], "data": [[...]]}`. Read decimals from
  the JSON literal, never through `Double`.
- History: 100 rows per page; follow `history.cursor` (`INDEX`, `TOTAL`, `PAGESIZE`) with `start=`.
- `LEGALCLOSEPRICE` is the main-session close (null without trades); `CLOSE` of shares includes the evening session.
  Indices use `CLOSE`. Bonds: `ACCINT` per bond, `YIELDCLOSE` percent, `DURATION` days.
- Bond prices are percent of nominal; `bondization.json?limit=unlimited` gives coupons, amortizations, offers;
  face unit `SUR` means RUB; the redemption at maturity has `data_source=maturity`; future floater coupons have
  `value` null.
- G-curve: `/iss/engines/stock/zcyc.json`, block `yearyields`; several `tradetime`s per day, keep the latest; empty
  on weekends.
- `/iss/securities/{SECID}/dividends.json` is not served; dividends come from T-API (plan 4).
- Column lists go into the URI template text, not variables: ISS needs literal commas.

## Bank of Russia (`https://www.cbr.ru`, no key)

- Daily rates: `GET /scripts/XML_daily.asp?date_req=dd/MM/yyyy`, windows-1251 XML, comma decimals, `VunitRate` is RUB
  per one unit. On a non-working day the answer is dated by the rates in effect. Put the date into the template text:
  as a URI variable its slashes are encoded.
- Key rate: SOAP 1.1 `POST /DailyInfoWebServ/DailyInfo.asmx`, `SOAPAction: "http://web.cbr.ru/KeyRateXML"`; rows
  `<KR><DT>…</DT><Rate>…</Rate></KR>` newest first.
- Parse XML from raw bytes with DOCTYPE declarations disallowed.

## Rules

- Responses are untrusted: parse into typed values; never echo raw text to Telegram without `escapeHtml`.
- Every adapter failure is a `MarketDataException`; `MarketDataSync` turns it into a warning, one source failing never
  fails the run.
- Tests use `MockRestServiceServer` with trimmed recorded responses; nothing in tests calls the live services.
```

- [ ] **Step 4: Update `.claude/rules/testing.md`**

Replace the bullet starting `- HTTP adapters:` with:

```markdown
- HTTP adapters (Telegram, MOEX ISS, CBR): `MockRestServiceServer` bound to the `RestClient.Builder`, with trimmed
  recorded real responses.
```

Replace the bullet starting `- App-level tests set` with:

```markdown
- App-level tests set `invest.tinvest.token=test-token`, `invest.telegram.enabled=false` (unless they test Telegram
  wiring) and `invest.market.sync-on-startup=false`; tests that run collection replace `BrokerPort`, `MoexPort`,
  `CbrPort` with `@Primary` fakes. Nothing in tests calls T-Invest, Telegram, MOEX or CBR.
```

- [ ] **Step 5: Run the whole build**

Run (Colima running): `./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit the docs**

```bash
git add README.md CLAUDE.md .claude/rules/market-data.md .claude/rules/testing.md
git commit -m "Document market data, /market and the extended /portfolio"
```

- [ ] **Step 7: Live check (needs the owner)**

1. Build and start: `./gradlew :app:bootJar && docker compose up -d --build`.
2. Wait for the startup backfill: `docker compose logs -f app | grep -m1 "Market data synced"`. Expected:
   `Market data synced: <N> bars, 0 warnings` within a few minutes. Any warning names the source and secid: fix the
   cause or record why it is expected.
3. Ask the owner to send `/market`. Check against the sources: IMOEX close against moex.com for the shown date, the
   key rate against cbr.ru, the USD rate against cbr.ru, the 1-year G-curve point against moex.com.
4. Ask the owner to send `/portfolio`. Check: no «Метрики недоступны»; bond YTM lines have no MOEX mismatch warning
   (or the mismatch is explained); the coupon events match the bond pages on moex.com; the owner confirms the
   allocation and income lines look right.
5. Deviation 10: on a weekday after 19:05 MSK, `docker compose logs app | grep "Market data synced"` shows the evening
   run, and `/market` shows today's IMOEX close without a date note. If the evening run did not get today's row, move
   the cron later (e.g. `0 30 19 * * MON-FRI`) in `DailyCollectionJob`, record the verified time in
   `.claude/rules/market-data.md`, rerun `./gradlew build` and commit both files.

Verified facts from the live check go into `.claude/rules/market-data.md` in the same commit as any fix.
