# Plan 4 — Investment Policy, Instrument Profile, `/check` Implementation Plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Load and validate the owner's investment policy (`config/policy.yaml`), build an automatic instrument
profile (issuer group, sector, factor tags, bond features, qualified-only flag, liquidity, optional rating override),
show policy deviations, factor exposure, the actual commission rate and the policy benchmark in `/portfolio`, and run
the spec §11.4 pro-forma check through a new `/check` what-if command.

**Architecture:** `domain` gets the policy model, `CreditRating`, the instrument profile types and the broker account
type. `digest` parses the YAML files (SnakeYAML, strings only) behind `PolicySource` / `OverridesSource` that re-read
the files on every use. `analytics` gets the pure profile builder, factor tag mapping, policy check, commission
calculator, policy benchmark and pro-forma engine. `broker-tinvest` adds read-only `FindInstrument` and
`GetLastPrices`, account types and qualified/fund fields; `market-data` reads more MOEX description fields.
`PortfolioAnalysis` assembles a `PolicyView` per eligible account; `CheckService` runs the pro-forma for one proposed
trade; `telegram` adds `/check`; `app` wires the config paths and mounts `./config`.

**Tech Stack:** Kotlin 2.3.21, Spring Boot 4.1.2, SnakeYAML (Boot BOM), grpc-java + T-Invest contract 1.51,
Spring `RestClient`, Spring `JdbcClient`/JPA, Liquibase formatted SQL, PostgreSQL 17, JUnit Jupiter 6 + Kotest
assertions, in-process gRPC, `MockRestServiceServer`, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` (§6.4 types, §7.4 portfolio metrics,
§7.5 instrument profile, §8.5 validation outcomes, §11 investment policy, §13.1 commands, §15 data model, §17 errors).
Previous plans: `docs/superpowers/plans/2026-10-29-plan-1-foundation.md`,
`docs/superpowers/plans/2026-10-29-plan-2-tinvest-telegram.md`,
`docs/superpowers/plans/2026-11-01-plan-3-market-data-metrics.md`.

## Global Constraints

- Root package `ru.enzolu.invest`; module packages `ru.enzolu.invest.<module>.<area>` (`market-data` uses
  `ru.enzolu.invest.marketdata.<area>`).
- Kotlin version equals the Boot-managed one (`2.3.21` for Boot `4.1.2`); JDK toolchain `25`. Library versions come
  from the Boot BOM; add nothing to `gradle/libs.versions.toml` except a library alias without a version if a module
  needs SnakeYAML.
- `domain` and `analytics` have no Spring, JPA, gRPC, YAML or serialization dependencies; `digest`, `broker-tinvest`
  and `market-data` have no Spring context.
- Dependency rules: `analytics` → `domain`; adapters (`storage`, `broker-tinvest`, `market-data`) → `domain`;
  `digest` → `domain`, `analytics`; `telegram` → `digest`; only `app` depends on adapters.
- Never `Double`/`Float` for money, prices, yields, rates, shares or policy fractions: YAML scalars are read as strings
  and converted with `BigDecimal(text)`. Fractions are `Ratio` (0.175 = 17.5 %), differences of percentages are `Pp`.
- `BrokerPort` stays read-only: `FindInstrument`, `GetLastPrices`, `GetInstrumentBy`/`ShareBy`/`BondBy`/`EtfBy`
  only; no order, sandbox or other write RPC (stage 1, `.claude/rules/tinvest.md`).
- Every metric that sums operations uses `EXECUTED` operations only.
- Trading dates are Moscow dates (`Instant.moscowDate()`, `MOSCOW`).
- External responses and config files are untrusted input: parse into typed values; dynamic text in bot replies goes
  through `escapeHtml`. Only `BrokerException` messages may appear in replies (`.claude/rules/secrets.md`).
- One source failing never fails a command: the affected facts are absent and a warning is shown (§17). An invalid or
  missing policy never fails `/portfolio`: the «Политика» section says it is not loaded.
- The policy is advisory in stage 1: nothing places orders; `/check` is a what-if calculation.
- Bot output is Russian; code, comments, KDoc, commit messages, AI docs are English; `docs/policy.md` and `README.md`
  are Russian. Display rounding only in rendering code (`RuFormat`).
- Telegram HTML: every tag opens and closes on one line (the splitter cuts at line breaks).
- Tests: JUnit Jupiter + Kotest assertions, names in backticks. Write the failing test first, run it, then implement.
  Persistence tests: `@SpringBootTest(classes = [StorageTestApplication::class])` +
  `@Import(PostgresTestcontainer::class)` + `@Transactional`. App tests set `invest.tinvest.token=test-token`,
  `invest.telegram.enabled=false`, `invest.market.sync-on-startup=false`, `invest.schedule.collection-cron=-`;
  nothing in tests calls MOEX, CBR, T-Invest or Telegram.
- Integration tests need Colima: `colima start`, `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock`,
  `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.
- Commit with explicit paths (`git add <paths>`), never `git add -A`; never commit `.idea/` or `.superpowers/`.
- Commit messages: imperative English subject; end with the attribution lines given in the session's system
  reminder, if any.

## Spec deviations (decided for plan 4)

1. **FactSheet moves to plan 5** with the LLM decision call that consumes it (owner decision 2026-11-09).
2. **Credit ratings come only from `config/instrument-overrides.yaml`** in plan 4: rating research needs web search
   (`llm`/`SearchPort`, plan 5+). Without a rating a bond other than OFZ is «рейтинг неизвестен»: a held one is
   flagged, `/check` BUY is blocked (§7.5 "unknown → no new BUY").
3. **The rating requirement and the credit limits apply to every bond except OFZ** (corporate, subfederal,
   municipal), not only to corporate bonds: §11.2 names `corporate_min_rating`, and the other non-OFZ issuers carry
   credit risk too.
4. **Fund underlying currency is not determined** (no T-API field; §7.5 fallback "FX exposure не определена; no
   block"). `Etf.focus_type` is stored as `fundFocus` and feeds factor tags only; FX exposure stays the plan 3
   allocation by instrument currency.
5. **The profile is computed on read** from stored instruments, MOEX security info, market bars and the overrides
   file, not stored in `instrument.profile` jsonb (same reason as plan 3 deviation 5: no stale copy). Its sources
   refresh weekly through the existing 7-day reference refresh; `/check` refreshes a non-held instrument on demand.
   Each field carries `source` and `asOf`; verification is implied by the source (API = observed, OVERRIDE = owner).
6. **The policy applies per account**, to brokerage and IIS accounts with positions or cash. DFA (digital assets)
   and INVEST_BOX accounts and empty accounts get no policy section. `/check` uses the eligible account with the
   largest total.
7. **`/check` is a new command** (not in §13.1), approved by the owner: a what-if run of the §11.4 pro-forma for one
   trade, without limit overrides (overrides need decision evidence, plan 5). Tactical rules (`min_confidence`,
   `pre_catalyst_buy`, `averaging_down`, `min_days_between_buys`) validate decisions and are enforced in plan 5;
   plan 4 only loads and validates them.
8. **Policy benchmark** = Σ target weight × period return over the TWR period (MCFTR for shares and funds, RGBITR for
   bonds, simple ACT/365 key-rate accrual for cash), without rebalancing; labelled «упрощённый».
9. **Factor tags mapping is a Kotlin object** (`analytics/profile/FactorTags.kt`) shipped with the code instead of a
   resource file: `analytics` reads no files; the owner still never edits it (§7.5). Tags: `banks`,
   `rate_sensitive`, `exporters`, `oil_exporters`.
10. **Concentration scope:** issuer limits skip funds (their MOEX `EMITTER_ID` is the fund manager: GOLD and OBLG
    share 4456) and OFZ; sector limits apply to shares and non-OFZ bonds. Position limits apply to every holding.
11. **Liquidity** uses the MOEX 20-day mean traded value (`InstrumentStats.averageTradedValue20`). Without MOEX
    history (e.g. TRUR@) liquidity is unknown: held → flagged, `/check` BUY → blocked (hard-only limit).
12. **Bond kind flags:** STRUCTURED from MOEX `SECSUBTYPE` «Структурные облигации» or `BOND_TYPE` «Структурная
    облигация»; SECURITIZED (mortgage-backed) from `SECSUBTYPE` «Облигации с ипотечным покрытием» — a separate
    feature, not forbidden by the default policy (verified 2026-11-09).
13. **DFA accounts** (plan 3 carryover): the broker account type is stored; DFA accounts skip the consistency check
    and their positions are labelled «ЦФА» (T-API `InstrumentsService` does not know them).
14. **Holidays in T+1 settlement** (plan 3 carryover) stay weekend-only until the run calendar (T-API
    `TradingSchedules`, plan 5).

## Prerequisites

- Plans 1–3 merged on `main`; `./gradlew build` green (295 tests on 2026-11-09).
- Colima running for storage and app tests.
- Work on a new branch `plan-4-policy-profile` from `main`.
- Execute one task per owner approval. Stop after its verification and wait for the next message before moving on.

## File map

| Area | Files |
|---|---|
| domain | `domain/.../domain/policy/{InvestmentPolicy,CreditRating}.kt`, `domain/.../domain/instrument/{Instrument,InstrumentProfile}.kt`, `domain/.../domain/portfolio/Portfolio.kt`, `domain/.../domain/port/BrokerPort.kt`, `domain/.../domain/market/Bonds.kt` |
| analytics | `analytics/.../analytics/profile/{FactorTags,ProfileBuilder}.kt`, `.../policy/{PortfolioState,PolicyCheck,ProForma}.kt`, `.../portfolio/CommissionStats.kt`, `.../returns/PolicyBenchmark.kt` |
| storage | changesets `013`–`015`, account / instrument / security-info adapters |
| broker-tinvest | `TinvestBroker.kt`, `InstrumentMapping.kt`, account mapping |
| market-data | `MoexIssClient.kt` (description fields) |
| digest | `.../digest/policy/{PolicyParser,OverridesParser}.kt`, `.../analysis/{PortfolioAnalysis,PortfolioStates}.kt`, `.../collect/{PortfolioSync,MarketDataSync}.kt`, `.../check/{CheckModel,CheckParser,CheckService,CheckRenderer}.kt`, `.../render/{PortfolioReport,PortfolioRenderer,Labels}.kt` |
| telegram | `CheckCommand.kt`, `CommandRouter.kt` |
| app | `config/{InvestProperties,DigestConfig,TelegramConfig}.kt`, `application.yml`, `docker-compose.yml`, test resources |
| config | `config/policy.yaml`, `config/instrument-overrides.yaml` |
| docs | `docs/policy.md` (Russian), `README.md`, `CLAUDE.md`, `.claude/rules/{policy,market-data,tinvest,testing}.md` |

---

### Task 1: Policy domain and `CreditRating`

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicy.kt`
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/policy/CreditRating.kt`
- Test: `domain/src/test/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicyTest.kt`

**Interfaces:**
- Consumes: existing `ru.enzolu.invest.domain.money.Ratio` and `CurrencyCode`.
- Produces: the declarations below under `ru.enzolu.invest.domain.policy`: enums `PolicyStatus`, `RiskProfile`, `AssetClass`, `TradeSide`, `Confidence`, `FactorTag`, `BondFeature`, `ThesisReviewEvent`, `RebalancingMethod`, `RebalancingTrigger`; data classes `Band`, `LimitLevels`, `Contributions`, `Rebalancing`, `Strategic`, `LiquidityLimits`, `CreditLimits`, `Limits`, `StagedBuying`, `PreCatalystBuy`, `AveragingDown`, `Tactical`, `Universe`, `InvestmentPolicy`; and `CreditRating.parse(String): CreditRating?`, `CreditRating.SCALE`, comparison by quality.

- [ ] **Step 1: Write the failing tests**

Create `domain/src/test/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicyTest.kt`:

```kotlin
package ru.enzolu.invest.domain.policy

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class InvestmentPolicyTest {

    @Test
    fun `credit ratings normalize agency prefixes and suffixes`() {
        listOf("A-", "ruA-", "A-(RU)", "A-.ru", "A-|ru|").map(CreditRating::parse).distinct() shouldBe
            listOf(CreditRating.parse("A-"))
        CreditRating.parse(" aa+ ") shouldBe CreditRating.parse("AA+")
        CreditRating.parse(" ruAAA ") shouldBe CreditRating.parse("AAA")
        CreditRating.parse("ruA-(RU)") shouldBe null
        CreditRating.parse("A-(ra)") shouldBe null
        CreditRating.parse("not a rating") shouldBe null
        CreditRating.parse("AAA+") shouldBe null
    }

    @Test
    fun `credit ratings compare by common letter scale`() {
        (CreditRating.parse("AAA")!! > CreditRating.parse("A")!!) shouldBe true
        (CreditRating.parse("BBB-")!! > CreditRating.parse("BB+")!!) shouldBe true
        (CreditRating.parse("D")!! < CreditRating.parse("RD")!!) shouldBe true
        CreditRating.SCALE shouldBe listOf(
            "AAA", "AA+", "AA", "AA-", "A+", "A", "A-", "BBB+", "BBB", "BBB-",
            "BB+", "BB", "BB-", "B+", "B", "B-", "CCC+", "CCC", "CCC-", "CC", "C", "RD", "SD", "D",
        )
    }

    @Test
    fun `bands and limits reject invalid levels`() {
        shouldThrow<IllegalArgumentException> { Band(Ratio(BigDecimal("1.01")), Ratio.ZERO) }
        shouldThrow<IllegalArgumentException> { Band(Ratio.ZERO, Ratio(BigDecimal("-0.01"))) }
        shouldThrow<IllegalArgumentException> { LimitLevels(Ratio.ZERO, Ratio(BigDecimal("0.5"))) }
        shouldThrow<IllegalArgumentException> { LimitLevels(Ratio(BigDecimal("0.6")), Ratio(BigDecimal("0.5"))) }
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :domain:test --tests 'ru.enzolu.invest.domain.policy.InvestmentPolicyTest'`
Expected: FAIL — compilation errors because `CreditRating`, `Band`, and `LimitLevels` do not exist.

- [ ] **Step 3: Add policy declarations**

Create `domain/src/main/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicy.kt`:

```kotlin
package ru.enzolu.invest.domain.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio

// BondFeature is policy vocabulary; it is intentionally separate from the smaller T-API BondFlag set.
enum class PolicyStatus { DRAFT, APPROVED }
enum class RiskProfile { CONSERVATIVE, MODERATE, AGGRESSIVE }
enum class AssetClass { SHARES, BONDS, FUNDS, CASH }
enum class TradeSide { BUY, SELL }
enum class Confidence { LOW, MEDIUM, HIGH }
enum class FactorTag(val key: String) {
    BANKS("banks"), RATE_SENSITIVE("rate_sensitive"), EXPORTERS("exporters"), OIL_EXPORTERS("oil_exporters"),
}
enum class BondFeature(val key: String) {
    FLOATING("floating"), AMORTIZING("amortizing"), PERPETUAL("perpetual"), SUBORDINATED("subordinated"),
    STRUCTURED("structured"), SECURITIZED("securitized"), DEFAULTED("defaulted"),
}
enum class ThesisReviewEvent(val key: String) {
    REPORT("report"), DIVIDEND_CHANGE("dividend_change"), INVALIDATION("invalidation"), REVIEW_DUE("review_due"),
}
enum class RebalancingMethod { CONTRIBUTIONS_FIRST }
enum class RebalancingTrigger { BAND_BREACH }

data class Band(val target: Ratio, val band: Ratio) {
    init {
        require(target >= Ratio.ZERO && target <= Ratio(BigDecimal.ONE))
        require(band >= Ratio.ZERO)
    }
}

data class LimitLevels(val soft: Ratio, val hard: Ratio) {
    init {
        require(soft > Ratio.ZERO && soft <= hard && hard <= Ratio(BigDecimal.ONE))
    }
}

data class Contributions(val monthlyRub: BigDecimal, val dayOfMonth: Int)
data class Rebalancing(val method: RebalancingMethod, val trigger: RebalancingTrigger)
data class Strategic(
    val horizonYears: Int,
    val riskProfile: RiskProfile,
    val contributions: Contributions,
    val allocation: Map<AssetClass, Band>,
    val maxDrawdownAlert: Ratio,
    val rebalancing: Rebalancing,
)
data class LiquidityLimits(val sharesMinAvgDailyValueRub: BigDecimal, val bondsMinAvgDailyValueRub: BigDecimal)
data class CreditLimits(
    val corporateMinRating: CreditRating,
    val forbidden: Set<BondFeature>,
    val maxFloaterShareOfBonds: Ratio,
    val maxCorporateIssuerShare: Ratio,
)
data class Limits(
    val positionShare: LimitLevels,
    val issuerShare: LimitLevels,
    val sectorShare: LimitLevels,
    val factorShare: Map<FactorTag, LimitLevels>,
    val trancheShareOfCash: LimitLevels,
    val minCashShareAfterPlan: Ratio,
    val liquidity: LiquidityLimits,
    val credit: CreditLimits,
    val commissionRate: Ratio,
)
data class StagedBuying(val tranches: Int, val minDaysBetweenBuys: Int)
data class PreCatalystBuy(val allowed: Boolean, val minConfidence: Confidence)
data class AveragingDown(
    val allowed: Boolean,
    val minLossFromAvgPrice: Ratio,
    val thesisConfirmedWithinDays: Int,
    val maxTimesPerPosition: Int,
)
data class Tactical(
    val minConfidence: Map<TradeSide, Confidence>,
    val stagedBuying: StagedBuying,
    val buyOnDipsDrawdownFrom20dHigh: Ratio,
    val preCatalystBuy: PreCatalystBuy,
    val averagingDown: AveragingDown,
    val thesisReviewOn: Set<ThesisReviewEvent>,
)
data class Universe(
    val qualifiedInvestor: Boolean,
    val shares: String,
    val bonds: Set<String>,
    val funds: Boolean,
    val currencies: Set<CurrencyCode>,
    val maxNewCandidatesPerWeek: Int,
    val maxNewIdeasPerDigest: Int,
    val candidateCooldownDays: Int,
    val exclude: Set<String>,
)
data class InvestmentPolicy(
    val status: PolicyStatus,
    val strategic: Strategic,
    val limits: Limits,
    val tactical: Tactical,
    val universe: Universe,
    val rules: List<String>,
)
```

Create `domain/src/main/kotlin/ru/enzolu/invest/domain/policy/CreditRating.kt`:

```kotlin
package ru.enzolu.invest.domain.policy

import java.util.Locale

/** Normalized agency rating on the common letter scale; higher compares greater. */
class CreditRating private constructor(val grade: String) : Comparable<CreditRating> {

    override fun compareTo(other: CreditRating): Int = SCALE.indexOf(other.grade).compareTo(SCALE.indexOf(grade))
    override fun equals(other: Any?): Boolean = other is CreditRating && grade == other.grade
    override fun hashCode(): Int = grade.hashCode()
    override fun toString(): String = grade

    companion object {
        /** Scale best to worst. */
        val SCALE: List<String> = listOf(
            "AAA", "AA+", "AA", "AA-", "A+", "A", "A-", "BBB+", "BBB", "BBB-",
            "BB+", "BB", "BB-", "B+", "B", "B-", "CCC+", "CCC", "CCC-", "CC", "C", "RD", "SD", "D",
        )

        /** Accepts A-, ruA-, A-(RU), A-.ru and A-|ru|, case-insensitive, with surrounding spaces. */
        fun parse(text: String): CreditRating? {
            var normalized = text.trim().uppercase(Locale.ROOT)
            val prefix = normalized.startsWith("RU")
            val suffix = listOf("(RU)", ".RU", "|RU|").firstOrNull(normalized::endsWith)
            if (prefix && suffix != null) return null
            normalized = when {
                prefix -> normalized.drop(2)
                suffix != null -> normalized.dropLast(suffix.length)
                else -> normalized
            }
            val grade = SCALE.firstOrNull { it == normalized } ?: return null
            return CreditRating(grade)
        }
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :domain:test --tests 'ru.enzolu.invest.domain.policy.InvestmentPolicyTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicy.kt domain/src/main/kotlin/ru/enzolu/invest/domain/policy/CreditRating.kt domain/src/test/kotlin/ru/enzolu/invest/domain/policy/InvestmentPolicyTest.kt
git commit -m "Add investment policy domain types and credit ratings"
```

---

### Task 2: Policy YAML parser, file source, default policy, Russian reference

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/policy/PolicyParser.kt`
- Modify: `digest/build.gradle.kts`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/policy/PolicyParserTest.kt`
- Create: `config/policy.yaml`
- Create: `docs/policy.md`

**Interfaces:**
- Consumes: Task 1's `InvestmentPolicy` and all types in `ru.enzolu.invest.domain.policy`; SnakeYAML `SafeConstructor` managed by Spring Boot BOM.
- Produces in `ru.enzolu.invest.digest.policy`: `sealed interface PolicyLoad { data class Loaded(val policy: InvestmentPolicy); data class Missing(val path: String); data class Invalid(val errors: List<String>) }`; `object PolicyParser { fun parse(yaml: String): PolicyLoad }`; `fun interface PolicySource { fun load(): PolicyLoad }`; `class FilePolicySource(private val path: Path) : PolicySource`, re-reading file on every load. Parsing uses a resolver with no implicit scalar resolvers; all YAML values stay strings until exact conversion. Reject unknown keys; accumulate Russian path-specific validation errors. All ratio values must be in `[0, 1]`; enforce `0 < soft <= hard`, four allocation targets sum exactly to 1, all four classes are present, factor/feature tokens match enum keys, currencies are three letters, and meaningful integer fields are positive.

- [ ] **Step 1: Write the failing tests**

Create `digest/src/test/kotlin/ru/enzolu/invest/digest/policy/PolicyParserTest.kt`:

```kotlin
package ru.enzolu.invest.digest.policy

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PolicyParserTest {

    @Test
    fun `parses decimal scalars as exact values and builds all four asset classes`() {
        val result = PolicyParser.parse(VALID)
        result.shouldBeInstanceOf<PolicyLoad.Loaded>().policy.let { policy ->
            policy.status.name shouldBe "DRAFT"
            policy.strategic.allocation.keys shouldBe ru.enzolu.invest.domain.policy.AssetClass.entries.toSet()
            policy.limits.commissionRate.value.toPlainString() shouldBe "0.000400000000"
            policy.limits.positionShare.soft.value.toPlainString() shouldBe "0.080000000000"
            policy.rules shouldBe listOf("Не усреднять без нового повода")
        }
    }

    @Test
    fun `collects path errors and rejects unknown keys`() {
        val invalid = PolicyParser.parse(VALID.replace("soft: 0.08", "soft: 0.15")
            .replace("risk_profile: moderate", "risk_profile: moderate\n  typo: true"))
        val errors = invalid.shouldBeInstanceOf<PolicyLoad.Invalid>().errors
        errors.any { it.contains("strategic.typo") } shouldBe true
        errors.any { it.contains("limits.position_share") } shouldBe true
    }

    @Test
    fun `file source re-reads changes and reports missing path`(@TempDir directory: Path) {
        val path = directory.resolve("policy.yaml")
        FilePolicySource(path).load() shouldBe PolicyLoad.Missing(path.toString())
        Files.writeString(path, VALID)
        (FilePolicySource(path).load() as PolicyLoad.Loaded).policy.status.name shouldBe "DRAFT"
        Files.writeString(path, VALID.replace("status: draft", "status: approved"))
        (FilePolicySource(path).load() as PolicyLoad.Loaded).policy.status.name shouldBe "APPROVED"
    }

    companion object {
        private val VALID = """
            status: draft
            strategic:
              horizon_years: 5
              risk_profile: moderate
              contributions: { monthly_rub: 10000, day_of_month: 10 }
              allocation:
                shares: { target: 0.50, band: 0.10 }
                bonds: { target: 0.30, band: 0.10 }
                funds: { target: 0.10, band: 0.05 }
                cash: { target: 0.10, band: 0.05 }
              max_drawdown_alert: 0.15
              rebalancing: { method: contributions_first, trigger: band_breach }
            limits:
              position_share: { soft: 0.08, hard: 0.12 }
              issuer_share: { soft: 0.12, hard: 0.18 }
              sector_share: { soft: 0.25, hard: 0.35 }
              factor_share: { banks: { soft: 0.20, hard: 0.30 } }
              tranche_share_of_cash: { soft: 0.10, hard: 0.20 }
              min_cash_share_after_plan: 0.05
              liquidity: { shares_min_avg_daily_value_rub: 10000000, bonds_min_avg_daily_value_rub: 1000000 }
              credit:
                corporate_min_rating: A-
                forbidden: [subordinated, perpetual, structured, defaulted]
                max_floater_share_of_bonds: 0.30
                max_corporate_issuer_share: 0.05
              commission_rate: 0.0004
            tactical:
              min_confidence: { BUY: medium, SELL: medium }
              staged_buying: { tranches: 3, min_days_between_buys: 5 }
              buy_on_dips: { drawdown_from_20d_high: 0.05 }
              pre_catalyst_buy: { allowed: true, min_confidence: high }
              averaging_down:
                allowed: true
                min_loss_from_avg_price: 0.10
                thesis_confirmed_within_days: 30
                max_times_per_position: 2
              thesis_review: { on: [report, dividend_change, invalidation, review_due] }
            universe:
              qualified_investor: false
              shares: MOEXBMI
              bonds: [ofz, corporate]
              funds: true
              currencies: [RUB]
              max_new_candidates_per_week: 5
              max_new_ideas_per_digest: 2
              candidate_cooldown_days: 60
              exclude: []
            rules: ["Не усреднять без нового повода"]
        """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.policy.PolicyParserTest'`
Expected: compilation FAILURE — `PolicyParser`, `PolicyLoad`, and `FilePolicySource` are unresolved.

- [ ] **Step 3: Add SnakeYAML and implement policy loading**

In `digest/build.gradle.kts`, add inside `dependencies`:

```kotlin
implementation("org.yaml:snakeyaml")
```

Create `digest/src/main/kotlin/ru/enzolu/invest/digest/policy/PolicyParser.kt`:

```kotlin
package ru.enzolu.invest.digest.policy

import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.AveragingDown
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.Contributions
import ru.enzolu.invest.domain.policy.CreditLimits
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.LimitLevels
import ru.enzolu.invest.domain.policy.Limits
import ru.enzolu.invest.domain.policy.LiquidityLimits
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.PreCatalystBuy
import ru.enzolu.invest.domain.policy.Rebalancing
import ru.enzolu.invest.domain.policy.RebalancingMethod
import ru.enzolu.invest.domain.policy.RebalancingTrigger
import ru.enzolu.invest.domain.policy.RiskProfile
import ru.enzolu.invest.domain.policy.StagedBuying
import ru.enzolu.invest.domain.policy.Strategic
import ru.enzolu.invest.domain.policy.Tactical
import ru.enzolu.invest.domain.policy.ThesisReviewEvent
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.policy.Universe

sealed interface PolicyLoad {
    data class Loaded(val policy: InvestmentPolicy) : PolicyLoad
    data class Missing(val path: String) : PolicyLoad
    data class Invalid(val errors: List<String>) : PolicyLoad
}

fun interface PolicySource { fun load(): PolicyLoad }

class FilePolicySource(private val path: Path) : PolicySource {
    override fun load(): PolicyLoad = if (!Files.exists(path)) {
        PolicyLoad.Missing(path.toString())
    } else {
        try {
            PolicyParser.parse(Files.readString(path))
        } catch (_: Exception) {
            PolicyLoad.Invalid(listOf("Не удалось прочитать файл политики: ${path.fileName}"))
        }
    }
}

object PolicyParser {
    fun parse(yaml: String): PolicyLoad {
        val r = PolicyReader()
        val parsed = try {
            StringYaml.load(yaml)
        } catch (_: Exception) {
            return PolicyLoad.Invalid(listOf("YAML: ошибка синтаксиса"))
        }
        val root = r.obj(parsed, "", setOf("status", "strategic", "limits", "tactical", "universe", "rules"))
        val status = r.enumValue(r.required(root, "status", "status"), "status", PolicyStatus.entries.toTypedArray(), PolicyStatus.DRAFT)

        val strategic = r.obj(r.required(root, "strategic", "strategic"), "strategic",
            setOf("horizon_years", "risk_profile", "contributions", "allocation", "max_drawdown_alert", "rebalancing"))
        val contributionsMap = r.child(strategic, "contributions", "strategic.contributions", setOf("monthly_rub", "day_of_month"))
        val allocationMap = r.child(strategic, "allocation", "strategic.allocation", AssetClass.entries.map { it.name.lowercase() }.toSet())
        val allocation = AssetClass.entries.associateWith { asset ->
            val path = "strategic.allocation.${asset.name.lowercase()}"
            val map = r.obj(r.required(allocationMap, asset.name.lowercase(), path), path, setOf("target", "band"))
            Band(r.ratio(map, "target", "$path.target"), r.ratio(map, "band", "$path.band"))
        }
        val rebalanceMap = r.child(strategic, "rebalancing", "strategic.rebalancing", setOf("method", "trigger"))
        val strategicValue = Strategic(
            horizonYears = r.int(strategic, "horizon_years", "strategic.horizon_years", 1, 1),
            riskProfile = r.enumField(strategic, "risk_profile", "strategic.risk_profile", RiskProfile.entries.toTypedArray(), RiskProfile.MODERATE),
            contributions = Contributions(
                r.decimal(contributionsMap, "monthly_rub", "strategic.contributions.monthly_rub", BigDecimal.ONE, positive = true),
                r.int(contributionsMap, "day_of_month", "strategic.contributions.day_of_month", 1, 1, 31),
            ),
            allocation = allocation,
            maxDrawdownAlert = r.ratio(strategic, "max_drawdown_alert", "strategic.max_drawdown_alert"),
            rebalancing = Rebalancing(
                r.enumField(rebalanceMap, "method", "strategic.rebalancing.method", RebalancingMethod.entries.toTypedArray(), RebalancingMethod.CONTRIBUTIONS_FIRST),
                r.enumField(rebalanceMap, "trigger", "strategic.rebalancing.trigger", RebalancingTrigger.entries.toTypedArray(), RebalancingTrigger.BAND_BREACH),
            ),
        )
        if (allocation.values.fold(BigDecimal.ZERO) { sum, band -> sum + band.target.value }.compareTo(BigDecimal.ONE) != 0) {
            r.error("strategic.allocation: целевые доли должны в сумме равняться 1")
        }

        val limitsMap = r.obj(r.required(root, "limits", "limits"), "limits", setOf(
            "position_share", "issuer_share", "sector_share", "factor_share", "tranche_share_of_cash",
            "min_cash_share_after_plan", "liquidity", "credit", "commission_rate",
        ))
        val levels = { key: String -> r.levels(limitsMap, key, "limits.$key") }
        val factorMap = r.child(limitsMap, "factor_share", "limits.factor_share", FactorTag.entries.map { it.key }.toSet())
        val factorLevels = FactorTag.entries.mapNotNull { tag ->
            if (!factorMap.containsKey(tag.key)) null else tag to r.levels(factorMap, tag.key, "limits.factor_share.${tag.key}")
        }.toMap()
        val liquidityMap = r.child(limitsMap, "liquidity", "limits.liquidity", setOf("shares_min_avg_daily_value_rub", "bonds_min_avg_daily_value_rub"))
        val creditMap = r.child(limitsMap, "credit", "limits.credit", setOf(
            "corporate_min_rating", "forbidden", "max_floater_share_of_bonds", "max_corporate_issuer_share",
        ))
        val minRatingText = r.text(creditMap, "corporate_min_rating", "limits.credit.corporate_min_rating", "A-")
        val minRating = CreditRating.parse(minRatingText) ?: CreditRating.parse("A-")!!.also {
            r.error("limits.credit.corporate_min_rating: неизвестный рейтинг '$minRatingText'")
        }
        val forbidden = r.enumSet(creditMap, "forbidden", "limits.credit.forbidden", BondFeature.entries.toTypedArray())
        val limitsValue = Limits(
            positionShare = levels("position_share"), issuerShare = levels("issuer_share"), sectorShare = levels("sector_share"),
            factorShare = factorLevels, trancheShareOfCash = levels("tranche_share_of_cash"),
            minCashShareAfterPlan = r.ratio(limitsMap, "min_cash_share_after_plan", "limits.min_cash_share_after_plan"),
            liquidity = LiquidityLimits(
                r.decimal(liquidityMap, "shares_min_avg_daily_value_rub", "limits.liquidity.shares_min_avg_daily_value_rub", BigDecimal.ONE, positive = true),
                r.decimal(liquidityMap, "bonds_min_avg_daily_value_rub", "limits.liquidity.bonds_min_avg_daily_value_rub", BigDecimal.ONE, positive = true),
            ),
            credit = CreditLimits(
                minRating, forbidden,
                r.ratio(creditMap, "max_floater_share_of_bonds", "limits.credit.max_floater_share_of_bonds"),
                r.ratio(creditMap, "max_corporate_issuer_share", "limits.credit.max_corporate_issuer_share"),
            ),
            commissionRate = r.ratio(limitsMap, "commission_rate", "limits.commission_rate"),
        )

        val tacticalMap = r.obj(r.required(root, "tactical", "tactical"), "tactical", setOf(
            "min_confidence", "staged_buying", "buy_on_dips", "pre_catalyst_buy", "averaging_down", "thesis_review",
        ))
        val confidenceMap = r.child(tacticalMap, "min_confidence", "tactical.min_confidence", setOf("BUY", "SELL"))
        val minConfidence = TradeSide.entries.associateWith { side ->
            r.enumValue(r.required(confidenceMap, side.name, "tactical.min_confidence.${side.name}"),
                "tactical.min_confidence.${side.name}", Confidence.entries.toTypedArray(), Confidence.MEDIUM)
        }
        val stagedMap = r.child(tacticalMap, "staged_buying", "tactical.staged_buying", setOf("tranches", "min_days_between_buys"))
        val dipsMap = r.child(tacticalMap, "buy_on_dips", "tactical.buy_on_dips", setOf("drawdown_from_20d_high"))
        val catalystMap = r.child(tacticalMap, "pre_catalyst_buy", "tactical.pre_catalyst_buy", setOf("allowed", "min_confidence"))
        val averagingMap = r.child(tacticalMap, "averaging_down", "tactical.averaging_down", setOf(
            "allowed", "min_loss_from_avg_price", "thesis_confirmed_within_days", "max_times_per_position",
        ))
        val thesisMap = r.child(tacticalMap, "thesis_review", "tactical.thesis_review", setOf("on"))
        val tacticalValue = Tactical(
            minConfidence,
            StagedBuying(
                r.int(stagedMap, "tranches", "tactical.staged_buying.tranches", 1, 1),
                r.int(stagedMap, "min_days_between_buys", "tactical.staged_buying.min_days_between_buys", 1, 1),
            ),
            r.ratio(dipsMap, "drawdown_from_20d_high", "tactical.buy_on_dips.drawdown_from_20d_high"),
            PreCatalystBuy(
                r.bool(catalystMap, "allowed", "tactical.pre_catalyst_buy.allowed", false),
                r.enumField(catalystMap, "min_confidence", "tactical.pre_catalyst_buy.min_confidence", Confidence.entries.toTypedArray(), Confidence.HIGH),
            ),
            AveragingDown(
                r.bool(averagingMap, "allowed", "tactical.averaging_down.allowed", false),
                r.ratio(averagingMap, "min_loss_from_avg_price", "tactical.averaging_down.min_loss_from_avg_price"),
                r.int(averagingMap, "thesis_confirmed_within_days", "tactical.averaging_down.thesis_confirmed_within_days", 1, 1),
                r.int(averagingMap, "max_times_per_position", "tactical.averaging_down.max_times_per_position", 1, 1),
            ),
            r.enumSet(thesisMap, "on", "tactical.thesis_review.on", ThesisReviewEvent.entries.toTypedArray()),
        )

        val universeMap = r.obj(r.required(root, "universe", "universe"), "universe", setOf(
            "qualified_investor", "shares", "bonds", "funds", "currencies", "max_new_candidates_per_week",
            "max_new_ideas_per_digest", "candidate_cooldown_days", "exclude",
        ))
        val universeValue = Universe(
            r.bool(universeMap, "qualified_investor", "universe.qualified_investor", false),
            r.text(universeMap, "shares", "universe.shares", "MOEXBMI"),
            r.stringSet(universeMap, "bonds", "universe.bonds"),
            r.bool(universeMap, "funds", "universe.funds", false),
            r.currencySet(universeMap, "currencies", "universe.currencies"),
            r.int(universeMap, "max_new_candidates_per_week", "universe.max_new_candidates_per_week", 1, 1),
            r.int(universeMap, "max_new_ideas_per_digest", "universe.max_new_ideas_per_digest", 1, 1),
            r.int(universeMap, "candidate_cooldown_days", "universe.candidate_cooldown_days", 1, 1),
            r.stringSet(universeMap, "exclude", "universe.exclude", optional = true),
        )
        val rules = r.stringList(r.required(root, "rules", "rules"), "rules")
        if (r.errors.isNotEmpty()) return PolicyLoad.Invalid(r.errors.toList())
        return PolicyLoad.Loaded(InvestmentPolicy(status, strategicValue, limitsValue, tacticalValue, universeValue, rules))
    }
}

internal object StringYaml {
    private class StringOnlyResolver : Resolver() {
        override fun addImplicitResolvers() = Unit
    }

    fun load(source: String): Any? {
        val options = LoaderOptions().apply { isAllowDuplicateKeys = false; maxAliasesForCollections = 0 }
        val dumper = DumperOptions()
        val yaml = Yaml(SafeConstructor(options), Representer(dumper), dumper, options, StringOnlyResolver())
        return yaml.load<Any?>(source)
    }
}

private class PolicyReader {
    val errors = mutableListOf<String>()

    fun error(message: String) { errors += message }

    fun obj(value: Any?, path: String, keys: Set<String>): Map<String, Any?> {
        if (value !is Map<*, *>) {
            error("${path.ifEmpty { "policy" }}: ожидается объект")
            return emptyMap()
        }
        val result = linkedMapOf<String, Any?>()
        value.forEach { (key, child) ->
            if (key !is String) error("${path.ifEmpty { "policy" }}: ключ должен быть строкой")
            else if (key !in keys) error("${join(path, key)}: неизвестный параметр")
            else result[key] = child
        }
        return result
    }

    fun child(parent: Map<String, Any?>, key: String, path: String, keys: Set<String>): Map<String, Any?> =
        obj(required(parent, key, path), path, keys)

    fun required(parent: Map<String, Any?>, key: String, path: String): Any? {
        if (!parent.containsKey(key)) error("$path: обязательное поле отсутствует")
        return parent[key]
    }

    fun text(parent: Map<String, Any?>, key: String, path: String, fallback: String): String =
        textValue(required(parent, key, path), path, fallback)

    private fun textValue(value: Any?, path: String, fallback: String): String =
        if (value is String) value else fallback.also { error("$path: ожидается строка") }

    fun decimal(
        parent: Map<String, Any?>, key: String, path: String, fallback: BigDecimal,
        min: BigDecimal? = null, max: BigDecimal? = null, positive: Boolean = false,
    ): BigDecimal {
        val raw = required(parent, key, path)
        val value = if (raw is String) runCatching { BigDecimal(raw) }.getOrNull() else null
        if (value == null) return fallback.also { error("$path: ожидается десятичное число") }
        if (positive && value.signum() <= 0 || min != null && value < min || max != null && value > max) {
            error("$path: значение вне допустимого диапазона")
            return fallback
        }
        return value
    }

    fun ratio(parent: Map<String, Any?>, key: String, path: String): Ratio =
        Ratio(decimal(parent, key, path, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE))

    fun int(parent: Map<String, Any?>, key: String, path: String, fallback: Int, min: Int, max: Int = Int.MAX_VALUE): Int {
        val raw = required(parent, key, path)
        val value = if (raw is String) raw.toIntOrNull() else null
        if (value == null) return fallback.also { error("$path: ожидается целое число") }
        if (value !in min..max) return fallback.also { error("$path: значение вне допустимого диапазона") }
        return value
    }

    fun bool(parent: Map<String, Any?>, key: String, path: String, fallback: Boolean): Boolean {
        val raw = required(parent, key, path)
        return when (raw) {
            "true" -> true
            "false" -> false
            else -> fallback.also { error("$path: ожидается true или false") }
        }
    }

    fun <T : Enum<T>> enumField(parent: Map<String, Any?>, key: String, path: String, values: Array<T>, fallback: T): T =
        enumValue(required(parent, key, path), path, values, fallback)

    fun <T : Enum<T>> enumValue(value: Any?, path: String, values: Array<T>, fallback: T): T {
        val raw = value as? String
        val parsed = raw?.let { text -> values.firstOrNull { it.name.equals(text, ignoreCase = true) } }
        return parsed ?: fallback.also { error("$path: неизвестное значение '$raw'") }
    }

    fun levels(parent: Map<String, Any?>, key: String, path: String): LimitLevels {
        val map = child(parent, key, path, setOf("soft", "hard"))
        val soft = ratio(map, "soft", "$path.soft")
        val hard = ratio(map, "hard", "$path.hard")
        if (soft <= Ratio.ZERO || soft > hard) error("$path: требуется 0 < soft <= hard <= 1")
        return if (soft <= Ratio.ZERO || soft > hard) LimitLevels(Ratio(BigDecimal("0.01")), Ratio(BigDecimal("0.01")))
        else LimitLevels(soft, hard)
    }

    fun <T : Enum<T>> enumSet(parent: Map<String, Any?>, key: String, path: String, values: Array<T>): Set<T> {
        val raw = required(parent, key, path)
        if (raw !is List<*>) return emptySet<T>().also { error("$path: ожидается список") }
        return raw.mapIndexedNotNull { index, item -> enumValue(item, "$path[$index]", values, values.first()) }.toSet()
    }

    fun stringList(raw: Any?, path: String): List<String> {
        if (raw !is List<*>) return emptyList<String>().also { error("$path: ожидается список строк") }
        return raw.mapIndexedNotNull { index, item ->
            if (item is String) item else null.also { error("$path[$index]: ожидается строка") }
        }
    }

    fun stringSet(parent: Map<String, Any?>, key: String, path: String, optional: Boolean = false): Set<String> {
        if (optional && !parent.containsKey(key)) return emptySet()
        return stringList(required(parent, key, path), path).toSet()
    }

    fun currencySet(parent: Map<String, Any?>, key: String, path: String): Set<CurrencyCode> =
        stringList(required(parent, key, path), path).mapIndexedNotNull { index, raw ->
            try { CurrencyCode.of(raw) } catch (_: IllegalArgumentException) {
                error("$path[$index]: требуется код валюты из 3 букв")
                null
            }
        }.toSet()

    private fun join(path: String, child: String) = if (path.isEmpty()) child else "$path.$child"
}
```

Add the complete default file `config/policy.yaml` from spec §11.2, with `status: draft` and all values exactly as printed there:

```yaml
status: draft

strategic:
  horizon_years: 5
  risk_profile: moderate
  contributions: { monthly_rub: 10000, day_of_month: 10 }
  allocation:
    shares: { target: 0.50, band: 0.10 }
    bonds:  { target: 0.30, band: 0.10 }
    funds:  { target: 0.10, band: 0.05 }
    cash:   { target: 0.10, band: 0.05 }
  max_drawdown_alert: 0.15
  rebalancing: { method: contributions_first, trigger: band_breach }

limits:
  position_share:  { soft: 0.08, hard: 0.12 }
  issuer_share:    { soft: 0.12, hard: 0.18 }
  sector_share:    { soft: 0.25, hard: 0.35 }
  factor_share:    { banks: { soft: 0.20, hard: 0.30 } }
  tranche_share_of_cash: { soft: 0.10, hard: 0.20 }
  min_cash_share_after_plan: 0.05
  liquidity:
    shares_min_avg_daily_value_rub: 10000000
    bonds_min_avg_daily_value_rub: 1000000
  credit:
    corporate_min_rating: "A-"
    forbidden: [subordinated, perpetual, structured, defaulted]
    max_floater_share_of_bonds: 0.30
    max_corporate_issuer_share: 0.05
  commission_rate: 0.0004

tactical:
  min_confidence: { BUY: MEDIUM, SELL: MEDIUM }
  staged_buying: { tranches: 3, min_days_between_buys: 5 }
  buy_on_dips: { drawdown_from_20d_high: 0.05 }
  pre_catalyst_buy: { allowed: true, min_confidence: HIGH }
  averaging_down:
    allowed: true
    min_loss_from_avg_price: 0.10
    thesis_confirmed_within_days: 30
    max_times_per_position: 2
  thesis_review: { on: [report, dividend_change, invalidation, review_due] }

universe:
  qualified_investor: false
  shares: MOEXBMI
  bonds: [ofz, corporate]
  funds: true
  currencies: [RUB]
  max_new_candidates_per_week: 5
  max_new_ideas_per_digest: 2
  candidate_cooldown_days: 60
  exclude: []

rules:
  - "Не усреднять убыточные позиции без нового фундаментального повода"
```

Create `docs/policy.md` in Russian. Include this complete field reference so each YAML key is documented:

```markdown
# Инвестиционная политика

`config/policy.yaml` содержит черновые значения из спецификации, а не согласованные рекомендации. При `status: draft` бот явно помечает раздел политики как черновик; проверка структуры и расчёты работают так же, как для утверждённой политики. Файл хранится в Git, монтируется в контейнер только для чтения и перечитывается при каждой загрузке. После правки перезапустите команду, файл перечитается автоматически.

| Путь | Значение |
|---|---|
| `status` | `draft` или `approved`; статус утверждения, не переключатель проверок. |
| `strategic.horizon_years` | Инвестиционный горизонт в годах, положительное целое. |
| `strategic.risk_profile` | `conservative`, `moderate` или `aggressive`. |
| `strategic.contributions.monthly_rub` | Планируемое ежемесячное пополнение в рублях, больше нуля. |
| `strategic.contributions.day_of_month` | День месяца от 1 до 31. |
| `strategic.allocation.shares` | Целевая доля акций и допустимое отклонение `target ± band`. |
| `strategic.allocation.bonds` | Целевая доля облигаций и допустимое отклонение. |
| `strategic.allocation.funds` | Целевая доля фондов и допустимое отклонение. |
| `strategic.allocation.cash` | Целевая доля денег и допустимое отклонение. Четыре цели должны суммироваться ровно в 1. |
| `strategic.max_drawdown_alert` | Порог просадки от пика TWR; предупреждение, не принудительная продажа. |
| `strategic.rebalancing.method` | `contributions_first`: сначала балансировать новыми пополнениями. |
| `strategic.rebalancing.trigger` | `band_breach`: сигнал при выходе доли за целевой диапазон. |
| `limits.position_share.soft`, `limits.position_share.hard` | Мягкий и жёсткий предел доли одной позиции в портфеле. |
| `limits.issuer_share.soft`, `limits.issuer_share.hard` | Пределы доли одного эмитента. |
| `limits.sector_share.soft`, `limits.sector_share.hard` | Пределы доли одного сектора. |
| `limits.factor_share.<tag>.soft`, `limits.factor_share.<tag>.hard` | Пределы экспозиции по фактору; ключи: `banks`, `rate_sensitive`, `exporters`, `oil_exporters`. |
| `limits.tranche_share_of_cash.soft`, `limits.tranche_share_of_cash.hard` | Предел суммы покупок одним траншем как доли денег до плана. |
| `limits.min_cash_share_after_plan` | Минимальная доля денег после плана. |
| `limits.liquidity.shares_min_avg_daily_value_rub` | Минимальный средний дневной оборот акций и фондов, рубли. |
| `limits.liquidity.bonds_min_avg_daily_value_rub` | Минимальный средний дневной оборот облигаций, рубли. |
| `limits.credit.corporate_min_rating` | Минимальный рейтинг корпоративной облигации на общей буквенной шкале. |
| `limits.credit.forbidden` | Запрещённые признаки облигаций: `floating`, `amortizing`, `perpetual`, `subordinated`, `structured`, `securitized`, `defaulted`. |
| `limits.credit.max_floater_share_of_bonds` | Максимальная доля флоатеров среди облигаций. |
| `limits.credit.max_corporate_issuer_share` | Максимальная доля одного корпоративного эмитента. |
| `limits.commission_rate` | Комиссия для расчётов плана как доля суммы сделки; `0.0004` означает 0,04 %. |
| `tactical.min_confidence.BUY`, `tactical.min_confidence.SELL` | Минимальная уверенность `low`, `medium` или `high` для действия. |
| `tactical.staged_buying.tranches` | Число частей плановой покупки, положительное целое. |
| `tactical.staged_buying.min_days_between_buys` | Минимальный интервал между покупками в днях. |
| `tactical.buy_on_dips.drawdown_from_20d_high` | Просадка от максимума за 20 дней для тактической подсказки. |
| `tactical.pre_catalyst_buy.allowed` | Разрешать ли покупку до катализатора. |
| `tactical.pre_catalyst_buy.min_confidence` | Минимальная уверенность для покупки до катализатора. |
| `tactical.averaging_down.allowed` | Разрешать ли усреднение убыточной позиции. |
| `tactical.averaging_down.min_loss_from_avg_price` | Минимальный убыток относительно средней цены. |
| `tactical.averaging_down.thesis_confirmed_within_days` | Сколько дней тезис должен оставаться подтверждённым. |
| `tactical.averaging_down.max_times_per_position` | Максимум усреднений одной позиции. |
| `tactical.thesis_review.on` | События пересмотра: `report`, `dividend_change`, `invalidation`, `review_due`. |
| `universe.qualified_investor` | Есть ли у владельца статус квалифицированного инвестора. |
| `universe.shares` | Источник списка акций для идей, например `MOEXBMI`. |
| `universe.bonds` | Разрешённые группы облигаций, например `ofz`, `corporate`. |
| `universe.funds` | Включать ли фонды в поиск идей. |
| `universe.currencies` | Допустимые трёхбуквенные коды валют. |
| `universe.max_new_candidates_per_week` | Лимит новых кандидатов в неделю. |
| `universe.max_new_ideas_per_digest` | Лимит новых идей в одном отчёте. |
| `universe.candidate_cooldown_days` | Пауза перед повторным рассмотрением кандидата. |
| `universe.exclude` | Тикеры, которые нельзя предлагать. |
| `rules` | Текстовые подсказки модели; сами по себе не заменяют программные лимиты. |

`soft` должен быть больше нуля и не превышать `hard`; доли находятся в диапазоне от 0 до 1. При ошибке проверки бот перечисляет проблемы с путями YAML и не использует некорректную политику.
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.policy.PolicyParserTest'`
Expected: PASS. `PolicyParser.parse` returns all validation errors in one `Invalid` result; exact decimals are constructed directly from strings, never via `Double`.

- [ ] **Step 5: Commit**

```bash
git add digest/build.gradle.kts digest/src/main/kotlin/ru/enzolu/invest/digest/policy/PolicyParser.kt digest/src/test/kotlin/ru/enzolu/invest/digest/policy/PolicyParserTest.kt config/policy.yaml docs/policy.md
git commit -m "Load and validate investment policy YAML"
```

---

### Task 3: Instrument override YAML parser and source

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/RatingInfo.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/policy/OverridesParser.kt`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/policy/OverridesParserTest.kt`
- Create: `config/instrument-overrides.yaml`
- Modify: `docs/policy.md`

**Interfaces:**
- Consumes: Task 1's `CreditRating`, `FactorTag`, and `BondFeature`; Task 2's `StringYaml` policy loader; `java.nio.file.Path`.
- Produces: `ru.enzolu.invest.domain.instrument.RatingInfo(val rating: CreditRating, val agency: String, val date: LocalDate)`; in `ru.enzolu.invest.digest.policy`, `InstrumentOverride(key: String, issuerGroup: String?, tags: Set<FactorTag>?, rating: RatingInfo?, bondFeatures: Set<BondFeature>?)`; `OverridesLoad.Loaded(overrides: Map<String, InstrumentOverride>)` and `.Invalid(errors: List<String>)`; `OverridesParser.parse(yaml: String): OverridesLoad`; `OverridesSource.load(): OverridesLoad`; `FileOverridesSource(path: Path)`, where absent file returns `Loaded(emptyMap())`.

- [ ] **Step 1: Write the failing tests**

Create `digest/src/test/kotlin/ru/enzolu/invest/digest/policy/OverridesParserTest.kt`:

```kotlin
package ru.enzolu.invest.digest.policy

import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

class OverridesParserTest {

    @Test
    fun `loads keyed overrides and normalizes ticker or ISIN key`() {
        val loaded = OverridesParser.parse(VALID) as OverridesLoad.Loaded
        val override = loaded.overrides.getValue("RU0009029540")
        override.key shouldBe "RU0009029540"
        override.issuerGroup shouldBe "484"
        override.tags shouldBe setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE)
        override.rating!!.rating.grade shouldBe "A-"
        override.rating!!.agency shouldBe "АКРА"
        override.rating!!.date shouldBe LocalDate.parse("2026-11-09")
        override.bondFeatures shouldBe setOf(BondFeature.STRUCTURED)
    }

    @Test
    fun `rejects unknown keys invalid ratings dates and duplicate identifiers`() {
        val invalid = OverridesParser.parse(
            VALID.replace("issuer_group: '484'", "issuer_group: '484'\n    typo: yes")
                .replace("date: '2026-11-09'", "date: '2026-13-40'")
                .replace("bond_features: [structured]", "bond_features: [structured]\n  - key: RU0009029540\n    rating: { grade: AAA+, agency: АКРА, date: '2026-11-09' }"),
        )
        val errors = (invalid as OverridesLoad.Invalid).errors
        errors.any { it.contains("instruments[0].typo") } shouldBe true
        errors.any { it.contains("instruments[0].rating.date") } shouldBe true
        errors.any { it.contains("instruments[1].rating.grade") } shouldBe true
        errors.any { it.contains("instruments[1].key") && it.contains("RU0009029540") } shouldBe true
    }

    @Test
    fun `absent optional overrides file is empty and source rereads updates`(@TempDir directory: Path) {
        FileOverridesSource(directory.resolve("missing.yaml")).load() shouldBe OverridesLoad.Loaded(emptyMap())
        val path = directory.resolve("overrides.yaml")
        Files.writeString(path, VALID)
        val source = FileOverridesSource(path)
        (source.load() as OverridesLoad.Loaded).overrides.keys shouldBe setOf("RU0009029540")
        Files.writeString(path, "instruments: []")
        source.load() shouldBe OverridesLoad.Loaded(emptyMap())
    }

    companion object {
        private val VALID = """
            instruments:
              - key: ru0009029540
                issuer_group: '484'
                tags: [banks, rate_sensitive]
                rating: { grade: A-, agency: АКРА, date: '2026-11-09' }
                bond_features: [structured]
        """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.policy.OverridesParserTest'`
Expected: compilation FAILURE — `OverridesParser`, `OverridesLoad`, and `FileOverridesSource` are unresolved.

- [ ] **Step 3: Implement override value and parser**

Create `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/RatingInfo.kt`:

```kotlin
package ru.enzolu.invest.domain.instrument

import java.time.LocalDate
import ru.enzolu.invest.domain.policy.CreditRating

data class RatingInfo(val rating: CreditRating, val agency: String, val date: LocalDate)
```

Create `digest/src/main/kotlin/ru/enzolu/invest/digest/policy/OverridesParser.kt`:

```kotlin
package ru.enzolu.invest.digest.policy

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.Locale
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag

data class InstrumentOverride(
    val key: String,
    val issuerGroup: String?,
    val tags: Set<FactorTag>?,
    val rating: RatingInfo?,
    val bondFeatures: Set<BondFeature>?,
)

sealed interface OverridesLoad {
    data class Loaded(val overrides: Map<String, InstrumentOverride>) : OverridesLoad
    data class Invalid(val errors: List<String>) : OverridesLoad
}

fun interface OverridesSource { fun load(): OverridesLoad }

class FileOverridesSource(private val path: Path) : OverridesSource {
    override fun load(): OverridesLoad {
        if (!Files.exists(path)) return OverridesLoad.Loaded(emptyMap())
        return try {
            OverridesParser.parse(Files.readString(path))
        } catch (_: Exception) {
            OverridesLoad.Invalid(listOf("Не удалось прочитать файл переопределений: ${path.fileName}"))
        }
    }
}

object OverridesParser {
    fun parse(yaml: String): OverridesLoad {
        val root = try { StringYaml.load(yaml) } catch (_: Exception) {
            return OverridesLoad.Invalid(listOf("YAML: ошибка синтаксиса"))
        }
        val errors = mutableListOf<String>()
        if (root !is Map<*, *>) return OverridesLoad.Invalid(listOf("instruments: ожидается объект"))
        root.keys.filter { it != "instruments" }.forEach { errors += "$it: неизвестный параметр" }
        val rows = root["instruments"]
        if (rows == null) return OverridesLoad.Invalid(errors + "instruments: обязательное поле отсутствует")
        if (rows !is List<*>) return OverridesLoad.Invalid(errors + "instruments: ожидается список")
        val result = linkedMapOf<String, InstrumentOverride>()
        rows.forEachIndexed { index, item ->
            val path = "instruments[$index]"
            if (item !is Map<*, *>) {
                errors += "$path: ожидается объект"
                return@forEachIndexed
            }
            val allowed = setOf("key", "issuer_group", "tags", "rating", "bond_features")
            item.keys.filter { it !in allowed }.forEach { errors += "$path.$it: неизвестный параметр" }
            val keyRaw = item["key"] as? String
            if (keyRaw.isNullOrBlank()) {
                errors += "$path.key: обязательное строковое поле"
                return@forEachIndexed
            }
            val key = keyRaw.trim().uppercase(Locale.ROOT)
            val issuer = item["issuer_group"].optionalText("$path.issuer_group", errors)
            val tags = item["tags"].enumSet("$path.tags", FactorTag.entries.toTypedArray(), { it.key }, errors)
            val features = item["bond_features"].enumSet("$path.bond_features", BondFeature.entries.toTypedArray(), { it.key }, errors)
            val rating = item["rating"].toRating("$path.rating", errors)
            if (result.containsKey(key)) errors += "$path.key: повторяется ключ $key"
            else result[key] = InstrumentOverride(key, issuer, tags, rating, features)
        }
        return if (errors.isEmpty()) OverridesLoad.Loaded(result) else OverridesLoad.Invalid(errors)
    }

    private fun Any?.optionalText(path: String, errors: MutableList<String>): String? = when (this) {
        null -> null
        is String -> takeUnless { it == "null" }
        else -> null.also { errors += "$path: ожидается строка" }
    }

    private fun <T : Enum<T>> Any?.enumSet(
        path: String, values: Array<T>, key: (T) -> String, errors: MutableList<String>,
    ): Set<T>? {
        if (this == null) return null
        if (this !is List<*>) return null.also { errors += "$path: ожидается список" }
        return mapIndexedNotNull { index, raw ->
            val text = raw as? String
            values.firstOrNull { key(it) == text } ?: run {
                errors += "$path[$index]: неизвестное значение '$text'"
                null
            }
        }.toSet()
    }

    private fun Any?.toRating(path: String, errors: MutableList<String>): RatingInfo? {
        if (this == null) return null
        if (this !is Map<*, *>) return null.also { errors += "$path: ожидается объект" }
        val allowed = setOf("grade", "agency", "date")
        keys.filter { it !in allowed }.forEach { errors += "$path.$it: неизвестный параметр" }
        val gradeText = this["grade"] as? String
        val grade = gradeText?.let(CreditRating::parse)
        if (grade == null) errors += "$path.grade: неизвестный рейтинг '$gradeText'"
        val agency = this["agency"] as? String
        if (agency.isNullOrBlank()) errors += "$path.agency: обязательная строка"
        val dateText = this["date"] as? String
        val date = dateText?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (date == null) errors += "$path.date: ожидается дата yyyy-MM-dd"
        return if (grade == null || agency.isNullOrBlank() || date == null) null else RatingInfo(grade, agency, date)
    }
}
```

Create `config/instrument-overrides.yaml`:

```yaml
instruments: []
# Optional corrections, keyed by ticker or ISIN. Uncomment and edit one record as needed.
# instruments:
#   - key: SBER
#     issuer_group: "484"
#     tags: [banks, rate_sensitive]
#     rating: { grade: A-, agency: АКРА, date: "2026-11-09" }
#     bond_features: [structured]
```

Append this Russian section to `docs/policy.md`:

```markdown
## Переопределения профиля инструментов

`config/instrument-overrides.yaml` необязателен: если файла нет или список пуст, бот использует данные T-Invest и MOEX ISS без исправлений. Файл перечитывается при каждой загрузке профиля. Элемент `instruments` выбирает инструмент по `key` (тикер или ISIN, без учёта регистра) и может задавать поля:

| Поле | Значение |
|---|---|
| `key` | Обязательный тикер или ISIN; нормализуется в верхний регистр. |
| `issuer_group` | Идентификатор группы эмитента, заменяет автоматически полученный. |
| `tags` | Полный набор факторных тегов: `banks`, `rate_sensitive`, `exporters`, `oil_exporters`; заменяет вычисленные теги. |
| `rating.grade` | Рейтинг на общей шкале (`AAA` … `D`), допускаются префикс и суффиксы агентства из `CreditRating`. |
| `rating.agency` | Название рейтингового агентства. |
| `rating.date` | Дата рейтинга в формате `yyyy-MM-dd`. |
| `bond_features` | Полный набор признаков: `floating`, `amortizing`, `perpetual`, `subordinated`, `structured`, `securitized`, `defaulted`. |

Неизвестные поля, значения и повторяющиеся ключи считаются ошибкой. Переопределение рейтинга принадлежит владельцу и не означает проверку рейтинга внешним источником.
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.policy.OverridesParserTest'`
- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/RatingInfo.kt digest/src/main/kotlin/ru/enzolu/invest/digest/policy/OverridesParser.kt digest/src/test/kotlin/ru/enzolu/invest/digest/policy/OverridesParserTest.kt config/instrument-overrides.yaml docs/policy.md
git commit -m "Load optional instrument profile overrides"
```

---

### Task 4: Broker account types and DFA consistency handling

**Files:**
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt`
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`
- Modify: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt`
- Create: `storage/src/main/resources/db/changelog/changes/013-account-broker-type.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/account/JpaAccountRepository.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/collect/PortfolioSync.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioRenderer.kt`
- Modify: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt`
- Modify: `storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioRendererTest.kt`

**Interfaces:**
- Consumes: T-API contract `Account.type`; `PortfolioConsistency.check(snapshot, instruments): ConsistencyReport`.
- Produces: `BrokerAccountType { BROKERAGE, IIS, INVEST_BOX, DFA, OTHER }`; `Account.brokerType: BrokerAccountType = OTHER` appended to its constructor; `BrokerAccount.type: BrokerAccountType = OTHER` appended to its constructor; T-API account mapping; persistence in `account.broker_type`; DFA sync without consistency checks; unknown DFA holding label `ЦФА`, no consistency mismatch/unresolved warnings.

- [ ] **Step 1: Write the failing tests**

Add to `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt`:

```kotlin
    @Test
    fun `account types map from T-API`() {
        users.accounts = listOf(
            ProtoAccount.newBuilder().setId("broker").setName("Брокер").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_TINKOFF)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("iis").setName("ИИС").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_TINKOFF_IIS)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("box").setName("Копилка").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_INVEST_BOX)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("dfa").setName("ЦФА").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_DFA)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
        )
        broker.accounts().map { it.type } shouldBe listOf(
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.BROKERAGE,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.INVEST_BOX,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA,
        )
    }
```

Add to `storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt`:

```kotlin
    @Test
    fun `broker type round-trips and updates`() {
        val original = repository.upsert(account().copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA))
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId(original.brokerAccountId) shouldBe original

        repository.upsert(original.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS))
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId(original.brokerAccountId)!!.brokerType shouldBe
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS
    }
```

Add `import io.kotest.matchers.collections.shouldBeEmpty` and `import ru.enzolu.invest.domain.portfolio.BrokerAccountType` to `PortfolioSyncTest.kt`. Then add this test:

```kotlin
    @Test
    fun `DFA account type is stored and consistency check is skipped`() {
        broker.accounts = listOf(BrokerAccount(
            "2000123456", "ЦФА", Instant.parse("2024-01-10T00:00:00Z"), BrokerAccountType.DFA,
        ))
        broker.failInstruments = true

        val result = sync.syncAll().single()

        result.account.brokerType shouldBe BrokerAccountType.DFA
        result.consistency.problems.shouldBeEmpty()
        result.consistency.totalChecked shouldBe false
    }
```

Add a renderer case to `digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioRendererTest.kt`; create a `sync` with a missing UID and `brokerType = BrokerAccountType.DFA`. The test file needs Kotest string matcher imports `io.kotest.matchers.string.shouldContain` and `io.kotest.matchers.string.shouldNotContain`:

```kotlin
    @Test
    fun `unknown DFA position is labelled and does not show consistency warnings`() {
        val uid = InstrumentUid("dfa-unknown")
        val dfa = sync("100", listOf(Position(uid, BigDecimal.ONE, rub("100"), null, null, null, null)), emptyMap())
            .let { it.copy(snapshot = it.snapshot.copy(cash = rub("0"))) }
            .let { it.copy(account = it.account.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA)) }
        val reply = renderer.render(listOf(dfa), stale = false)

        reply shouldContain "• ЦФА — 1 шт"
        reply shouldNotContain "Инструмент не найден"
        reply shouldNotContain "Итог не сверен"
        reply shouldNotContain "расходится"
    }
```

Replace the test file's existing `io.kotest.matchers.string.shouldContain` import with both matcher imports above.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :broker-tinvest:test :storage:test --tests 'ru.enzolu.invest.storage.AccountRepositoryTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.PortfolioSyncTest' --tests 'ru.enzolu.invest.digest.render.PortfolioRendererTest'`
Expected: compilation FAILURE — `BrokerAccountType` and `BrokerAccount.type` are unresolved; `Account.brokerType` does not exist.

- [ ] **Step 3: Add account type and DFA handling**

In `domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt`, add before `Account` and append to its constructor:

```kotlin
enum class BrokerAccountType { BROKERAGE, IIS, INVEST_BOX, DFA, OTHER }

// Append after `active` in Account:
val brokerType: BrokerAccountType = BrokerAccountType.OTHER,
```

In `domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`, append this property to `BrokerAccount` and import `BrokerAccountType`:

```kotlin
data class BrokerAccount(
    val brokerAccountId: String,
    val name: String,
    val openedAt: Instant?,
    val type: BrokerAccountType = BrokerAccountType.OTHER,
)
```

In `TinvestBroker.kt`, change account mapping to use this exact function (import `AccountType` and `BrokerAccountType`):

```kotlin
.map {
    BrokerAccount(it.id, it.name, if (it.hasOpenedDate()) it.openedDate.toInstant() else null, it.type.toDomain())
}

private fun AccountType.toDomain(): BrokerAccountType = when (this) {
    AccountType.ACCOUNT_TYPE_TINKOFF -> BrokerAccountType.BROKERAGE
    AccountType.ACCOUNT_TYPE_TINKOFF_IIS -> BrokerAccountType.IIS
    AccountType.ACCOUNT_TYPE_INVEST_BOX -> BrokerAccountType.INVEST_BOX
    AccountType.ACCOUNT_TYPE_DFA -> BrokerAccountType.DFA
    else -> BrokerAccountType.OTHER
}
```

Create `storage/src/main/resources/db/changelog/changes/013-account-broker-type.sql`:

```sql
--liquibase formatted sql

--changeset invest:013-account-broker-type
alter table account add column broker_type text not null default 'OTHER'
    check (broker_type in ('BROKERAGE', 'IIS', 'INVEST_BOX', 'DFA', 'OTHER'));
--rollback alter table account drop column broker_type;
```

Append `013-account-broker-type.sql` to `storage/src/main/resources/db/changelog/db.changelog-master.yaml` after changeset 012:

```yaml
  - include:
      file: db/changelog/changes/013-account-broker-type.sql
```

In `storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt`, add a non-null `brokerType: String` field mapped to `broker_type`, map it to `BrokerAccountType.valueOf(brokerType)` in `toDomain`, and initialize it from `account.brokerType.name` in a new `from(account)` companion factory:

```kotlin
companion object {
    fun from(account: Account) = AccountEntity(
        id = account.id,
        brokerAccountId = account.brokerAccountId,
        kind = account.kind.name,
        name = account.name,
        active = account.active,
        brokerType = account.brokerType.name,
    )
}
```

Replace the `AccountEntity` construction in `JpaAccountRepository.upsert` with `AccountEntity.from(account)` and update existing-row `apply` to set `brokerType = account.brokerType.name`. Preserve existing `kind`, `name`, and `active` assignments.

In `PortfolioSync.kt`, persist `remote.type` and use this helper in both stored and live sync:

```kotlin
private fun consistency(account: Account, snapshot: PortfolioSnapshot, known: Map<InstrumentUid, Instrument>): ConsistencyReport =
    if (account.brokerType == BrokerAccountType.DFA) ConsistencyReport(emptyList(), totalChecked = false)
    else PortfolioConsistency.check(snapshot, known)
```

In `latestStored()`, keep its existing no-broker behavior: build `known` from `instruments.findByUids(...)` and call `consistency(account, snapshot, known)` without refreshing. In `syncAccount`, construct the persisted account with `brokerType = remote.type`, then use `consistency(account, snapshot, held)`. Add imports for `ConsistencyReport` and `BrokerAccountType`.

In `PortfolioRenderer.accountLines`, skip both `sync.consistency.problems` and the `!totalChecked` message for `BrokerAccountType.DFA`. Pass account type into the position formatter and use this label for unknown DFA positions:

```kotlin
val label = when {
    instrument != null -> "${escapeHtml(instrument.ticker)} ${escapeHtml(instrument.name)}"
    sync.account.brokerType == BrokerAccountType.DFA -> "ЦФА"
    else -> escapeHtml(position.instrumentUid.value)
}
```

Because `position` currently accepts `(position, instrument, total)`, add `brokerType: BrokerAccountType` as fourth parameter and pass `sync.account.brokerType` from `accountLines`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :broker-tinvest:test :storage:test --tests 'ru.enzolu.invest.storage.AccountRepositoryTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.PortfolioSyncTest' --tests 'ru.enzolu.invest.digest.render.PortfolioRendererTest'`
Expected: PASS. Persistence uses PostgreSQL Testcontainers; if Docker is not running, start Colima and set `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`, then rerun.

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/portfolio/Portfolio.kt domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt storage/src/main/resources/db/changelog/changes/013-account-broker-type.sql storage/src/main/resources/db/changelog/db.changelog-master.yaml storage/src/main/kotlin/ru/enzolu/invest/storage/account/AccountEntity.kt storage/src/main/kotlin/ru/enzolu/invest/storage/account/JpaAccountRepository.kt storage/src/test/kotlin/ru/enzolu/invest/storage/AccountRepositoryTest.kt digest/src/main/kotlin/ru/enzolu/invest/digest/collect/PortfolioSync.kt digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioRenderer.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioRendererTest.kt
git commit -m "Persist broker account types and handle DFA portfolios"
```

---

### Task 5: MOEX security fields, reference refresh and single-instrument sync

**Files:**
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/market/Bonds.kt`
- Modify: `market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClient.kt`
- Create: `storage/src/main/resources/db/changelog/changes/014-security-info-profile.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcReferenceRepositories.kt`
- Modify: `market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClientTest.kt`
- Modify: `storage/src/test/kotlin/ru/enzolu/invest/storage/ReferenceRepositoriesTest.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/collect/MarketDataSync.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt`

**Interfaces:**
- Consumes: existing `SecurityInfo`, `MoexPort.securityInfo(secid): SecurityInfo?`, `MarketSyncReport(savedBars, warnings)`, `MarketDataSync.sync()`, `MarketDataSync.seriesOf(instrument)`, `MarketStore` and `Instrument`.
- Produces: append nullable defaulted `SecurityInfo.securityType`, `secSubtype`, `qualifiedOnly`; parses MOEX `TYPE`, `SECSUBTYPE`, `ISQUALIFIEDINVESTORS` while preserving existing `BOND_SUBTYPE`; changeset 014 adds columns and deletes stale descriptions for refetch; `MarketDataSync.syncInstrument(instrument: Instrument): MarketSyncReport`; warning logs retain `MarketDataException` cause.

- [ ] **Step 1: Write the failing tests**

Add to `market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClientTest.kt`:

```kotlin
    @Test
    fun `security info parses security type subtype and qualified flag`() {
        expect(
            descriptionUrl("RU000A10FZB2"),
            """
            {"description": {"columns": ["name", "value"], "data": [
              ["EMITTER_ID", "1228"], ["BOND_TYPE", "Облигация с ипотечным покрытием"],
              ["BOND_SUBTYPE", "До погашения"], ["TYPE", "exchange_bond"],
              ["SECSUBTYPE", "Облигации с ипотечным покрытием"], ["ISQUALIFIEDINVESTORS", "1"]]}}
            """.trimIndent(),
        )
        val info = client.securityInfo("RU000A10FZB2")!!
        info.securityType shouldBe "exchange_bond"
        info.secSubtype shouldBe "Облигации с ипотечным покрытием"
        info.qualifiedOnly shouldBe true
        info.bondType shouldBe "Облигация с ипотечным покрытием"
        info.bondSubtype shouldBe "До погашения"
    }
```

Add `import io.kotest.matchers.shouldBe` to `ReferenceRepositoriesTest.kt` (the current test imports only `shouldContainExactlyInAnyOrder`). Then add this test; all reads use `JdbcClient`, so no JPA flush is needed:

```kotlin
    @Test
    fun `security profile fields round-trip and update`() {
        val profiled = ofzInfo.copy(
            securityType = "exchange_bond", secSubtype = "Структурные облигации", qualifiedOnly = true,
        )
        infos.upsert(profiled)
        infos.findBySecids(listOf(profiled.secid)) shouldBe listOf(profiled)

        val updated = profiled.copy(qualifiedOnly = false)
        infos.upsert(updated)
        infos.findBySecids(listOf(updated.secid)) shouldBe listOf(updated)
    }
```

Add to `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt`:

```kotlin
    @Test
    fun `instrument outside supported MOEX boards triggers no requests`() {
        val unsupported = instrument(SBER, "TEST", "UNSUPPORTED", InstrumentType.SHARE)
        sync.syncInstrument(unsupported) shouldBe MarketSyncReport(0, emptyList())
        moex.historyCalls shouldBe emptyList()
        moex.infoCalls shouldBe emptyList()
        moex.scheduleCalls shouldBe emptyList()
    }

    @Test
    fun `syncs one instrument bars and reference data`() {
        val held = instrument(SBER, "SBER", "TQBR", InstrumentType.SHARE)
        val report = sync.syncInstrument(held)

        report.warnings shouldBe emptyList()
        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2025-09-25"), date("2026-10-30"))
        moex.infoCalls shouldContain "SBER"
        report.savedBars shouldBe 1
    }
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :market-data:test --tests 'ru.enzolu.invest.marketdata.moex.MoexIssClientTest' :storage:test --tests 'ru.enzolu.invest.storage.ReferenceRepositoriesTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.MarketDataSyncTest'`
Expected: compilation FAILURE — `SecurityInfo.securityType`, `secSubtype`, and `qualifiedOnly` are unresolved; `MarketDataSync.syncInstrument` is unresolved.

- [ ] **Step 3: Extend reference model and persistence**

In `domain/src/main/kotlin/ru/enzolu/invest/domain/market/Bonds.kt`, append to `SecurityInfo` constructor after `fetchedAt`:

```kotlin
val securityType: String? = null,
val secSubtype: String? = null,
val qualifiedOnly: Boolean? = null,
```

Create `storage/src/main/resources/db/changelog/changes/014-security-info-profile.sql`:

```sql
--liquibase formatted sql

--changeset invest:014-security-info-profile
alter table security_info add column security_type text, add column sec_subtype text, add column qualified_only boolean;
delete from security_info;
--rollback alter table security_info drop column qualified_only, drop column sec_subtype, drop column security_type;
```

Append changeset 014 to the master changelog after 013. Do not edit applied changeset 011.

In `JdbcReferenceRepositories.kt`, add `security_type, sec_subtype, qualified_only` in `insert`, values, and `on conflict` update. Bind the nullable strings with `.param("securityType", info.securityType, Types.VARCHAR)`, `.param("secSubtype", info.secSubtype, Types.VARCHAR)` and nullable boolean with explicit nullable SQL type `.param("qualifiedOnly", info.qualifiedOnly, Types.BOOLEAN)`. Map the fields by column name in `findBySecids`; use `rs.getObject("qualified_only", Boolean::class.javaObjectType)` to preserve SQL NULL.

- [ ] **Step 4: Parse MOEX description and add `syncInstrument`**

In `MoexIssClient.securityInfo`, add these named constructor arguments alongside the current mapped description fields:

```kotlin
securityType = fields["TYPE"],
secSubtype = fields["SECSUBTYPE"],
qualifiedOnly = when (fields["ISQUALIFIEDINVESTORS"]) {
    "0" -> false
    "1" -> true
    else -> null
},
```

In `MarketDataSync`, extract the existing `attempt` helper to a private instance method so `sync()` and `syncInstrument()` share the same cause-preserving warning semantics. Replace `log.warn("{}", e.message)` with `log.warn("Market data request failed: {}", e.message, e)` in that helper.

Add this public method. Keep the `ReentrantLock` around the whole request sequence, reuse `syncBars` and the existing seven-day reference freshness policy, and do not call the macro sources:

```kotlin
fun syncInstrument(instrument: Instrument): MarketSyncReport = lock.withLock {
    val now = clock.instant()
    val today = now.moscowDate()
    val warnings = mutableListOf<String>()
    var savedBars = 0
    val series = seriesOf(instrument) ?: return@withLock MarketSyncReport(0, emptyList())
    attempt(warnings) { savedBars += syncBars(series, today) }

    val secid = series.secid
    val staleBefore = now.minus(REFERENCE_MAX_AGE)
    val knownInfo = store.securityInfo.findBySecids(listOf(secid)).singleOrNull()
    if (knownInfo == null || knownInfo.fetchedAt <= staleBefore) {
        attempt(warnings) {
            val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
            store.securityInfo.upsert(info)
        }
    }
    if (instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS) {
        val knownSchedule = store.bondSchedules.findBySecids(listOf(secid)).singleOrNull()
        if (knownSchedule == null || knownSchedule.fetchedAt <= staleBefore) {
            attempt(warnings) { store.bondSchedules.upsert(moex.bondSchedule(secid)) }
        }
    }
    MarketSyncReport(savedBars, warnings)
}

private inline fun attempt(warnings: MutableList<String>, block: () -> Unit) {
    try {
        block()
    } catch (e: MarketDataException) {
        log.warn("Market data request failed: {}", e.message, e)
        warnings += e.message ?: e.javaClass.simpleName
    }
}
```

Replace `attempt { ... }` in `sync()` with `attempt(warnings) { ... }` at each request callsite; `warnings` is already in scope. `syncInstrument` history starts from the stored latest bar via `syncBars`, or uses the existing 400-day backfill when no bar exists.

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :market-data:test --tests 'ru.enzolu.invest.marketdata.moex.MoexIssClientTest' :storage:test --tests 'ru.enzolu.invest.storage.ReferenceRepositoriesTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.MarketDataSyncTest'`
Expected: PASS. `MarketDataException` turns into a warning; storage errors still propagate because `attempt` catches only `MarketDataException`.

- [ ] **Step 6: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/market/Bonds.kt market-data/src/main/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClient.kt market-data/src/test/kotlin/ru/enzolu/invest/marketdata/moex/MoexIssClientTest.kt storage/src/main/resources/db/changelog/changes/014-security-info-profile.sql storage/src/main/resources/db/changelog/db.changelog-master.yaml storage/src/main/kotlin/ru/enzolu/invest/storage/market/JdbcReferenceRepositories.kt storage/src/test/kotlin/ru/enzolu/invest/storage/ReferenceRepositoriesTest.kt digest/src/main/kotlin/ru/enzolu/invest/digest/collect/MarketDataSync.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/MarketDataSyncTest.kt
git commit -m "Extend MOEX security profiles and single-instrument sync"
```

---

### Task 6: Qualified/fund instrument fields, persistence and broker lookup/prices

**Files:**
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/Instrument.kt`
- Modify: `domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`
- Modify: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMapping.kt`
- Modify: `broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt`
- Modify: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/FakeTinvestServices.kt`
- Modify: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt`
- Modify: `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMappingTest.kt`
- Create: `storage/src/main/resources/db/changelog/changes/015-instrument-profile-flags.sql`
- Modify: `storage/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/InstrumentEntity.kt`
- Modify: `storage/src/test/kotlin/ru/enzolu/invest/storage/InstrumentRepositoryTest.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/Fakes.kt`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt`

**Interfaces:**
- Consumes: T-API 1.51 `Share/Bond/Etf.for_qual_investor_flag`, `Etf.focus_type`, `FindInstrument`, `MarketDataService.GetLastPrices`; existing `PortfolioSync.INSTRUMENT_TTL = Duration.ofDays(7)`.
- Produces: append `Instrument.qualifiedOnly: Boolean = false` and `fundFocus: String? = null`; changeset 015 adds `instrument.qualified_only` (`not null default false`) and `instrument.fund_focus`; `ru.enzolu.invest.domain.port.LastPrice(uid: InstrumentUid, price: BigDecimal, time: Instant)`; `BrokerPort.findInstrument(ticker: String): Instrument?` (exact ticker, case-insensitive, board preference TQBR, TQTF, TQOB, TQCB, TQIR, then `instrument(uid)`) and `lastPrice(uid: InstrumentUid): LastPrice?` (bond price is percent of nominal); in-process gRPC tests for both operations.

- [ ] **Step 1: Write the failing tests**

Extend `broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt` with fields on `FakeInstruments` and `FakeMarketData` as shown in Step 3, then add these test cases:

```kotlin
    @Test
    fun `qualified and ETF focus metadata map from T-API`() {
        instruments.instruments = mapOf(
            "qualified-share" to baseInstrument("qualified-share", ProtoInstrumentType.INSTRUMENT_TYPE_SHARE),
            "qualified-etf" to baseInstrument("qualified-etf", ProtoInstrumentType.INSTRUMENT_TYPE_ETF),
        )
        instruments.shares = mapOf("qualified-share" to Share.newBuilder().setForQualInvestorFlag(true).build())
        instruments.etfs = mapOf("qualified-etf" to ru.tinkoff.piapi.contract.v1.Etf.newBuilder()
            .setForQualInvestorFlag(true).setFocusType("fixed_income").build())

        broker.instrument(InstrumentUid("qualified-share"))!!.qualifiedOnly shouldBe true
        broker.instrument(InstrumentUid("qualified-etf"))!!.let {
            it.qualifiedOnly shouldBe true
            it.fundFocus shouldBe "fixed_income"
        }
    }

    @Test
    fun `ticker lookup selects exact match by board preference and resolves full instrument`() {
        instruments.instruments = listOf("sber-tqtf" to "TQTF", "sber-tqbr" to "TQBR").associate { (uid, board) ->
            uid to baseInstrument(uid, ProtoInstrumentType.INSTRUMENT_TYPE_SHARE).toBuilder()
                .setTicker("SBER").setClassCode(board).build()
        }
        instruments.shares = instruments.instruments.keys.associateWith { Share.getDefaultInstance() }
        instruments.searchResults = listOf(
            ru.tinkoff.piapi.contract.v1.InstrumentShort.newBuilder().setUid("sber-tqtf").setTicker("SBER").setClassCode("TQTF").build(),
            ru.tinkoff.piapi.contract.v1.InstrumentShort.newBuilder().setUid("sber-tqbr").setTicker("SBER").setClassCode("TQBR").build(),
        )

        val found = broker.findInstrument("sber")!!
        found.uid shouldBe InstrumentUid("sber-tqbr")
        found.ticker shouldBe "SBER"
        found.classCode shouldBe "TQBR"
        instruments.findRequests.single().query shouldBe "sber"
        broker.findInstrument("NOPE") shouldBe null
    }

    @Test
    fun `last price returns instrument uid price and timestamp`() {
        val uid = InstrumentUid("bond-uid")
        val time = timestamp("2026-11-09T10:15:00Z")
        marketData.prices = listOf(ru.tinkoff.piapi.contract.v1.LastPrice.newBuilder()
            .setInstrumentUid(uid.value).setPrice(quotation("98.5")).setTime(time).build())

        broker.lastPrice(uid) shouldBe ru.enzolu.invest.domain.port.LastPrice(uid, BigDecimal("98.500000000"), Instant.parse("2026-11-09T10:15:00Z"))
        marketData.requests.single().instrumentIdList shouldBe listOf(uid.value)
    }
```

In `TinvestBrokerTest`, import `java.math.BigDecimal`. Declare `private val marketData = FakeMarketData()` above `server` and change the server construction to `InProcessTinvest(users, operations, instruments, marketData)`. The existing vararg constructor needs no edit.

Append to `InstrumentMappingTest`:

```kotlin
@Test
fun `maps qualification and normalizes blank fund focus`() {
    val mapped = ofz.toDomain(InstrumentType.ETF, "", null, emptySet(), now,
        qualifiedOnly = true, fundFocus = "fixed_income")
    mapped.qualifiedOnly shouldBe true
    mapped.fundFocus shouldBe "fixed_income"
    ofz.toDomain(InstrumentType.ETF, "", null, emptySet(), now, fundFocus = " ").fundFocus shouldBe null
}
```

Append to `InstrumentRepositoryTest`:

```kotlin
@Test
fun `round trips qualification and fund focus`() {
    val qualifiedShare = share.copy(qualifiedOnly = true)
    val fund = share.copy(uid = InstrumentUid("fund-uid"), type = InstrumentType.ETF, fundFocus = "fixed_income")
    repository.upsert(qualifiedShare)
    repository.upsert(fund)
    entityManager.flush()
    entityManager.clear()

    repository.findByUid(qualifiedShare.uid) shouldBe qualifiedShare
    repository.findByUid(fund.uid) shouldBe fund
}
```

Append to `PortfolioSyncTest` (keep the seven-day TTL):

```kotlin
@Test
fun `stale catalogue refresh keeps the new profile metadata`() {
    instruments.upsert(sberInstrument(now.minus(Duration.ofDays(8))))
    val refreshed = sberInstrument(now).copy(qualifiedOnly = true, fundFocus = "fixed_income")
    broker.catalogue = mapOf(SBER to refreshed)

    sync.syncAll().single().instruments.getValue(SBER) shouldBe refreshed
    instruments.findByUid(SBER) shouldBe refreshed
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :broker-tinvest:test --tests 'ru.enzolu.invest.broker.tinvest.*Test' :storage:test --tests 'ru.enzolu.invest.storage.InstrumentRepositoryTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.PortfolioSyncTest'`
Expected: compilation FAILURE — `Instrument.qualifiedOnly`, `fundFocus`, `LastPrice`, `BrokerPort.findInstrument`, and `BrokerPort.lastPrice` are unresolved.

- [ ] **Step 3: Add model, T-API mapping and gRPC fake services**

Append to `Instrument` in `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/Instrument.kt` after `updatedAt`:

```kotlin
val qualifiedOnly: Boolean = false,
val fundFocus: String? = null,
```

In `domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt`, add `LastPrice` and the two read-only methods:

```kotlin
data class LastPrice(val uid: InstrumentUid, val price: BigDecimal, val time: Instant)

// Add to BrokerPort:
fun findInstrument(ticker: String): Instrument?
fun lastPrice(uid: InstrumentUid): LastPrice?
```

Add imports `java.math.BigDecimal` and the existing `Instrument`/`InstrumentUid` already imported.

In `InstrumentMapping.kt`, append these defaulted parameters to the existing `ProtoInstrument.toDomain` signature, after `updatedAt`, and pass them into the `Instrument` constructor:

```kotlin
qualifiedOnly: Boolean = false,
fundFocus: String? = null,
```

```kotlin
qualifiedOnly = qualifiedOnly,
fundFocus = fundFocus?.ifBlank { null },
```

Replace `TinvestBroker.instrument`:

```kotlin
    override fun instrument(uid: InstrumentUid): Instrument? {
        val request = InstrumentRequest.newBuilder()
            .setIdType(InstrumentIdType.INSTRUMENT_ID_TYPE_UID)
            .setId(uid.value)
            .build()
        val base = callOrNull("GetInstrumentBy") { instruments.deadline().getInstrumentBy(request) }?.instrument ?: return null
        val type = base.instrumentKind.toDomainType() ?: return null
        val updated = clock.instant()
        return when (type) {
            InstrumentType.SHARE -> callOrNull("ShareBy") { instruments.deadline().shareBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, null, emptySet(), updated, qualifiedOnly = it.forQualInvestorFlag) }
            InstrumentType.ETF -> callOrNull("EtfBy") { instruments.deadline().etfBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, null, emptySet(), updated,
                    qualifiedOnly = it.forQualInvestorFlag, fundFocus = it.focusType) }
            InstrumentType.BOND -> callOrNull("BondBy") { instruments.deadline().bondBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, it.currentNominal(), it.bondFlags(), updated,
                    qualifiedOnly = it.forQualInvestorFlag) }
            InstrumentType.CURRENCY -> base.toDomain(type, null, null, emptySet(), updated)
        }
    }
```

In `TinvestBroker.kt`, create the MarketDataService blocking stub and add this implementation; use `GrpcRetry`, `deadline()`, exact ticker matching, and the ordered board list:

```kotlin
private val marketData = MarketDataServiceGrpc.newBlockingStub(channel)

override fun findInstrument(ticker: String): Instrument? {
    val response = call("FindInstrument") {
        instruments.deadline().findInstrument(FindInstrumentRequest.newBuilder().setQuery(ticker).build())
    }
    val exact = response.instrumentsList.filter { it.ticker.equals(ticker, ignoreCase = true) }
    val selected = BOARD_ORDER.firstNotNullOfOrNull { board -> exact.firstOrNull { it.classCode == board } } ?: return null
    return instrument(InstrumentUid(selected.uid))
}

override fun lastPrice(uid: InstrumentUid): LastPrice? = call("GetLastPrices") {
    marketData.deadline().getLastPrices(GetLastPricesRequest.newBuilder().addInstrumentId(uid.value).build())
}.lastPricesList.firstOrNull { it.instrumentUid == uid.value }
    ?.let { LastPrice(uid, it.price.toDecimal(), it.time.toInstant()) }
```

Add imports from contract `FindInstrumentRequest`, `MarketDataServiceGrpc`, `GetLastPricesRequest`, and domain `LastPrice`. `toDecimal` and `toInstant` are top-level extensions in the same package; no import is needed. Add to its companion:

```kotlin
val BOARD_ORDER = listOf("TQBR", "TQTF", "TQOB", "TQCB", "TQIR")
```

In `FakeTinvestServices.kt`, import `Etf`, `EtfResponse`, `FindInstrumentRequest`, `FindInstrumentResponse`, `InstrumentShort`, `GetLastPricesRequest`, `GetLastPricesResponse`, `LastPrice`, and `MarketDataServiceGrpc` from `ru.tinkoff.piapi.contract.v1`. Add these members to `FakeInstruments`:

```kotlin
var etfs: Map<String, Etf> = emptyMap()
var searchResults: List<InstrumentShort> = emptyList()
val findRequests = mutableListOf<FindInstrumentRequest>()

override fun etfBy(request: InstrumentRequest, responseObserver: StreamObserver<EtfResponse>) =
    responseObserver.reply(EtfResponse.newBuilder().setInstrument(etfs.getValue(request.id)).build())

override fun findInstrument(request: FindInstrumentRequest, responseObserver: StreamObserver<FindInstrumentResponse>) {
    findRequests += request
    responseObserver.reply(FindInstrumentResponse.newBuilder().addAllInstruments(searchResults).build())
}
```

Add at file scope, reusing the existing `StreamObserver.reply` helper:

```kotlin
class FakeMarketData : MarketDataServiceGrpc.MarketDataServiceImplBase() {
    val requests = mutableListOf<GetLastPricesRequest>()
    var prices: List<LastPrice> = emptyList()

    override fun getLastPrices(request: GetLastPricesRequest, responseObserver: StreamObserver<GetLastPricesResponse>) {
        requests += request
        responseObserver.reply(GetLastPricesResponse.newBuilder().addAllLastPrices(prices).build())
    }
}
```

Create `storage/src/main/resources/db/changelog/changes/015-instrument-profile-flags.sql`:

```sql
--liquibase formatted sql

--changeset invest:015-instrument-profile-flags
alter table instrument add column qualified_only boolean not null default false, add column fund_focus text;
--rollback alter table instrument drop column fund_focus, drop column qualified_only;
```

Append migration 015 to `db.changelog-master.yaml`. In `InstrumentEntity.kt`, append these constructor properties:

```kotlin
@Column(name = "qualified_only", nullable = false) var qualifiedOnly: Boolean,
@Column(name = "fund_focus") var fundFocus: String?,
```

Pass `qualifiedOnly = qualifiedOnly, fundFocus = fundFocus,` in `toDomain()` and `qualifiedOnly = instrument.qualifiedOnly, fundFocus = instrument.fundFocus,` in `from(instrument)`.

In digest test `Fakes.kt`, import `ru.enzolu.invest.domain.port.LastPrice` and add these members to `FakeBroker`. In its existing `instrument(uid)`, keep request capture and failure injection and replace the final return with `return catalogue[uid]`:

```kotlin
var catalogue: Map<InstrumentUid, Instrument> = mapOf(SBER to sberInstrument(now))
var foundInstrument: Instrument? = null
var quotedPrice: LastPrice? = null

override fun findInstrument(ticker: String): Instrument? = foundInstrument?.takeIf { it.ticker.equals(ticker, ignoreCase = true) }
override fun lastPrice(uid: InstrumentUid): LastPrice? = quotedPrice?.takeIf { it.uid == uid }
```

In `DailyCollectionIntegrationTest`'s `FakeBroker`, import the same `LastPrice` and add:

```kotlin
override fun findInstrument(ticker: String): Instrument? = null
override fun lastPrice(uid: InstrumentUid): LastPrice? = null
```

`PortfolioSyncTest`'s `object : BrokerPort by broker` inherits the new methods without changes.


- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :broker-tinvest:test --tests 'ru.enzolu.invest.broker.tinvest.*Test' :storage:test --tests 'ru.enzolu.invest.storage.InstrumentRepositoryTest' :digest:test --tests 'ru.enzolu.invest.digest.collect.PortfolioSyncTest'`
Expected: PASS. Storage test uses PostgreSQL Testcontainers; broker tests bind only an in-process gRPC server.

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/Instrument.kt domain/src/main/kotlin/ru/enzolu/invest/domain/port/BrokerPort.kt broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMapping.kt broker-tinvest/src/main/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBroker.kt broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/FakeTinvestServices.kt broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/TinvestBrokerTest.kt broker-tinvest/src/test/kotlin/ru/enzolu/invest/broker/tinvest/InstrumentMappingTest.kt storage/src/main/resources/db/changelog/changes/015-instrument-profile-flags.sql storage/src/main/resources/db/changelog/db.changelog-master.yaml storage/src/main/kotlin/ru/enzolu/invest/storage/instrument/InstrumentEntity.kt storage/src/test/kotlin/ru/enzolu/invest/storage/InstrumentRepositoryTest.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/Fakes.kt digest/src/test/kotlin/ru/enzolu/invest/digest/collect/PortfolioSyncTest.kt app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt
git commit -m "Store instrument profile flags and expose broker prices"
```


---

### Task 7: Instrument profile domain, factor tags, and builder

**Files:**
- Create: `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/InstrumentProfile.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/FactorTags.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilder.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilderTest.kt`

**Interfaces:**
- Consumes: Task 1 `FactorTag`, `BondFeature`, and `CreditRating`; Task 3 `RatingInfo`; existing `InstrumentStats`; Task 5 `SecurityInfo` with appended `securityType`, `secSubtype`, and `qualifiedOnly`; Task 6 `Instrument.qualifiedOnly` and `Instrument.fundFocus`; existing `Instrument`, `InstrumentUid`, `InstrumentType`, `BondFlag`.
- Produces (package `ru.enzolu.invest.domain.instrument`): `ProfileSource`, `ProfileField<T>`, and `InstrumentProfile` as declared below; reuses Task 3 `RatingInfo`. Produces (package `ru.enzolu.invest.analytics.profile`): `ProfileOverride`, `FactorTags.of(instrument: Instrument): Set<FactorTag>`, and `ProfileBuilder.build(instrument: Instrument, info: SecurityInfo?, stats: InstrumentStats?, override: ProfileOverride?, now: Instant): InstrumentProfile`.

- [ ] **Step 1: Write the failing tests**

Create `analytics/src/test/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilderTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.profile

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag

class ProfileBuilderTest {
    private val now = Instant.parse("2026-11-09T12:00:00Z")

    private fun instrument(
        ticker: String,
        type: InstrumentType = InstrumentType.SHARE,
        sector: String? = null,
        flags: Set<BondFlag> = emptySet(),
        qualifiedOnly: Boolean = false,
        fundFocus: String? = null,
    ) = Instrument(
        uid = InstrumentUid("uid-$ticker"), figi = "figi-$ticker", ticker = ticker, classCode = "TQBR",
        isin = "ISIN-$ticker", type = type, name = ticker, sector = sector, lot = 1,
        currency = CurrencyCode.RUB, nominal = if (type == InstrumentType.BOND) Money.of("1000", CurrencyCode.RUB) else null,
        flags = flags, emitterId = null, updatedAt = now, qualifiedOnly = qualifiedOnly, fundFocus = fundFocus,
    )

    @Test
    fun `factor tags combine sector, bond, and fund focus mappings`() {
        FactorTags.of(instrument("BANK", sector = "financial")) shouldBe
            setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("OIL", sector = "energy")) shouldBe
            setOf(FactorTag.EXPORTERS, FactorTag.OIL_EXPORTERS)
        FactorTags.of(instrument("BOND", InstrumentType.BOND)) shouldBe setOf(FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("FUND", InstrumentType.ETF, fundFocus = "fixed_income")) shouldBe
            setOf(FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("GOLD", InstrumentType.ETF, fundFocus = "commodity")) shouldBe emptySet()
    }

    @Test
    fun `MOEX description adds issuer, structured and defaulted bond features`() {
        val bond = instrument("CORP", InstrumentType.BOND, flags = setOf(BondFlag.FLOATING))
        val info = SecurityInfo(
            secid = bond.ticker, emitterId = "4456", bondType = "Структурная облигация",
            bondSubtype = null, hasDefault = true, hasTechnicalDefault = false, fetchedAt = now,
            securityType = "corporate_bond", secSubtype = "Структурные облигации", qualifiedOnly = false,
        )

        val profile = ProfileBuilder.build(bond, info, null, null, now)

        profile.issuerGroup shouldBe ru.enzolu.invest.domain.instrument.ProfileField("4456", ProfileSource.MOEX_ISS, now)
        profile.issuerKnown shouldBe true
        profile.bondFeatures!!.value shouldBe setOf(BondFeature.FLOATING, BondFeature.STRUCTURED, BondFeature.DEFAULTED)
        profile.bondFeatures!!.source shouldBe ProfileSource.MOEX_ISS
        profile.bondFeaturesKnown shouldBe true
        profile.governmentBond shouldBe false
        profile.qualifiedOnly shouldBe false
    }

    @Test
    fun `missing MOEX bond description is unknown and issuer falls back to uid`() {
        val bond = instrument("SU000", InstrumentType.BOND)

        val profile = ProfileBuilder.build(bond, null, null, null, now)

        profile.issuerGroup.value shouldBe "uid:uid-SU000"
        profile.issuerGroup.source shouldBe ProfileSource.CALC
        profile.issuerKnown shouldBe false
        profile.bondFeaturesKnown shouldBe false
        profile.qualifiedOnly shouldBe false
    }

    @Test
    fun `override replaces issuer tags rating and bond features`() {
        val bond = instrument("OVR", InstrumentType.BOND, sector = "energy")
        val rating = RatingInfo(CreditRating.parse("A-")!!, "Эксперт РА", LocalDate.parse("2026-11-01"))
        val override = ProfileOverride("issuer-override", setOf(FactorTag.BANKS), rating,
            setOf(BondFeature.SUBORDINATED))

        val profile = ProfileBuilder.build(bond, null, null, override, now)

        profile.issuerGroup.value shouldBe "issuer-override"
        profile.issuerGroup.source shouldBe ProfileSource.OVERRIDE
        profile.tags shouldBe setOf(FactorTag.BANKS)
        profile.rating!!.value shouldBe rating
        profile.rating!!.source shouldBe ProfileSource.OVERRIDE
        profile.bondFeatures!!.value shouldBe setOf(BondFeature.SUBORDINATED)
        profile.bondFeatures!!.source shouldBe ProfileSource.OVERRIDE
        profile.bondFeaturesKnown shouldBe true
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.profile.ProfileBuilderTest'`
Expected: FAIL — unresolved `ProfileBuilder`, `FactorTags`, and profile-domain types.

- [ ] **Step 3: Implement profile types and builders**

Create `domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/InstrumentProfile.kt`:

```kotlin
package ru.enzolu.invest.domain.instrument

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

// These declarations are the Task 7 domain interface. Do not rename types or fields.
enum class ProfileSource { TINVEST, MOEX_ISS, OVERRIDE, CALC }
data class ProfileField<T>(val value: T, val source: ProfileSource, val asOf: Instant)
// RatingInfo is declared in Task 3 (domain/instrument/RatingInfo.kt); reuse it.
data class InstrumentProfile(
    val uid: InstrumentUid,
    val issuerGroup: ProfileField<String>,
    val issuerKnown: Boolean,
    val sector: String?,
    val tags: Set<FactorTag>,
    val bondFeatures: ProfileField<Set<BondFeature>>?,
    val bondFeaturesKnown: Boolean,
    val governmentBond: Boolean,
    val qualifiedOnly: Boolean,
    val rating: ProfileField<RatingInfo>?,
    val fundFocus: String?,
    val averageTradedValue20: BigDecimal?,
)
```

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/FactorTags.kt`:

```kotlin
package ru.enzolu.invest.analytics.profile

import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.FactorTag

object FactorTags {
    fun of(instrument: Instrument): Set<FactorTag> = buildSet {
        when (instrument.sector) {
            "financial" -> addAll(setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE))
            "real_estate" -> add(FactorTag.RATE_SENSITIVE)
            "energy" -> addAll(setOf(FactorTag.EXPORTERS, FactorTag.OIL_EXPORTERS))
            "materials" -> add(FactorTag.EXPORTERS)
        }
        if (instrument.type == InstrumentType.BOND) add(FactorTag.RATE_SENSITIVE)
        if (instrument.type == InstrumentType.ETF && instrument.fundFocus in setOf("fixed_income", "real_estate")) {
            add(FactorTag.RATE_SENSITIVE)
        }
    }
}
```

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilder.kt`:

```kotlin
package ru.enzolu.invest.analytics.profile

import java.time.Instant
import java.time.ZoneOffset
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

/** Analytics-side override keeps analytics independent of digest YAML types. */
data class ProfileOverride(
    val issuerGroup: String?,
    val tags: Set<FactorTag>?,
    val rating: RatingInfo?,
    val bondFeatures: Set<BondFeature>?,
)

object ProfileBuilder {
    fun build(instrument: Instrument, info: SecurityInfo?, stats: InstrumentStats?, override: ProfileOverride?, now: Instant): InstrumentProfile {
        val issuer = override?.issuerGroup ?: info?.emitterId ?: instrument.emitterId
        val issuerSource = when {
            override?.issuerGroup != null -> ProfileSource.OVERRIDE
            issuer != null -> ProfileSource.MOEX_ISS
            else -> ProfileSource.CALC
        }
        val issuerAsOf = when (issuerSource) {
            ProfileSource.OVERRIDE, ProfileSource.CALC -> now
            ProfileSource.MOEX_ISS -> info?.fetchedAt ?: instrument.updatedAt
            ProfileSource.TINVEST -> instrument.updatedAt
        }
        val bond = instrument.type == InstrumentType.BOND
        val detectedFeatures = buildSet {
            if (BondFlag.FLOATING in instrument.flags) add(BondFeature.FLOATING)
            if (BondFlag.AMORTIZING in instrument.flags) add(BondFeature.AMORTIZING)
            if (BondFlag.PERPETUAL in instrument.flags) add(BondFeature.PERPETUAL)
            if (BondFlag.SUBORDINATED in instrument.flags) add(BondFeature.SUBORDINATED)
            if (info?.secSubtype == "Структурные облигации" || info?.bondType == "Структурная облигация") {
                add(BondFeature.STRUCTURED)
            }
            if (info?.secSubtype == "Облигации с ипотечным покрытием") add(BondFeature.SECURITIZED)
            if (info?.hasDefault == true || info?.hasTechnicalDefault == true) add(BondFeature.DEFAULTED)
        }
        val featureSource = when {
            override?.bondFeatures != null -> ProfileSource.OVERRIDE
            info != null -> ProfileSource.MOEX_ISS
            else -> ProfileSource.TINVEST
        }
        val featureAsOf = when (featureSource) {
            ProfileSource.OVERRIDE, ProfileSource.CALC -> now
            ProfileSource.MOEX_ISS -> info!!.fetchedAt
            ProfileSource.TINVEST -> instrument.updatedAt
        }
        val features = override?.bondFeatures ?: detectedFeatures
        val rating = override?.rating?.let {
            ProfileField(it, ProfileSource.OVERRIDE, it.date.atStartOfDay().toInstant(ZoneOffset.UTC))
        }
        return InstrumentProfile(
            uid = instrument.uid,
            issuerGroup = ProfileField(issuer ?: "uid:${instrument.uid.value}", issuerSource, issuerAsOf),
            issuerKnown = issuer != null,
            sector = instrument.sector,
            tags = override?.tags ?: FactorTags.of(instrument),
            bondFeatures = if (bond) ProfileField(features, featureSource, featureAsOf) else null,
            bondFeaturesKnown = !bond || info != null || override?.bondFeatures != null,
            governmentBond = bond && (info?.securityType == "ofz_bond" || instrument.sector == "government"),
            qualifiedOnly = instrument.qualifiedOnly || info?.qualifiedOnly == true,
            rating = rating,
            fundFocus = instrument.fundFocus,
            averageTradedValue20 = stats?.averageTradedValue20,
        )
    }
}
```

The profile uses issuer fallback `uid:<uid>` with `CALC` and `issuerKnown = false`; override values replace automatic values. `bondFeaturesKnown` is false for a bond without MOEX description unless override supplies features. Government bonds are excluded from corporate rating checks later. Keep `asOf` at source fetch time, override rating date midnight UTC, or `now` for calculated fallback.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.profile.ProfileBuilderTest'`
Expected: BUILD SUCCESSFUL; four profile tests pass.

- [ ] **Step 5: Commit**

```bash
git add domain/src/main/kotlin/ru/enzolu/invest/domain/instrument/InstrumentProfile.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/FactorTags.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilder.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/profile/ProfileBuilderTest.kt
git commit -m "feat: build automatic instrument profiles"
```

### Task 8: Portfolio state and policy checks

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PortfolioState.kt`
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheck.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheckTest.kt`

**Interfaces:**
- Consumes: Task 1 `InvestmentPolicy`, `AssetClass`, `Band`, `LimitLevels`, `FactorTag`, `BondFeature`, `CreditRating`, and all policy domain types; Task 7 `InstrumentProfile`; existing `InstrumentType`, `InstrumentUid`, and `Ratio`.
- Produces (package `ru.enzolu.invest.analytics.policy`): exact `Holding`, `PortfolioState`, `assetClassOf`, `LimitKey`, `LimitRef`, `BreachLevel`, `PolicyDeviation` variants, `PolicyCheck.check(policy, state, currentDrawdown): List<PolicyDeviation>`, and `PolicyCheck.factorExposure(state): Map<FactorTag, Ratio>`.

- [ ] **Step 1: Write the failing tests**

Create `analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheckTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.policy

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.*

class PolicyCheckTest {
    private fun r(value: String) = Ratio(BigDecimal(value))
    private val uid = InstrumentUid("bank-uid")
    private val bank = InstrumentProfile(
        uid, ProfileField("bank-group", ProfileSource.MOEX_ISS, Instant.EPOCH), true, "financial",
        setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE), null, true, false, false, null, null, BigDecimal("20000000"),
    )
    private fun policy() = InvestmentPolicy(
        PolicyStatus.DRAFT,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
            AssetClass.entries.associateWith { Band(r("0.25"), r("0.25")) }, r("0.15"),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(
            LimitLevels(r("0.20"), r("0.30")), LimitLevels(r("0.30"), r("0.40")),
            LimitLevels(r("0.30"), r("0.40")), mapOf(FactorTag.BANKS to LimitLevels(r("0.20"), r("0.30"))),
            LimitLevels(r("0.10"), r("0.20")), r("0.05"),
            LiquidityLimits(BigDecimal("10000000"), BigDecimal("1000000")),
            CreditLimits(CreditRating.parse("A-")!!, setOf(BondFeature.STRUCTURED), r("0.30"), r("0.05")), r("0.0004"),
        ),
        Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
            r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
            setOf(ThesisReviewEvent.REPORT)),
        Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()),
        emptyList(),
    )
    private fun state(value: String = "250", cash: String = "750") = PortfolioState(
        listOf(Holding(uid, InstrumentType.SHARE, BigDecimal.ONE, BigDecimal(value), bank)), BigDecimal(cash),
    )

    @Test
    fun `allocation includes cash and reports each class outside its target band`() {
        val deviations = PolicyCheck.check(policy(), state(), null)

        deviations.filterIsInstance<AllocationBreach>().map { it.assetClass to it.actual }.toSet() shouldBe
            setOf(AssetClass.CASH to r("0.75"))
    }

    @Test
    fun `checks soft and hard position issuer sector and configured factor limits`() {
        val over = state(value = "350", cash = "650")
        val breaches = PolicyCheck.check(policy(), over, null).filterIsInstance<LimitBreach>()

        breaches.map { it.limit.key to it.level }.toSet() shouldContainAll setOf(
            LimitKey.POSITION_SHARE to BreachLevel.HARD,
            LimitKey.ISSUER_SHARE to BreachLevel.SOFT,
            LimitKey.SECTOR_SHARE to BreachLevel.SOFT,
            LimitKey.FACTOR_SHARE to BreachLevel.HARD,
        )
        breaches.first { it.limit.key == LimitKey.POSITION_SHARE }.actual shouldBe r("0.35")
    }

    @Test
    fun `credit liquidity qualification and drawdown rules produce typed deviations`() {
        val bondUid = InstrumentUid("corp")
        val bond = bank.copy(uid = bondUid, issuerGroup = bank.issuerGroup.copy(value = "corp"), sector = "industrial",
            tags = emptySet(), bondFeatures = ProfileField(setOf(BondFeature.STRUCTURED), ProfileSource.MOEX_ISS, Instant.EPOCH),
            bondFeaturesKnown = true, qualifiedOnly = true, rating = null, averageTradedValue20 = null)
        val illiquidBank = bank.copy(averageTradedValue20 = BigDecimal("5000000"))
        val portfolio = PortfolioState(listOf(
            Holding(uid, InstrumentType.SHARE, BigDecimal.ONE, BigDecimal("100"), illiquidBank),
            Holding(bondUid, InstrumentType.BOND, BigDecimal.ONE, BigDecimal("400"), bond),
        ), BigDecimal("500"))

        val deviations = PolicyCheck.check(policy(), portfolio, r("-0.20"))

        deviations shouldContainAll listOf(
            ForbiddenFeatureHeld(bondUid, BondFeature.STRUCTURED), RatingUnknownHeld(bondUid),
            IlliquidHeld(uid, BigDecimal("5000000"), BigDecimal("10000000")),
            IlliquidHeld(bondUid, null, BigDecimal("1000000")), QualifiedOnlyHeld(bondUid),
            DrawdownAlert(r("-0.20"), r("0.15")),
        )
        PolicyCheck.factorExposure(portfolio)[FactorTag.BANKS] shouldBe r("0.10")
    }

    @Test
    fun `disabled liquidity floor does not flag a missing average`() {
        val base = policy()
        val disabled = base.copy(limits = base.limits.copy(liquidity = LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO)))
        val original = state()
        val holding = original.holdings.single()
        val portfolio = original.copy(holdings = listOf(holding.copy(profile = bank.copy(averageTradedValue20 = null))))

        PolicyCheck.check(disabled, portfolio, null).filterIsInstance<IlliquidHeld>() shouldBe emptyList()
    }
}
```

For the allocation test, total is exactly 1,000: shares are 250 / 1,000 = 0.25 and match the 0.25 target; cash is 750 / 1,000 = 0.75, 0.50 above target and outside the 0.25 band. Expected deviations contain only `AssetClass.CASH`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.policy.PolicyCheckTest'`
Expected: FAIL — unresolved `PortfolioState` and `PolicyCheck` symbols.

- [ ] **Step 3: Implement portfolio state and checks**

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PortfolioState.kt`:

```kotlin
package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.policy.AssetClass

data class Holding(val uid: InstrumentUid, val type: InstrumentType, val pieces: BigDecimal, val valueRub: BigDecimal,
                   val profile: InstrumentProfile)
data class PortfolioState(val holdings: List<Holding>, val cashRub: BigDecimal) {
    val totalRub: BigDecimal get() = holdings.fold(cashRub) { total, holding -> total + holding.valueRub }
}

fun assetClassOf(type: InstrumentType): AssetClass = when (type) {
    InstrumentType.SHARE -> AssetClass.SHARES
    InstrumentType.BOND -> AssetClass.BONDS
    InstrumentType.ETF -> AssetClass.FUNDS
    InstrumentType.CURRENCY -> AssetClass.CASH
}
```

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheck.kt`:

```kotlin
package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*

enum class LimitKey(val key: String) {
    POSITION_SHARE("position_share"), ISSUER_SHARE("issuer_share"), SECTOR_SHARE("sector_share"),
    FACTOR_SHARE("factor_share"), TRANCHE_SHARE_OF_CASH("tranche_share_of_cash"),
}
data class LimitRef(val key: LimitKey, val tag: FactorTag? = null)
enum class BreachLevel { SOFT, HARD }
sealed interface PolicyDeviation
data class AllocationBreach(val assetClass: AssetClass, val actual: Ratio, val band: Band) : PolicyDeviation
data class LimitBreach(val limit: LimitRef, val subject: String, val actual: Ratio, val levels: LimitLevels,
                      val level: BreachLevel) : PolicyDeviation
data class CashBelowMinimum(val actual: Ratio, val minimum: Ratio) : PolicyDeviation
data class DrawdownAlert(val current: Ratio, val threshold: Ratio) : PolicyDeviation
data class ForbiddenFeatureHeld(val uid: InstrumentUid, val feature: BondFeature) : PolicyDeviation
data class RatingUnknownHeld(val uid: InstrumentUid) : PolicyDeviation
data class RatingBelowMinimum(val uid: InstrumentUid, val rating: CreditRating, val minimum: CreditRating) : PolicyDeviation
data class FloaterShareBreach(val actual: Ratio, val maximum: Ratio) : PolicyDeviation
data class CorporateIssuerBreach(val issuerGroup: String, val actual: Ratio, val maximum: Ratio) : PolicyDeviation
data class IlliquidHeld(val uid: InstrumentUid, val averageTradedValue: BigDecimal?, val minimum: BigDecimal) : PolicyDeviation
data class QualifiedOnlyHeld(val uid: InstrumentUid) : PolicyDeviation

object PolicyCheck {
    fun check(policy: InvestmentPolicy, state: PortfolioState, currentDrawdown: Ratio?): List<PolicyDeviation> {
        val total = state.totalRub
        if (total.signum() <= 0) return emptyList()
        val result = mutableListOf<PolicyDeviation>()
        fun ratio(value: BigDecimal) = Ratio(value.divide(total, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
        fun addLimit(key: LimitKey, tag: FactorTag? = null, subject: String, value: BigDecimal, levels: LimitLevels) {
            val actual = ratio(value)
            if (actual > levels.soft) result += LimitBreach(LimitRef(key, tag), subject, actual, levels,
                if (actual > levels.hard) BreachLevel.HARD else BreachLevel.SOFT)
        }

        AssetClass.entries.forEach { assetClass ->
            val invested = state.holdings.filter { assetClassOf(it.type) == assetClass }.fold(BigDecimal.ZERO) { a, h -> a + h.valueRub } +
                if (assetClass == AssetClass.CASH) state.cashRub else BigDecimal.ZERO
            val actual = ratio(invested)
            val band = policy.strategic.allocation.getValue(assetClass)
            if ((actual.value - band.target.value).abs() > band.band.value) result += AllocationBreach(assetClass, actual, band)
        }

        state.holdings.forEach { holding ->
            addLimit(LimitKey.POSITION_SHARE, subject = holding.uid.value, value = holding.valueRub, levels = policy.limits.positionShare)
        }
        val eligibleForIssuer = state.holdings.filterNot {
            it.type == InstrumentType.ETF || (it.type == InstrumentType.BOND && it.profile.governmentBond)
        }
        eligibleForIssuer.groupBy { it.profile.issuerGroup.value }.forEach { (issuer, holdings) ->
            addLimit(LimitKey.ISSUER_SHARE, subject = issuer, value = holdings.sumOf { it.valueRub }, levels = policy.limits.issuerShare)
        }
        state.holdings.filter { it.type == InstrumentType.SHARE || (it.type == InstrumentType.BOND && !it.profile.governmentBond) }
            .groupBy { it.profile.sector ?: "unknown" }.forEach { (sector, holdings) ->
                addLimit(LimitKey.SECTOR_SHARE, subject = sector, value = holdings.sumOf { it.valueRub }, levels = policy.limits.sectorShare)
            }
        policy.limits.factorShare.forEach { (tag, levels) ->
            val value = state.holdings.filter { tag in it.profile.tags }.sumOf { it.valueRub }
            addLimit(LimitKey.FACTOR_SHARE, tag, tag.key, value, levels)
        }

        val cashShare = ratio(state.cashRub)
        if (cashShare < policy.limits.minCashShareAfterPlan) {
            result += CashBelowMinimum(cashShare, policy.limits.minCashShareAfterPlan)
        }
        currentDrawdown?.takeIf { it.value <= policy.strategic.maxDrawdownAlert.value.negate() }
            ?.let { result += DrawdownAlert(it, policy.strategic.maxDrawdownAlert) }

        val bonds = state.holdings.filter { it.type == InstrumentType.BOND }
        val corporateBonds = bonds.filterNot { it.profile.governmentBond }
        corporateBonds.forEach { holding ->
            holding.profile.bondFeatures?.value.orEmpty().intersect(policy.limits.credit.forbidden)
                .forEach { result += ForbiddenFeatureHeld(holding.uid, it) }
            val rating = holding.profile.rating?.value?.rating
            when {
                rating == null -> result += RatingUnknownHeld(holding.uid)
                rating < policy.limits.credit.corporateMinRating -> result += RatingBelowMinimum(
                    holding.uid, rating, policy.limits.credit.corporateMinRating)
            }
        }
        val bondValue = bonds.sumOf { it.valueRub }
        if (bondValue.signum() > 0) {
            val floating = bonds.filter { BondFeature.FLOATING in it.profile.bondFeatures?.value.orEmpty() }.sumOf { it.valueRub }
            val share = Ratio(floating.divide(bondValue, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
            if (share > policy.limits.credit.maxFloaterShareOfBonds) {
                result += FloaterShareBreach(share, policy.limits.credit.maxFloaterShareOfBonds)
            }
        }
        corporateBonds.groupBy { it.profile.issuerGroup.value }.forEach { (issuer, holdings) ->
            val share = ratio(holdings.sumOf { it.valueRub })
            if (share > policy.limits.credit.maxCorporateIssuerShare) {
                result += CorporateIssuerBreach(issuer, share, policy.limits.credit.maxCorporateIssuerShare)
            }
        }
        state.holdings.forEach { holding ->
            val minimum = when (holding.type) {
                InstrumentType.SHARE, InstrumentType.ETF -> policy.limits.liquidity.sharesMinAvgDailyValueRub
                InstrumentType.BOND -> policy.limits.liquidity.bondsMinAvgDailyValueRub
                InstrumentType.CURRENCY -> null
            }
            val average = holding.profile.averageTradedValue20
            if (minimum != null && minimum.signum() > 0 && (average == null || average < minimum)) {
                result += IlliquidHeld(holding.uid, average, minimum)
            }
            if (!policy.universe.qualifiedInvestor && holding.profile.qualifiedOnly) result += QualifiedOnlyHeld(holding.uid)
        }
        return result
    }

    /** Sum each tag's held value divided by total portfolio value, largest exposure first. */
    fun factorExposure(state: PortfolioState): Map<FactorTag, Ratio> {
        val total = state.totalRub
        if (total.signum() <= 0) return emptyMap()
        return state.holdings.flatMap { it.profile.tags }.toSet().mapNotNull { tag ->
            val value = state.holdings.filter { tag in it.profile.tags }.sumOf { it.valueRub }
            tag to Ratio(value.divide(total, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
        }.sortedByDescending { it.second }.toMap(LinkedHashMap())
    }
}
```

Use only `BigDecimal` and `Ratio` for analytics; no `Double`. Do not invent a `FeaturesUnknownHeld` deviation: Task 8 reports only explicitly detected forbidden features and unknown ratings; Task 11 separately blocks missing bond features as `HardRule.FEATURES_UNKNOWN` on BUY.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.policy.PolicyCheckTest'`
Expected: BUILD SUCCESSFUL; all allocation, concentration, credit, liquidity, qualification, factor, and drawdown assertions pass.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PortfolioState.kt analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheck.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/PolicyCheckTest.kt
git commit -m "feat: check portfolio against investment policy"
```

### Task 9: Actual broker commission statistics

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionStats.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionCalculatorTest.kt`

**Interfaces:**
- Consumes: existing `Operation` (`parentBrokerOpId`, `state`, `type`, `amount`, `ts`, `instrumentUid`), `OperationType`, `OperationState`, `Instrument`, `InstrumentUid`, `InstrumentType`, `Money`, `Ratio`; exact signature uses `java.time.Instant`.
- Produces: `data class CommissionStats(val days: Int, val fees: Money, val tradeVolume: Money, val rate: Ratio, val byType: Map<InstrumentType, Ratio>)` and `object CommissionCalculator { fun of(operations: List<Operation>, instruments: Map<InstrumentUid, Instrument>, now: Instant, days: Int = 90): CommissionStats? }`.

- [ ] **Step 1: Write the failing tests**

Create `analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionCalculatorTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.*
import ru.enzolu.invest.domain.operation.*

class CommissionCalculatorTest {
    private val uid = InstrumentUid("sber")
    private val now = Instant.parse("2026-11-09T12:00:00Z")
    private val instrument = Instrument(uid, "figi", "SBER", "TQBR", null, InstrumentType.SHARE, "Sber",
        "financial", 1, CurrencyCode.RUB, null, emptySet(), null, now)
    private fun op(id: String, parent: String?, type: OperationType, amount: String, ts: String,
                   state: OperationState = OperationState.EXECUTED) = Operation(
        id, 1, parent, Instant.parse(ts), type, type.name, state, uid, BigDecimal.ONE, null,
        Money.of(amount, CurrencyCode.RUB),
    )

    @Test
    fun `linked RUB fees divide by linked executed trade amounts and respect the window`() {
        val operations = listOf(
            op("buy-1", null, OperationType.BUY, "-1000", "2026-11-01T10:00:00Z"),
            op("fee-1", "buy-1", OperationType.BROKER_FEE, "-0.50", "2026-11-01T10:00:00Z"),
            op("sell-1", null, OperationType.SELL, "500", "2026-11-02T10:00:00Z"),
            op("fee-2", "sell-1", OperationType.BROKER_FEE, "-0.25", "2026-11-02T10:00:00Z"),
            op("old-buy", null, OperationType.BUY, "-10000", "2026-08-10T12:00:00Z"),
            op("old-fee", "old-buy", OperationType.BROKER_FEE, "-50", "2026-08-10T12:00:00Z"),
            op("orphan", "missing-trade", OperationType.BROKER_FEE, "-7", "2026-11-03T10:00:00Z"),
            op("cancelled-fee", "buy-1", OperationType.BROKER_FEE, "-9", "2026-11-03T10:00:00Z", OperationState.CANCELED),
        )

        val stats = CommissionCalculator.of(operations, mapOf(uid to instrument), now)!!

        // 0.50 + 0.25 = 0.75 ₽; 1,000 + 500 = 1,500 ₽; rate = 0.0005.
        stats.days shouldBe 90
        stats.fees shouldBe Money.of("0.75", CurrencyCode.RUB)
        stats.tradeVolume shouldBe Money.of("1500", CurrencyCode.RUB)
        stats.rate shouldBe Ratio(BigDecimal("0.0005"))
        stats.byType shouldBe mapOf(InstrumentType.SHARE to Ratio(BigDecimal("0.0005")))
    }

    @Test
    fun `missing linked trades and foreign currency fees contribute nothing`() {
        val foreignFee = Operation(
            "foreign-fee", 1, "absent", Instant.parse("2026-11-01T10:00:00Z"), OperationType.BROKER_FEE,
            "BROKER_FEE", OperationState.EXECUTED, uid, BigDecimal.ONE, null,
            Money.of("-1", CurrencyCode.USD),
        )
        CommissionCalculator.of(listOf(foreignFee), mapOf(uid to instrument), now) shouldBe null
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.portfolio.CommissionCalculatorTest'`
Expected: FAIL — unresolved `CommissionCalculator` and `CommissionStats`.

- [ ] **Step 3: Implement commission calculation**

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionStats.kt`:

```kotlin
package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

data class CommissionStats(val days: Int, val fees: Money, val tradeVolume: Money, val rate: Ratio,
                           val byType: Map<InstrumentType, Ratio>)

object CommissionCalculator {
    fun of(operations: List<Operation>, instruments: Map<InstrumentUid, Instrument>, now: Instant,
           days: Int = 90): CommissionStats? {
        require(days > 0) { "days must be positive" }
        val from = now.minusSeconds(days.toLong() * 24 * 60 * 60)
        val trades = operations.asSequence().filter {
            it.state == OperationState.EXECUTED && it.type in setOf(OperationType.BUY, OperationType.SELL) &&
                it.amount.currency == CurrencyCode.RUB && it.brokerOpId.isNotBlank()
        }.associateBy { it.accountId to it.brokerOpId }
        val linked = operations.asSequence().filter {
            it.state == OperationState.EXECUTED && it.type == OperationType.BROKER_FEE &&
                it.ts > from && it.ts <= now && it.amount.currency == CurrencyCode.RUB
        }.mapNotNull { fee ->
            val trade = fee.parentBrokerOpId?.let { trades[fee.accountId to it] } ?: return@mapNotNull null
            if (trade.amount.amount.signum() == 0) return@mapNotNull null
            Triple(fee, trade, trade.instrumentUid?.let(instruments::get)?.type)
        }.toList()
        if (linked.isEmpty()) return null
        val fees = linked.fold(BigDecimal.ZERO) { sum, (fee, _, _) -> sum + fee.amount.amount.abs() }
        val volume = linked.map { it.second }.distinctBy { it.accountId to it.brokerOpId }
            .fold(BigDecimal.ZERO) { sum, trade -> sum + trade.amount.amount.abs() }
        if (volume.signum() == 0) return null
        val byType = linked.filter { it.third != null }.groupBy { it.third!! }.mapValues { (_, rows) ->
            val typeFees = rows.fold(BigDecimal.ZERO) { sum, row -> sum + row.first.amount.amount.abs() }
            val typeVolume = rows.map { it.second }.distinctBy { it.accountId to it.brokerOpId }
                .fold(BigDecimal.ZERO) { sum, trade -> sum + trade.amount.amount.abs() }
            Ratio(typeFees.divide(typeVolume, Ratio.SCALE, RoundingMode.HALF_EVEN))
        }
        return CommissionStats(days, Money(fees, CurrencyCode.RUB), Money(volume, CurrencyCode.RUB),
            Ratio(fees.divide(volume, Ratio.SCALE, RoundingMode.HALF_EVEN)), byType)
    }
}
```

Fees and trade volume are absolute RUB amounts. The fee timestamp determines the lookback window `(now - days, now]`; a linked executed trade may precede that window. A fee without an executed linked BUY/SELL, a foreign-currency fee, or a canceled fee contributes nothing. Unknown instrument type remains in totals but is omitted from `byType`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.portfolio.CommissionCalculatorTest'`
Expected: BUILD SUCCESSFUL; both commission tests pass.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionStats.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/portfolio/CommissionCalculatorTest.kt
git commit -m "feat: calculate actual broker commissions"
```

### Task 10: Key-rate accrual and policy benchmark

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmark.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmarkTest.kt`

**Interfaces:**
- Consumes: existing `ru.enzolu.invest.domain.market.KeyRate`, `AssetClass`, `Band`; existing `Ratio` and `BigDecimal`.
- Produces: `KeyRateAccrual.of(rates: List<KeyRate>, from: LocalDate, to: LocalDate): Ratio?` and `PolicyBenchmark.of(allocation: Map<AssetClass, Band>, mcftr: Ratio?, rgbitr: Ratio?, cash: Ratio?): Ratio?`.

- [ ] **Step 1: Write the failing tests**

Create `analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmarkTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band

class PolicyBenchmarkTest {
    private fun r(text: String) = Ratio(BigDecimal(text))
    private fun date(text: String) = LocalDate.parse(text)

    @Test
    fun `key rate accrues simple ACT 365 on every calendar day with rate in effect`() {
        val rates = listOf(KeyRate(date("2026-01-01"), BigDecimal("14")),
            KeyRate(date("2026-01-06"), BigDecimal("15")))

        val accrual = KeyRateAccrual.of(rates, date("2026-01-01"), date("2026-01-11"))

        // Five days at 14% plus five at 15%: (5×0.14 + 5×0.15) / 365 = 1.45 / 365.
        accrual shouldBe Ratio(BigDecimal("0.003972602740"))
    }

    @Test
    fun `key rate needs a rate in effect at start and empty period accrues zero`() {
        KeyRateAccrual.of(listOf(KeyRate(date("2026-01-02"), BigDecimal("14"))),
            date("2026-01-01"), date("2026-01-03")) shouldBe null
        KeyRateAccrual.of(listOf(KeyRate(date("2026-01-01"), BigDecimal("14"))),
            date("2026-01-01"), date("2026-01-01")) shouldBe Ratio.ZERO
    }

    @Test
    fun `benchmark weights share and fund return equally and uses bond and cash series`() {
        val allocation = mapOf(
            AssetClass.SHARES to Band(r("0.50"), r("0.10")),
            AssetClass.BONDS to Band(r("0.30"), r("0.10")),
            AssetClass.FUNDS to Band(r("0.10"), r("0.10")),
            AssetClass.CASH to Band(r("0.10"), r("0.10")),
        )

        // 0.50×0.10 + 0.30×0.20 + 0.10×0.10 + 0.10×0.001 = 0.1201.
        PolicyBenchmark.of(allocation, r("0.10"), r("0.20"), r("0.001")) shouldBe r("0.1201")
        PolicyBenchmark.of(allocation, r("0.10"), null, r("0.001")) shouldBe null
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.returns.PolicyBenchmarkTest'`
Expected: FAIL — unresolved `KeyRateAccrual` and `PolicyBenchmark`.

- [ ] **Step 3: Implement decimal benchmark math**

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmark.kt`:

```kotlin
package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band

object KeyRateAccrual {
    private val DAYS_IN_YEAR = BigDecimal(365)
    fun of(rates: List<KeyRate>, from: LocalDate, to: LocalDate): Ratio? {
        require(!to.isBefore(from)) { "to must not be before from" }
        if (rates.none { !it.date.isAfter(from) }) return null
        if (from == to) return Ratio.ZERO
        val sorted = rates.sortedBy { it.date }
        var day = from
        var sum = BigDecimal.ZERO
        while (day.isBefore(to)) {
            val rate = sorted.lastOrNull { !it.date.isAfter(day) } ?: return null
            // KeyRate is percent per year; simple accrual, no daily compounding; period is [from, to).
            sum += rate.percent.movePointLeft(2).divide(DAYS_IN_YEAR, Ratio.SCALE + 6, RoundingMode.HALF_EVEN)
            day = day.plusDays(1)
        }
        return Ratio(sum)
    }
}

object PolicyBenchmark {
    fun of(allocation: Map<AssetClass, Band>, mcftr: Ratio?, rgbitr: Ratio?, cash: Ratio?): Ratio? {
        if (mcftr == null || rgbitr == null || cash == null) return null
        val shares = allocation[AssetClass.SHARES] ?: return null
        val bonds = allocation[AssetClass.BONDS] ?: return null
        val funds = allocation[AssetClass.FUNDS] ?: return null
        val cashBand = allocation[AssetClass.CASH] ?: return null
        return Ratio(
            shares.target.value.multiply(mcftr.value)
                .add(funds.target.value.multiply(mcftr.value))
                .add(bonds.target.value.multiply(rgbitr.value))
                .add(cashBand.target.value.multiply(cash.value)),
        )
    }
}
```

Use targets only; bands do not alter benchmark weights. Accrual counts calendar days in `[from, to)`, applies the last rate dated on or before each day, and does not compound. Return `null` unless a rate covers `from` and each requested input / allocation class exists.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.returns.PolicyBenchmarkTest'`
Expected: BUILD SUCCESSFUL; all three benchmark tests pass.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmark.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/returns/PolicyBenchmarkTest.kt
git commit -m "feat: calculate policy benchmark returns"
```

### Task 11: Pro-forma trade plan

**Files:**
- Create: `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/ProForma.kt`
- Test: `analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/ProFormaTest.kt`

**Interfaces:**
- Consumes: Task 1 `InvestmentPolicy`, `TradeSide`, `BondFeature`, `AssetClass`, `LimitLevels`, `FactorTag`, `Ratio`; Task 7 `InstrumentProfile`; Task 8 `PortfolioState`, `Holding`, `PolicyCheck`, `LimitRef`, `LimitKey`, `BreachLevel`, `LimitBreach`.
- Produces exactly `ProposedTrade`, `TradeStatus`, `ProFormaNote`, `ReducedToLimit`, `OverrideUsed`, `HardRuleBlock`, `HardRule`, `TradeOutcome`, `ProFormaResult`, and `ProForma.run(policy, state, profiles, trades, tranchePlanOverride = false)` as declared below.

- [ ] **Step 1: Write the failing tests**

Create `analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/ProFormaTest.kt`:

```kotlin
package ru.enzolu.invest.analytics.policy

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.*
import ru.enzolu.invest.domain.policy.*

class ProFormaTest {
    private fun r(value: String) = Ratio(BigDecimal(value))
    private val now = Instant.EPOCH
    private fun profile(uid: InstrumentUid, sector: String? = "financial", tags: Set<FactorTag> = emptySet(),
                        issuer: String = uid.value, bond: Boolean = false, known: Boolean = true,
                        features: Set<BondFeature> = emptySet(), rating: String? = "AAA",
                        liquid: BigDecimal? = BigDecimal("20000000"), qualified: Boolean = false) = InstrumentProfile(
        uid, ProfileField(issuer, ProfileSource.MOEX_ISS, now), true, sector, tags,
        if (bond) ProfileField(features, ProfileSource.MOEX_ISS, now) else null,
        known, false, qualified,
        rating?.let { ProfileField(RatingInfo(CreditRating.parse(it)!!, "agency", java.time.LocalDate.parse("2026-01-01")), ProfileSource.OVERRIDE, now) },
        null, liquid,
    )
    private fun policy(position: LimitLevels = LimitLevels(r("0.20"), r("0.40")),
                       issuer: LimitLevels = LimitLevels(r("1"), r("1")),
                       sector: LimitLevels = LimitLevels(r("1"), r("1")),
                       factor: LimitLevels = LimitLevels(r("1"), r("1")),
                       tranche: LimitLevels = LimitLevels(r("1"), r("1")), minCash: Ratio = Ratio.ZERO,
                       forbidden: Set<BondFeature> = emptySet(), minRating: String = "BBB",
                       shareLiquidity: String = "10000000", bondLiquidity: String = "1000000",
                       qualifiedInvestor: Boolean = false, commission: String = "0") = InvestmentPolicy(
        PolicyStatus.DRAFT,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
            AssetClass.entries.associateWith { Band(r("0.25"), r("0.25")) }, r("0.15"),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(position, issuer, sector, mapOf(FactorTag.BANKS to factor), tranche, minCash,
            LiquidityLimits(BigDecimal(shareLiquidity), BigDecimal(bondLiquidity)),
            CreditLimits(CreditRating.parse(minRating)!!, forbidden, r("1"), r("1")), r(commission)),
        Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
            r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
            setOf(ThesisReviewEvent.REPORT)),
        Universe(qualifiedInvestor, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()), emptyList(),
    )
    private fun state(cash: String = "1000", holdings: List<Holding> = emptyList()) = PortfolioState(holdings, BigDecimal(cash))
    private fun holding(uid: InstrumentUid, pieces: String, value: String, p: InstrumentProfile) =
        Holding(uid, InstrumentType.SHARE, BigDecimal(pieces), BigDecimal(value), p)
    private fun trade(uid: InstrumentUid, lots: Int, priority: Int = 1, side: TradeSide = TradeSide.BUY,
                      lotSize: Int = 1, price: String = "100", overrides: Set<LimitRef> = emptySet()) =
        ProposedTrade(uid, side, lots, lotSize, BigDecimal(price), priority, overrides)
    private fun run(policy: InvestmentPolicy, start: PortfolioState, profiles: Map<InstrumentUid, InstrumentProfile>,
                    vararg trades: ProposedTrade, trancheOverride: Boolean = false) =
        ProForma.run(policy, start, profiles, trades.toList(), trancheOverride)

    @Test
    fun `buy without override reduces to soft position limit`() {
        val uid = InstrumentUid("sber"); val p = profile(uid)
        val result = run(policy(), state(), mapOf(uid to p), trade(uid, 5)).outcomes.single()
        result.status shouldBe TradeStatus.REDUCED
        result.lots shouldBe 2 // 2×100 / 1,000 = 20%; third lot exceeds soft 20%.
        result.notes shouldContain ReducedToLimit(LimitRef(LimitKey.POSITION_SHARE), BreachLevel.SOFT)
    }

    @Test
    fun `soft override accepts soft breach and above hard reduces to hard`() {
        val uid = InstrumentUid("sber"); val p = profile(uid); val ref = LimitRef(LimitKey.POSITION_SHARE)
        val softBreach = run(policy(), state(), mapOf(uid to p), trade(uid, 3, overrides = setOf(ref))).outcomes.single()
        softBreach.status shouldBe TradeStatus.ACCEPTED
        softBreach.lots shouldBe 3 // Portfolio total stays 1,000 with zero commission; holding is 300 / 1,000 = 30%.
        softBreach.notes shouldContain OverrideUsed(ref)

        val aboveHard = run(policy(), state(), mapOf(uid to p), trade(uid, 6, overrides = setOf(ref))).outcomes.single()
        aboveHard.status shouldBe TradeStatus.REDUCED
        aboveHard.lots shouldBe 4 // A buy of 400 / 1,000 = 40% is at hard; 500 / 1,000 exceeds hard.
        aboveHard.notes shouldContain ReducedToLimit(ref, BreachLevel.HARD)
    }

    @Test
    fun `all hard buy gates block with their typed reason`() {
        val uid = InstrumentUid("corp")
        fun blocked(p: InstrumentProfile, pol: InvestmentPolicy = policy()) =
            run(pol, state(), mapOf(uid to p), trade(uid, 1)).outcomes.single().notes
        blocked(profile(uid, bond = true, features = setOf(BondFeature.STRUCTURED)),
            policy(forbidden = setOf(BondFeature.STRUCTURED))) shouldContain HardRuleBlock(HardRule.FORBIDDEN_FEATURE)
        blocked(profile(uid, bond = true, known = false, rating = null)) shouldContain HardRuleBlock(HardRule.FEATURES_UNKNOWN)
        blocked(profile(uid, bond = true, rating = null)) shouldContain HardRuleBlock(HardRule.RATING_UNKNOWN)
        blocked(profile(uid, bond = true, rating = "BB")) shouldContain HardRuleBlock(HardRule.RATING_BELOW_MINIMUM)
        blocked(profile(uid, liquid = null)) shouldContain HardRuleBlock(HardRule.ILLIQUID)
        blocked(profile(uid, qualified = true)) shouldContain HardRuleBlock(HardRule.QUALIFIED_ONLY)
        val noCash = run(policy(), state("99"), mapOf(uid to profile(uid)), trade(uid, 1, price = "100")).outcomes.single()
        noCash.status shouldBe TradeStatus.BLOCKED
        noCash.notes shouldContain HardRuleBlock(HardRule.NOT_ENOUGH_CASH)
    }

    @Test
    fun `available cash caps buy lots and min cash after plan trims lowest priority buy`() {
        val a = InstrumentUid("a"); val b = InstrumentUid("b"); val profiles = mapOf(a to profile(a), b to profile(b))
        val uncappedPosition = LimitLevels(r("1"), r("1"))
        val cashCapped = run(policy(position = uncappedPosition), state(), profiles, trade(a, 15)).outcomes.single()
        cashCapped.status shouldBe TradeStatus.REDUCED
        cashCapped.lots shouldBe 10
        val minimumCash = run(policy(position = uncappedPosition, minCash = r("0.50")), state(), profiles, trade(a, 8)).outcomes.single()
        minimumCash.status shouldBe TradeStatus.REDUCED
        minimumCash.lots shouldBe 5
        minimumCash.notes shouldContain HardRuleBlock(HardRule.MIN_CASH_AFTER_PLAN)
        minimumCash.amountRub shouldBeEqualComparingTo BigDecimal("500")
    }

    @Test
    fun `tranche limit trims lower priority buy and override uses hard tranche cap`() {
        val a = InstrumentUid("a"); val b = InstrumentUid("b"); val profiles = mapOf(a to profile(a), b to profile(b))
        val limited = run(policy(position = LimitLevels(r("1"), r("1")),
            tranche = LimitLevels(r("0.20"), r("0.40"))), state(), profiles,
            trade(a, 1, priority = 1), trade(b, 2, priority = 2))
        limited.outcomes[0].lots shouldBe 1
        limited.outcomes[1].lots shouldBe 1
        limited.outcomes[1].status shouldBe TradeStatus.REDUCED // total buys = 200 / initial cash 1,000 = 20%.
        val overridden = run(policy(position = LimitLevels(r("1"), r("1")),
            tranche = LimitLevels(r("0.20"), r("0.40"))), state(), profiles,
            trade(a, 5), trancheOverride = true)
        overridden.outcomes.single().lots shouldBe 4
        overridden.trancheShare shouldBe r("0.40")
    }

    @Test
    fun `sell caps at held whole lots and blocks when no complete lot is held`() {
        val uid = InstrumentUid("held"); val p = profile(uid)
        val start = state("0", listOf(holding(uid, "25", "2500", p)))
        val sellPolicy = policy(position = LimitLevels(r("0.20"), r("0.40")), issuer = LimitLevels(r("0.20"), r("0.40")),
            sector = LimitLevels(r("0.20"), r("0.40")), factor = LimitLevels(r("0.20"), r("0.40")))
        val sold = run(sellPolicy, start, mapOf(uid to p), trade(uid, 5, side = TradeSide.SELL, lotSize = 10)).outcomes.single()
        sold.status shouldBe TradeStatus.REDUCED
        sold.lots shouldBe 2
        sold.amountRub shouldBeEqualComparingTo BigDecimal("2000")
        val fractional = state("0", listOf(holding(uid, "5", "500", p)))
        val blocked = run(sellPolicy, fractional, mapOf(uid to p), trade(uid, 1, side = TradeSide.SELL, lotSize = 10)).outcomes.single()
        blocked.status shouldBe TradeStatus.BLOCKED
        blocked.notes shouldContain HardRuleBlock(HardRule.NOTHING_TO_SELL)
    }

    @Test
    fun `bond credit caps cannot be overridden`() {
        val uid = InstrumentUid("corp")
        val floater = profile(uid, bond = true, features = setOf(BondFeature.FLOATING))
        val plain = profile(uid, bond = true)
        val base = policy(position = LimitLevels(r("1"), r("1")))
        val policy = base.copy(limits = base.limits.copy(credit = base.limits.credit.copy(
            maxFloaterShareOfBonds = r("0.30"), maxCorporateIssuerShare = r("0.05"),
        )))
        val buy = trade(uid, 1, overrides = setOf(LimitRef(LimitKey.ISSUER_SHARE)))

        run(policy, state(), mapOf(uid to floater), buy).outcomes.single().notes shouldContain
            HardRuleBlock(HardRule.FLOATER_SHARE)
        val blocked = run(policy, state(), mapOf(uid to plain), buy).outcomes.single()
        blocked.status shouldBe TradeStatus.BLOCKED
        blocked.notes shouldContain HardRuleBlock(HardRule.CORPORATE_ISSUER_SHARE)
    }

    @Test
    fun `priority processes earlier trade before lower priority concentration reduction`() {
        val first = InstrumentUid("first"); val second = InstrumentUid("second")
        val p1 = profile(first, sector = "financial", tags = setOf(FactorTag.BANKS))
        val p2 = profile(second, sector = "financial", tags = setOf(FactorTag.BANKS))
        val start = state("1000", listOf(holding(first, "0", "0", p1)))
        val result = run(policy(position = LimitLevels(r("1"), r("1")), sector = LimitLevels(r("1"), r("1")),
            factor = LimitLevels(r("0.20"), r("0.30"))), start, mapOf(first to p1, second to p2),
            trade(first, 1, priority = 1), trade(second, 2, priority = 2))
        result.outcomes[0].lots shouldBe 1
        result.outcomes[1].lots shouldBe 1 // First position is 10% of total; second trade reduces to aggregate bank soft cap 20%.
        result.outcomes[1].status shouldBe TradeStatus.REDUCED
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.policy.ProFormaTest'`
Expected: FAIL — unresolved `ProForma`, trade outcomes, and notes.

- [ ] **Step 3: Implement pro-forma processing**

Create `analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/ProForma.kt`:

```kotlin
package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.TradeSide

data class ProposedTrade(val uid: InstrumentUid, val side: TradeSide, val lots: Int, val lotSize: Int,
                        val unitPriceRub: BigDecimal, val priority: Int,
                        val acceptedOverrides: Set<LimitRef> = emptySet(), val instrumentType: InstrumentType? = null)
enum class TradeStatus { ACCEPTED, REDUCED, BLOCKED }
sealed interface ProFormaNote
data class ReducedToLimit(val limit: LimitRef, val level: BreachLevel) : ProFormaNote
data class OverrideUsed(val limit: LimitRef) : ProFormaNote
data class HardRuleBlock(val reason: HardRule) : ProFormaNote
enum class HardRule { FORBIDDEN_FEATURE, RATING_UNKNOWN, RATING_BELOW_MINIMUM, ILLIQUID, QUALIFIED_ONLY,
    FEATURES_UNKNOWN, FLOATER_SHARE, CORPORATE_ISSUER_SHARE, NOT_ENOUGH_CASH, MIN_CASH_AFTER_PLAN, NOTHING_TO_SELL }
data class TradeOutcome(val trade: ProposedTrade, val status: TradeStatus, val lots: Int,
                       val amountRub: BigDecimal, val notes: List<ProFormaNote>)
data class ProFormaResult(val outcomes: List<TradeOutcome>, val after: PortfolioState,
                         val cashShareAfter: Ratio, val trancheShare: Ratio?)

object ProForma {
    private val ZERO = BigDecimal.ZERO
    private val ONE = BigDecimal.ONE

    fun run(policy: InvestmentPolicy, state: PortfolioState, profiles: Map<InstrumentUid, InstrumentProfile>,
            trades: List<ProposedTrade>, tranchePlanOverride: Boolean = false): ProFormaResult {
        trades.forEach { require(it.lots > 0 && it.lotSize > 0 && it.unitPriceRub.signum() > 0) }
        val initialCash = state.cashRub
        val rows = trades.mapIndexed { index, trade -> MutableOutcome(index, trade) }.toMutableList()
        val ordered = rows.sortedWith(compareBy<MutableOutcome> { it.trade.priority }.thenBy { it.index })
        var current = state
        ordered.forEach { row ->
            val trade = row.trade
            val profile = profiles[trade.uid] ?: current.holdings.firstOrNull { it.uid == trade.uid }?.profile
                ?: error("Missing profile for ${trade.uid}")
            if (trade.side == TradeSide.SELL) {
                val held = current.holdings.firstOrNull { it.uid == trade.uid }
                val heldLots = held?.pieces?.divideToIntegralValue(BigDecimal(trade.lotSize))?.toInt() ?: 0
                val lots = minOf(trade.lots, heldLots)
                if (lots == 0) {
                    row.block(HardRule.NOTHING_TO_SELL)
                } else {
                    row.accept(trade, lots, tradeAmount(trade, lots, policy, buy = false),
                        if (lots < trade.lots) TradeStatus.REDUCED else TradeStatus.ACCEPTED)
                    current = apply(current, trade, lots, profile, policy)
                }
                return@forEach
            }
            hardRule(policy, trade.uid, profile, trade.side)?.let { row.block(it); return@forEach }

            val maxAffordable = affordableLots(current.cashRub, trade, policy)
            val candidateMax = minOf(trade.lots, maxAffordable)
            var chosen = 0
            val requestedViolations = mutableListOf<LimitBreach>()
            var requestedCreditBlocks = emptyList<HardRuleBlock>()
            if (candidateMax > 0) {
                val requestedState = apply(current, trade, candidateMax, profile, policy)
                requestedViolations += limitViolations(policy, requestedState, trade.acceptedOverrides)
                requestedCreditBlocks = creditBlocks(policy, requestedState, profile)
                for (lots in candidateMax downTo 1) {
                    val afterCandidate = apply(current, trade, lots, profile, policy)
                    if (limitViolations(policy, afterCandidate, trade.acceptedOverrides).isEmpty() &&
                        creditBlocks(policy, afterCandidate, profile).isEmpty()) {
                        chosen = lots
                        break
                    }
                }
            }
            if (chosen == 0) {
                row.block(if (maxAffordable == 0) HardRule.NOT_ENOUGH_CASH else null,
                    requestedViolations.map { ReducedToLimit(it.limit, allowedLevel(it.limit, trade.acceptedOverrides)) } +
                        requestedCreditBlocks)
                return@forEach
            }
            val amount = tradeAmount(trade, chosen, policy, buy = true)
            val notes = mutableListOf<ProFormaNote>()
            notes += requestedCreditBlocks
            requestedViolations.map { ReducedToLimit(it.limit, allowedLevel(it.limit, trade.acceptedOverrides)) }.distinct().forEach(notes::add)
            PolicyCheck.check(policy, apply(current, trade, chosen, profile, policy), null)
                .filterIsInstance<LimitBreach>()
                .filter { it.actual > it.levels.soft && it.actual <= it.levels.hard && it.limit in trade.acceptedOverrides }
                .map { OverrideUsed(it.limit) }.distinct().forEach(notes::add)
            row.accept(trade, chosen, amount, if (chosen < trade.lots) TradeStatus.REDUCED else TradeStatus.ACCEPTED, notes)
            current = apply(current, trade, chosen, profile, policy)
        }

        fun rebuild(): PortfolioState = ordered.fold(state) { acc, row ->
            if (row.lots == 0) acc else apply(acc, row.trade, row.lots,
                profiles[row.trade.uid] ?: acc.holdings.first { it.uid == row.trade.uid }.profile, policy)
        }
        fun trancheShare(): Ratio? = if (initialCash.signum() <= 0) null else {
            val buys = rows.filter { it.trade.side == TradeSide.BUY }.fold(ZERO) { sum, row -> sum + row.amount }
            Ratio(buys.divide(initialCash, Ratio.SCALE, RoundingMode.HALF_EVEN))
        }
        val trancheLimit = policy.limits.trancheShareOfCash
        val trancheCap = if (tranchePlanOverride) trancheLimit.hard else trancheLimit.soft
        while (true) {
            current = rebuild()
            val minCashViolation = current.totalRub.signum() > 0 &&
                Ratio(current.cashRub.divide(current.totalRub, Ratio.SCALE, RoundingMode.HALF_EVEN)) < policy.limits.minCashShareAfterPlan
            val share = trancheShare()
            val trancheViolation = share != null && share > trancheCap
            if (!minCashViolation && !trancheViolation) break
            val row = ordered.asReversed().firstOrNull { it.trade.side == TradeSide.BUY && it.lots > 0 } ?: break
            row.lots -= 1
            row.amount = tradeAmount(row.trade, row.lots, policy, buy = true)
            row.status = if (row.lots == 0) TradeStatus.BLOCKED else TradeStatus.REDUCED
            if (minCashViolation) row.notes += HardRuleBlock(HardRule.MIN_CASH_AFTER_PLAN)
            else if (tranchePlanOverride) row.notes += ReducedToLimit(LimitRef(LimitKey.TRANCHE_SHARE_OF_CASH), BreachLevel.HARD)
            else row.notes += ReducedToLimit(LimitRef(LimitKey.TRANCHE_SHARE_OF_CASH), BreachLevel.SOFT)
        }
        current = rebuild()
        val finalShare = if (current.totalRub.signum() <= 0) Ratio.ZERO else
            Ratio(current.cashRub.divide(current.totalRub, Ratio.SCALE, RoundingMode.HALF_EVEN))
        return ProFormaResult(rows.sortedBy { it.index }.map { it.result() }, current, finalShare, trancheShare())
    }

    private data class MutableOutcome(val index: Int, val trade: ProposedTrade, var status: TradeStatus = TradeStatus.BLOCKED,
                                      var lots: Int = 0, var amount: BigDecimal = ZERO,
                                      val notes: MutableList<ProFormaNote> = mutableListOf()) {
        fun block(reason: HardRule?, extra: List<ProFormaNote> = emptyList()) {
            status = TradeStatus.BLOCKED
            lots = 0
            amount = ZERO
            reason?.let { notes += HardRuleBlock(it) }
            notes += extra
        }
        fun accept(original: ProposedTrade, count: Int, value: BigDecimal, result: TradeStatus,
                   extra: List<ProFormaNote> = emptyList()) {
            status = result; lots = count; amount = value; notes += extra
        }
        fun result() = TradeOutcome(trade, status, lots, amount, notes.distinct())
    }

    private fun hardRule(policy: InvestmentPolicy, uid: InstrumentUid, profile: InstrumentProfile,
                         side: ru.enzolu.invest.domain.policy.TradeSide): HardRule? {
        if (side != ru.enzolu.invest.domain.policy.TradeSide.BUY) return null
        val isBond = profile.bondFeatures != null
        // Government bonds skip corporate-credit gates only; liquidity and qualification still apply.
        if (isBond && !profile.governmentBond &&
            profile.bondFeatures?.value.orEmpty().any { it in policy.limits.credit.forbidden }) return HardRule.FORBIDDEN_FEATURE
        // Gate order is intentional and follows §11.4: forbidden, unknown features, unknown/low rating,
        // liquidity, then qualified-investor restriction.
        if (isBond && !profile.governmentBond && !profile.bondFeaturesKnown) return HardRule.FEATURES_UNKNOWN
        if (isBond && !profile.governmentBond) {
            val rating = profile.rating?.value?.rating ?: return HardRule.RATING_UNKNOWN
            if (rating < policy.limits.credit.corporateMinRating) return HardRule.RATING_BELOW_MINIMUM
        }
        val minimum = if (isBond) policy.limits.liquidity.bondsMinAvgDailyValueRub
            else policy.limits.liquidity.sharesMinAvgDailyValueRub
        val average = profile.averageTradedValue20
        if (minimum.signum() > 0 && (average == null || average < minimum)) return HardRule.ILLIQUID
        if (!policy.universe.qualifiedInvestor && profile.qualifiedOnly) return HardRule.QUALIFIED_ONLY
        return null
    }

    private fun limitViolations(policy: InvestmentPolicy, state: PortfolioState, overrides: Set<LimitRef>): List<LimitBreach> =
        PolicyCheck.check(policy, state, null).filterIsInstance<LimitBreach>().filter { breach ->
            val cap = if (breach.limit in overrides) breach.levels.hard else breach.levels.soft
            breach.actual > cap
        }

    private fun creditBlocks(policy: InvestmentPolicy, state: PortfolioState, profile: InstrumentProfile): List<HardRuleBlock> {
        val features = profile.bondFeatures?.value ?: return emptyList()
        return PolicyCheck.check(policy, state, null).mapNotNull { deviation ->
            when {
                deviation is FloaterShareBreach && BondFeature.FLOATING in features -> HardRuleBlock(HardRule.FLOATER_SHARE)
                deviation is CorporateIssuerBreach && !profile.governmentBond &&
                    deviation.issuerGroup == profile.issuerGroup.value -> HardRuleBlock(HardRule.CORPORATE_ISSUER_SHARE)
                else -> null
            }
        }
    }

    private fun allowedLevel(limit: LimitRef, overrides: Set<LimitRef>) =
        if (limit in overrides) BreachLevel.HARD else BreachLevel.SOFT

    private fun affordableLots(cash: BigDecimal, trade: ProposedTrade, policy: InvestmentPolicy): Int {
        val oneLot = BigDecimal(trade.lotSize).multiply(trade.unitPriceRub)
            .multiply(BigDecimal.ONE + policy.limits.commissionRate.value)
        if (oneLot.signum() <= 0 || cash.signum() < 0) return 0
        return cash.divideToIntegralValue(oneLot).toBigInteger().min(java.math.BigInteger.valueOf(trade.lots.toLong())).toInt()
    }

    private fun tradeAmount(trade: ProposedTrade, lots: Int, policy: InvestmentPolicy, buy: Boolean): BigDecimal {
        if (lots == 0) return ZERO
        val gross = BigDecimal(lots).multiply(BigDecimal(trade.lotSize)).multiply(trade.unitPriceRub)
        val multiplier = if (buy) BigDecimal.ONE + policy.limits.commissionRate.value
            else BigDecimal.ONE - policy.limits.commissionRate.value
        return gross.multiply(multiplier)
    }

    private fun apply(state: PortfolioState, trade: ProposedTrade, lots: Int, profile: ru.enzolu.invest.domain.instrument.InstrumentProfile,
                      policy: InvestmentPolicy): PortfolioState {
        val gross = BigDecimal(lots).multiply(BigDecimal(trade.lotSize)).multiply(trade.unitPriceRub)
        val amount = tradeAmount(trade, lots, policy, buy = trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY)
        val old = state.holdings.firstOrNull { it.uid == trade.uid }
        val type = old?.type ?: trade.instrumentType ?: when {
            profile.bondFeatures != null -> InstrumentType.BOND
            profile.fundFocus != null -> InstrumentType.ETF
            else -> InstrumentType.SHARE
        }
        val deltaPieces = BigDecimal(lots).multiply(BigDecimal(trade.lotSize))
        val pieces = (old?.pieces ?: ZERO) + if (trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY) deltaPieces else deltaPieces.negate()
        val value = (old?.valueRub ?: ZERO) + if (trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY) gross else gross.negate()
        val holdings = state.holdings.filterNot { it.uid == trade.uid } +
            if (pieces.signum() > 0 && value.signum() > 0) listOf(Holding(trade.uid, type, pieces, value, profile)) else emptyList()
        val cash = state.cashRub + if (trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY) amount.negate() else amount
        return PortfolioState(holdings, cash)
    }
}
```

`ProForma` treats numeric priority ascending as highest priority first, preserving input order for ties; lower-priority buys are trimmed from the end of that ordering. Buy and sell budgets include commission while holding value changes by clean/gross trade value. SELLs bypass concentration limits and cap at held whole lots. Hard buy gates run before concentration checks. The per-trade bond credit caps cannot be overridden. Pass `instrumentType` for an unheld instrument when known so a fund without `fundFocus` is still a fund. Overall min-cash and tranche checks replay outcomes after trimming. Keep all arithmetic in `BigDecimal` and `Ratio`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :analytics:test --tests 'ru.enzolu.invest.analytics.policy.ProFormaTest'`
Expected: BUILD SUCCESSFUL; all soft/hard override, hard-rule, cash, min-cash, tranche, priority, and SELL-cap tests pass.

- [ ] **Step 5: Commit**

```bash
git add analytics/src/main/kotlin/ru/enzolu/invest/analytics/policy/ProForma.kt analytics/src/test/kotlin/ru/enzolu/invest/analytics/policy/ProFormaTest.kt
git commit -m "feat: evaluate pro-forma portfolio trades"
```

### Task 12: Build policy portfolio state and integrate policy analysis

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioStates.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysis.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysisTest.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt`

**Interfaces:**
- Consumes: Tasks 1–4 policy types, policy/overrides sources and `BrokerAccountType`; Task 7 `ProfileBuilder`, `ProfileOverride`, and `InstrumentProfile`; Tasks 8–10 `PortfolioState`, `PolicyCheck`, `CommissionCalculator`, `PolicyBenchmark`, and `KeyRateAccrual`; existing `MarketStore`, `AccountSync`, `InstrumentStats`, and repositories.
- Produces: `PortfolioStates.of(sync: AccountSync, profiles: Map<InstrumentUid, InstrumentProfile>, fx: (CurrencyCode) -> FxRate?): Pair<PortfolioState, List<InstrumentUid>>`; `PolicyView` and `AccountAnalysis.profiles` / `.policy` as defined below; `PortfolioAnalysis(store, operations, snapshots, instruments, clock, policySource, overridesSource)`; `PolicyProperties` and the Spring source beans.

- [ ] **Step 1: Add failing policy integration tests**

Append the tests below to `PortfolioAnalysisTest.kt`. Keep existing fixture helpers and expectations; make the `account` fixture eligible by adding `brokerType = BrokerAccountType.BROKERAGE` to its constructor. Add the imports and fixture members below before the existing `analysis` property. Append `policySource, overridesSource` after `clock` at both existing `PortfolioAnalysis` calls (the second is in the missing-schedule test):

```kotlin
import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

private fun r(text: String) = Ratio(BigDecimal(text))
private fun testPolicy() = InvestmentPolicy(
    PolicyStatus.APPROVED,
    Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
        AssetClass.entries.associateWith { Band(r("0.25"), r("1")) }, r("0.15"),
        Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
    Limits(
        LimitLevels(r("1"), r("1")), LimitLevels(r("1"), r("1")), LimitLevels(r("1"), r("1")),
        emptyMap(), LimitLevels(r("1"), r("1")), Ratio.ZERO,
        LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
        CreditLimits(CreditRating.parse("AAA")!!, emptySet(), r("1"), r("1")), Ratio.ZERO,
    ),
    Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
        r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
        setOf(ThesisReviewEvent.REPORT)),
    Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()), emptyList(),
)
private val policySource = ru.enzolu.invest.digest.policy.PolicySource {
    ru.enzolu.invest.digest.policy.PolicyLoad.Loaded(testPolicy())
}
private val overridesSource = ru.enzolu.invest.digest.policy.OverridesSource {
    ru.enzolu.invest.digest.policy.OverridesLoad.Loaded(emptyMap())
}
```

This policy has four targets of 0.25 (sum exactly 1), permissive soft/hard limits of 1, no credit exclusions or liquidity floor, minimum corporate rating `AAA`, and zero commission. Then add these tests:

```kotlin
@Test
fun `analysis exposes profiles checks policy commission and benchmark when policy loads`() {
    given()
    val result = analysis.analyze(sync)

    result.profiles.keys shouldBe known.keys
    result.profiles.getValue(SBER).sector shouldBe "financial"
    val view = result.policy!!
    view.load shouldBe ru.enzolu.invest.digest.policy.PolicyLoad.Loaded(testPolicy())
    view.deviations shouldBe emptyList()
    view.overridesErrors shouldBe emptyList()
    view.benchmark shouldBe null // RGBITR has no return series in this fixture.
    view.unvalued shouldBe emptyList()

    val buy = operation("buy-fee-test", "2026-10-01T09:00:00Z", OperationType.BUY, "-1000", SBER, "1")
    operations.saveAll(listOf(buy, buy.copy(brokerOpId = "fee-test", parentBrokerOpId = "buy-fee-test",
        type = OperationType.BROKER_FEE, amount = rub("-10"))))
    val withFee = analysis.analyze(sync)
    withFee.policy!!.commission!!.fees shouldBe rub("10")
}

@Test
fun `invalid policy still builds profiles but emits no policy deviations`() {
    given()
    val invalid = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC),
        ru.enzolu.invest.digest.policy.PolicySource { ru.enzolu.invest.digest.policy.PolicyLoad.Invalid(listOf("limits.position_share.soft: ошибка")) },
        overridesSource)

    val result = invalid.analyze(sync)

    result.profiles.keys shouldBe known.keys
    val view = result.policy!!
    view.deviations shouldBe emptyList()
    view.load shouldBe ru.enzolu.invest.digest.policy.PolicyLoad.Invalid(listOf("limits.position_share.soft: ошибка"))
}

@Test
fun `non eligible DFA and empty accounts have no policy view`() {
    given()
    val dfa = analysis.analyze(sync.copy(account = account.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA)))
    val emptySnapshot = snapshot.copy(positions = emptyList(), cash = rub("0"), totalValue = rub("0"))
    val empty = analysis.analyze(sync.copy(snapshot = emptySnapshot))

    dfa.policy shouldBe null
    empty.policy shouldBe null
}

@Test
fun `state reports unresolved instruments and missing profiles as unvalued`() {
    given()
    val profiles = analysis.analyze(sync).profiles
    val (_, withoutCatalogue) = PortfolioStates.of(sync.copy(instruments = sync.instruments - SBER), profiles) { null }
    val (_, withoutProfile) = PortfolioStates.of(sync, profiles - SBER) { null }

    (SBER in withoutCatalogue) shouldBe true
    (SBER in withoutProfile) shouldBe true
}
```

In `InvestPropertiesTest.kt`, import `java.nio.file.Path` and add:

```kotlin
@Test
fun `policy paths default to mounted read-only config files`() {
    PolicyProperties() shouldBe PolicyProperties(
        path = Path.of("/app/config/policy.yaml"),
        overridesPath = Path.of("/app/config/instrument-overrides.yaml"),
    )
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.analysis.PortfolioAnalysisTest'`
Expected: FAIL — `PolicyView` / profiles and the additional `PortfolioAnalysis` source parameters are unresolved.

- [ ] **Step 3: Implement state conversion and analysis integration**

Create `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioStates.kt`:

```kotlin
package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import ru.enzolu.invest.analytics.policy.Holding
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

object PortfolioStates {
    internal fun isEligible(sync: AccountSync): Boolean =
        sync.account.brokerType in setOf(BrokerAccountType.BROKERAGE, BrokerAccountType.IIS) &&
            with(sync.snapshot) { positions.isNotEmpty() || cash.amount.signum() != 0 || totalValue.amount.signum() != 0 }

    fun of(sync: AccountSync, profiles: Map<ru.enzolu.invest.domain.instrument.InstrumentUid, InstrumentProfile>,
           fx: (CurrencyCode) -> FxRate?): Pair<PortfolioState, List<ru.enzolu.invest.domain.instrument.InstrumentUid>> {
        val base = CurrencyCode.RUB
        val unvalued = mutableListOf<ru.enzolu.invest.domain.instrument.InstrumentUid>()
        fun convert(money: Money): Money? = if (money.currency == base) money else
            fx(money.currency)?.takeIf { it.from == money.currency && it.to == base }?.convert(money)
        val holdings = sync.snapshot.positions.mapNotNull { position ->
            val profile = profiles[position.instrumentUid] ?: run { unvalued += position.instrumentUid; return@mapNotNull null }
            val instrument = sync.instruments[position.instrumentUid] ?: run { unvalued += position.instrumentUid; return@mapNotNull null }
            val market = convert(position.marketValue)
            val accrued = position.accruedInterest?.let(::convert)
            val value = when {
                market == null -> null
                position.accruedInterest != null && accrued == null -> null
                accrued != null -> market.amount + accrued.amount
                else -> market.amount
            }
            if (value == null) {
                unvalued += position.instrumentUid
                null
            } else Holding(position.instrumentUid, instrument.type, position.quantity, value, profile)
        }
        val cash = convert(sync.snapshot.cash)?.amount ?: BigDecimal.ZERO
        return PortfolioState(holdings, cash) to unvalued.distinct()
    }
}
```

Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysis.kt` by extending the account result, constructor, and return path. Keep the existing calculations and constructor order; append source parameters after `clock`:

```kotlin
// New imports in PortfolioAnalysis.kt:
import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PolicyDeviation
import ru.enzolu.invest.analytics.portfolio.CommissionCalculator
import ru.enzolu.invest.analytics.portfolio.CommissionStats
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.analytics.profile.ProfileOverride
import ru.enzolu.invest.analytics.returns.KeyRateAccrual
import ru.enzolu.invest.analytics.returns.PolicyBenchmark
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.FactorTag

data class PolicyView(
    val load: PolicyLoad,
    val overridesErrors: List<String>,
    val deviations: List<PolicyDeviation>,
    val factorExposure: Map<FactorTag, Ratio>,
    val commission: CommissionStats?,
    val benchmark: Ratio?,
    val unvalued: List<InstrumentUid>,
)

// Append to AccountAnalysis after cashCost:
val profiles: Map<InstrumentUid, InstrumentProfile> = emptyMap(),
val policy: PolicyView? = null,

// Append after clock in PortfolioAnalysis:
private val policySource: PolicySource,
private val overridesSource: OverridesSource,
```

Keep the existing one-argument entry point and move its body to the internal overload so `/check` can pass the same loaded files throughout one request:

```kotlin
fun analyze(sync: AccountSync): AccountAnalysis = analyze(sync, policySource.load(), overridesSource.load())

internal fun analyze(sync: AccountSync, policyLoad: PolicyLoad, overridesLoad: OverridesLoad): AccountAnalysis {
```

The existing body follows the new opening brace. Change `private companion object` to `internal companion object` so the check service can reuse `HISTORY_DAYS` and `FX_LOOKBACK_DAYS`; keep the other companion members private. In that body, extract `val traded = instruments.findByUids(ops.mapNotNull { it.instrumentUid }.toSet())` and start the existing `tradedFunds` pipeline with `traded`. Immediately before constructing `AccountAnalysis`, add:

```kotlin
val accountReturns = returns(snapshot, ops)
val heldUids = snapshot.positions.map { it.instrumentUid }.toSet()
val profileInstruments = sync.instruments.filterKeys { it in heldUids }
val overrides = (overridesLoad as? OverridesLoad.Loaded)?.overrides.orEmpty()
val profiles = profileInstruments.mapValues { (_, instrument) ->
    val override = (instrument.ticker.uppercase().let(overrides::get)
        ?: instrument.isin?.uppercase()?.let(overrides::get))?.let {
        ProfileOverride(it.issuerGroup, it.tags, it.rating, it.bondFeatures)
    }
    val seriesInfo = MarketDataSync.seriesOf(instrument)?.let { infos[it.secid] }
    val stats = views.firstOrNull { it.position.instrumentUid == instrument.uid }?.stats
    ProfileBuilder.build(instrument, seriesInfo, stats, override, now)
}
val policyView = if (!PortfolioStates.isEligible(sync)) null else {
    val fxByCurrency = fx
    val (policyState, unvalued) = PortfolioStates.of(sync, profiles) { currency -> fxByCurrency[currency] }
    val loadedPolicy = (policyLoad as? PolicyLoad.Loaded)?.policy
    val currentDrawdown = accountReturns.twr?.currentDrawdown
    val policyBenchmark = loadedPolicy?.let { policy ->
        accountReturns.twr?.let { twr ->
            val rgbitr = indexReturn("RGBITR", "SNDX", twr.from, twr.to)
            val keyRates = store.keyRates.findRange(twr.from.minusDays(400), twr.to)
            val cashReturn = KeyRateAccrual.of(keyRates, twr.from, twr.to)
            PolicyBenchmark.of(policy.strategic.allocation, accountReturns.mcftr, rgbitr, cashReturn)
        }
    }
    PolicyView(
        load = policyLoad,
        overridesErrors = (overridesLoad as? OverridesLoad.Invalid)?.errors.orEmpty(),
        deviations = loadedPolicy?.let { PolicyCheck.check(it, policyState, currentDrawdown) }.orEmpty(),
        factorExposure = PolicyCheck.factorExposure(policyState),
        commission = CommissionCalculator.of(ops, traded.associateBy { it.uid }, now),
        benchmark = policyBenchmark,
        unvalued = unvalued,
    )
}
```

Add this private helper to `PortfolioAnalysis` for index returns (bars are already stored; no HTTP call):

```kotlin
private fun indexReturn(secid: String, board: String, from: LocalDate, to: LocalDate): Ratio? {
    val bars = store.bars.findRange(secid, board, from.minusDays(BENCHMARK_LOOKBACK_DAYS), to).sortedBy { it.date }
    val start = bars.lastOrNull { it.date <= from } ?: return null
    val end = bars.lastOrNull { it.date <= to } ?: return null
    if (end.date <= start.date) return null
    return Ratio(end.close.divide(start.close, BigMath.MC) - BigDecimal.ONE)
}
```

Set `returns = accountReturns`, `profiles = profiles`, and `policy = policyView` in the `AccountAnalysis` return. The policy section applies only to non-empty BROKERAGE/IIS accounts. Accounts migrated as OTHER remain out of scope in stored-snapshot fallback until the next live sync identifies them. Missing/invalid policy still yields profile, factor and commission data but no policy deviations. FX conversion treats market value and accrued interest separately and reports a holding as unvalued if either required conversion is missing.

In `InvestProperties.kt`, import `java.nio.file.Path` and append:

```kotlin
@ConfigurationProperties("invest.policy")
data class PolicyProperties(
    val path: Path = Path.of("/app/config/policy.yaml"),
    val overridesPath: Path = Path.of("/app/config/instrument-overrides.yaml"),
)
```

In `DigestConfig.kt`, import `PolicySource`, `FilePolicySource`, `OverridesSource`, and `FileOverridesSource` from `ru.enzolu.invest.digest.policy`. Add the two source beans and replace `portfolioAnalysis`:

```kotlin
@Bean
fun policySource(properties: PolicyProperties): PolicySource = FilePolicySource(properties.path)

@Bean
fun overridesSource(properties: PolicyProperties): OverridesSource = FileOverridesSource(properties.overridesPath)

@Bean
fun portfolioAnalysis(store: MarketStore, operations: OperationRepository, snapshots: PortfolioSnapshotRepository,
    instruments: InstrumentRepository, clock: Clock, policySource: PolicySource, overridesSource: OverridesSource) =
    PortfolioAnalysis(store, operations, snapshots, instruments, clock, policySource, overridesSource)
```

The application already scans configuration properties. An absent policy file returns `PolicyLoad.Missing`, so the app can start without a config mount.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.analysis.PortfolioAnalysisTest'`
Expected: BUILD SUCCESSFUL; all existing portfolio-analysis tests and the new state and policy cases pass.

Run: `./gradlew :app:test --tests 'ru.enzolu.invest.config.InvestPropertiesTest'`
Expected: BUILD SUCCESSFUL; path defaults and existing properties tests pass.

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioStates.kt digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysis.kt digest/src/test/kotlin/ru/enzolu/invest/digest/analysis/PortfolioAnalysisTest.kt app/src/main/kotlin/ru/enzolu/invest/config/InvestProperties.kt app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt app/src/test/kotlin/ru/enzolu/invest/config/InvestPropertiesTest.kt
git commit -m "feat: add policy checks to portfolio analysis"
```


---

### Task 13: Render policy, benchmark, factor exposure, and actual commission in `/portfolio`

**Files:**
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/Labels.kt`
- Modify: `digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioReport.kt`
- Modify: `digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioReportTest.kt`

**Interfaces:**
- Consumes: `AccountAnalysis.policy`; `PolicyView(load, overridesErrors, deviations, factorExposure, commission, benchmark, unvalued)`; `PolicyLoad.Loaded`, `.Missing`, `.Invalid`; `InvestmentPolicy`; `AllocationBreach`, `LimitBreach`, `CashBelowMinimum`, `DrawdownAlert`, `ForbiddenFeatureHeld`, `RatingUnknownHeld`, `RatingBelowMinimum`, `FloaterShareBreach`, `CorporateIssuerBreach`, `IlliquidHeld`, `QualifiedOnlyHeld`; `FactorTag`; `CommissionStats`; `AssetClass` and `Band` from Task 1; existing `PortfolioReport`, `PortfolioRenderer`, `RuFormat`, `escapeHtml`.
- Produces: `/portfolio` renders policy status and checks without changing existing non-policy output; TWR line adds simplified policy benchmark when available. Russian factor labels and asset-class labels live in `Labels`. T-Invest sector-code mapping stays private to `analytics/profile/FactorTags.kt`; the report reuses `Labels.sector()` only for the existing allocation display.

- [ ] **Step 1: Add full-text report tests first**

Add this fixture and these cases to `PortfolioReportTest`; existing `fullAnalysis`, `report`, `rub`, `pct`, and `nb` fixtures already exist. Add required imports from `ru.enzolu.invest.domain.policy`, `ru.enzolu.invest.digest.policy` (`PolicyLoad`), `ru.enzolu.invest.digest.analysis` (`PolicyView`), `ru.enzolu.invest.analytics.policy` (deviation types), and `ru.enzolu.invest.analytics.portfolio` (`CommissionStats`).

```kotlin
private fun draftPolicy(status: PolicyStatus = PolicyStatus.DRAFT) = InvestmentPolicy(
    status = status,
    strategic = Strategic(
        horizonYears = 5, riskProfile = RiskProfile.MODERATE,
        contributions = Contributions(BigDecimal("10000"), 10),
        allocation = linkedMapOf(
            AssetClass.SHARES to Band(pct("50"), pct("10")),
            AssetClass.BONDS to Band(pct("30"), pct("10")),
            AssetClass.FUNDS to Band(pct("10"), pct("5")),
            AssetClass.CASH to Band(pct("10"), pct("5")),
        ),
        maxDrawdownAlert = pct("15"),
        rebalancing = Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH),
    ),
    limits = Limits(
        positionShare = LimitLevels(pct("8"), pct("12")),
        issuerShare = LimitLevels(pct("12"), pct("18")),
        sectorShare = LimitLevels(pct("25"), pct("35")),
        factorShare = mapOf(FactorTag.BANKS to LimitLevels(pct("20"), pct("30"))),
        trancheShareOfCash = LimitLevels(pct("10"), pct("20")),
        minCashShareAfterPlan = pct("5"),
        liquidity = LiquidityLimits(BigDecimal("10000000"), BigDecimal("1000000")),
        credit = CreditLimits(CreditRating.parse("A-")!!,
            setOf(BondFeature.SUBORDINATED, BondFeature.PERPETUAL, BondFeature.STRUCTURED, BondFeature.DEFAULTED),
            pct("30"), pct("5")),
        commissionRate = Ratio(BigDecimal("0.0004")),
    ),
    tactical = Tactical(
        minConfidence = mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM),
        stagedBuying = StagedBuying(3, 5), buyOnDipsDrawdownFrom20dHigh = pct("5"),
        preCatalystBuy = PreCatalystBuy(true, Confidence.HIGH),
        averagingDown = AveragingDown(true, pct("10"), 30, 2),
        thesisReviewOn = setOf(ThesisReviewEvent.REPORT, ThesisReviewEvent.DIVIDEND_CHANGE,
            ThesisReviewEvent.INVALIDATION, ThesisReviewEvent.REVIEW_DUE),
    ),
    universe = Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true,
        setOf(CurrencyCode.RUB), 5, 2, 60, emptySet()),
    rules = emptyList(),
)

@Test
fun `policy view renders draft section and benchmark on TWR line`() {
    val loaded = draftPolicy()
    val policy = PolicyView(
        load = PolicyLoad.Loaded(loaded),
        overridesErrors = emptyList(),
        deviations = listOf(AllocationBreach(AssetClass.BONDS, pct("5.37"), Band(pct("30"), pct("10")))),
        factorExposure = linkedMapOf(
            FactorTag.BANKS to pct("9.8"), FactorTag.RATE_SENSITIVE to pct("30.5"),
            FactorTag.EXPORTERS to pct("6"), FactorTag.OIL_EXPORTERS to pct("2.7"),
        ),
        commission = CommissionStats(
            days = 90, fees = rub("1"), tradeVolume = rub("2500"), rate = Ratio(BigDecimal("0.0004")),
            byType = mapOf(InstrumentType.SHARE to Ratio(BigDecimal("0.0004"))),
        ),
        benchmark = pct("-1.1"),
        unvalued = emptyList(),
    )

    report.render(listOf(fullAnalysis.copy(policy = policy)), stale = false) shouldBe nb(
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
        Эмитенты: Деньги 88,3 % · SBER 6,1 % · RU000A10F397 4,2 % · SU26233RMFS5 1,2 % · TRUR@ 0,2 % · остальные 0,0 %
        Валюты: RUB 100,0 %
        <b>Политика</b> · черновик
        Классы: акции 6,1 % (цель 50 % ± 10) ⚠️ · облигации 5,4 % (цель 30 % ± 10) ⚠️ · фонды 0,2 % (цель 10 % ± 5) ⚠️ · деньги 88,3 % (цель 10 % ± 5) ⚠️
        Факторы: банки 9,8 % · чувствительные к ставке 30,5 % · экспортёры 6,0 % · нефтеэкспортёры 2,7 %
        ⚠️ Доля класса «облигации» 5,4 % вне диапазона цели 30 % ± 10
        ⚠️ Проверки рассчитаны по черновику и не означают согласование политики
        Комиссия за 90 дней: 0,040 % от оборота (в политике 0,04 %)
        <b>Доходность</b>
        XIRR с первой операции: -0,8 % годовых
        TWR с 28.10.2026: +7,3 % · MCFTR -0,5 % · бенчмарк политики −1,1 % (упрощённый) · просадка от пика: макс. -1,0 %, сейчас 0,0 %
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
fun `invalid policy and dynamic deviation values are safely rendered`() {
    val invalid = PolicyView(
        load = PolicyLoad.Invalid(listOf("limits.position_share.soft меньше hard <ошибка>")),
        overridesErrors = emptyList(), deviations = emptyList(), factorExposure = emptyMap(),
        commission = null, benchmark = null, unvalued = emptyList(),
    )
    report.render(listOf(fullAnalysis.copy(policy = invalid)), stale = false) shouldContain
        "⚠️ Политика не загружена: limits.position_share.soft меньше hard &lt;ошибка&gt;"

    val loaded = PolicyView(
        load = PolicyLoad.Loaded(draftPolicy(PolicyStatus.APPROVED)),
        overridesErrors = emptyList(),
        deviations = listOf(LimitBreach(
            LimitRef(LimitKey.ISSUER_SHARE), "SBER & <issuer>", pct("31"),
            LimitLevels(pct("20"), pct("30")), BreachLevel.HARD,
        )),
        factorExposure = emptyMap(), commission = null, benchmark = null, unvalued = emptyList(),
    )
    report.render(listOf(fullAnalysis.copy(policy = loaded)), stale = false) shouldContain
        "⚠️ эмитент SBER &amp; &lt;issuer&gt;: 31,0 %, жёсткий лимит"
}
```

The code above constructs typed test policy with required fields. Imports must include the named types from `ru.enzolu.invest.domain.policy`, `ru.enzolu.invest.digest.policy`, and `ru.enzolu.invest.analytics.portfolio` (`CommissionStats` is in `analytics.portfolio`). Add imports for `InstrumentType`, `CurrencyCode`, `Ratio`, `BigDecimal`, and `CreditRating` if not already present. Retain tests for existing output with `policy == null` unchanged.

- [ ] **Step 2: Run the report tests and confirm they fail**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.render.PortfolioReportTest'`
Expected: FAIL — assertion failure because `PortfolioReport` has no policy section yet.

- [ ] **Step 3: Add labels and render the policy view**

In `Labels.kt`, import `AssetClass` and `FactorTag` from `ru.enzolu.invest.domain.policy` and add the two labels below. In `PortfolioReport.kt`, add imports for `java.math.BigDecimal`, `ru.enzolu.invest.analytics.policy.*`, `ru.enzolu.invest.digest.policy.PolicyLoad`, and `AssetClass`, `FactorTag`, and `PolicyStatus` from `ru.enzolu.invest.domain.policy`. Keep T-Invest sector mapping in Task 7’s `FactorTags`; do not make `analytics` depend on `digest`. Keep existing labels and unknown-key fallback. In `PortfolioReport.kt`, append `policy(analysis)` after optional allocation block and before returns; add the policy benchmark suffix sourced from `analysis.policy?.benchmark` to the existing TWR string. Implement this renderer and add its imports; preserve existing methods:

```kotlin
private fun policy(analysis: AccountAnalysis): List<String> {
    val view = analysis.policy ?: return emptyList()
    val loaded = view.load as? PolicyLoad.Loaded
    if (loaded == null) {
        val errors = when (val load = view.load) {
            is PolicyLoad.Missing -> listOf("файл не найден: ${load.path}")
            is PolicyLoad.Invalid -> load.errors
            is PolicyLoad.Loaded -> error("unreachable")
        }
        return listOf("⚠️ Политика не загружена: ${escapeHtml(errors.joinToString("; "))}")
    }

    val policy = loaded.policy
    val lines = mutableListOf("<b>Политика</b> · ${if (policy.status == PolicyStatus.DRAFT) "черновик" else "утверждена"}")
    val actual = buildMap<AssetClass, Ratio> {
        analysis.allocation?.byClass.orEmpty().forEach { slice ->
            val assetClass = when (slice.key) {
                "SHARE" -> AssetClass.SHARES
                "BOND" -> AssetClass.BONDS
                "ETF" -> AssetClass.FUNDS
                AllocationCalculator.CASH, "CURRENCY" -> AssetClass.CASH
                else -> null
            }
            assetClass?.let { put(it, get(it)?.plus(slice.weight) ?: slice.weight) }
        }
    }
    lines += "Классы: " + listOf(AssetClass.SHARES, AssetClass.BONDS, AssetClass.FUNDS, AssetClass.CASH).joinToString(" · ") { assetClass ->
        val label = Labels.policyAssetClass(assetClass)
        val band = policy.strategic.allocation.getValue(assetClass)
        val share = actual[assetClass]
        if (share == null) {
            "$label нет данных (цель ${RuFormat.number(band.target.toPercent(), 0)} % ± ${RuFormat.number(band.band.toPercent(), 0)})"
        } else buildString {
            append("$label ${RuFormat.percent(share)} (цель ${RuFormat.number(band.target.toPercent(), 0)} % ± ${RuFormat.number(band.band.toPercent(), 0)})")
            if (share < Ratio(band.target.value - band.band.value) || share > Ratio(band.target.value + band.band.value)) append(" ⚠️")
        }
    }
    if (view.factorExposure.isNotEmpty()) {
        lines += "Факторы: " + FactorTag.entries.filter { it in view.factorExposure }.joinToString(" · ") { tag ->
            "${Labels.factor(tag)} ${RuFormat.percent(view.factorExposure.getValue(tag))}"
        }
    }
    view.deviations.forEach { lines += deviation(analysis, it) }
    if (loaded.policy.status == PolicyStatus.DRAFT && view.deviations.isNotEmpty()) {
        lines += "⚠️ Проверки рассчитаны по черновику и не означают согласование политики"
    }
    if (view.overridesErrors.isNotEmpty()) {
        lines += "⚠️ Переопределения профиля: ${escapeHtml(view.overridesErrors.joinToString("; "))}"
    }
    if (view.unvalued.isNotEmpty()) {
        lines += "⚠️ Не учтены в проверках политики: " + tickers(analysis, view.unvalued)
    }
    view.commission?.let { stats ->
        val target = policy.limits.commissionRate
        val actualRate = stats.rate
        val differsByMoreThanTenPercent = if (target.value.signum() == 0) {
            actualRate.value.signum() != 0
        } else {
            actualRate.value.subtract(target.value).abs().divide(target.value, java.math.MathContext.DECIMAL128) > BigDecimal("0.10")
        }
        lines += "Комиссия за ${stats.days} дней: ${RuFormat.number(actualRate.toPercent(), 3)} % от оборота " +
            "(в политике ${RuFormat.number(target.toPercent(), 2)} %)" +
            if (differsByMoreThanTenPercent) " · ⚠️ отличается от политики более чем на 10 %" else ""
    }
    return lines
}

private fun deviation(analysis: AccountAnalysis, value: PolicyDeviation): String = when (value) {
    is AllocationBreach -> "⚠️ Доля класса «${Labels.policyAssetClass(value.assetClass).lowercase()}» ${RuFormat.percent(value.actual)} " +
        "вне диапазона цели ${RuFormat.number(value.band.target.toPercent(), 0)} % ± ${RuFormat.number(value.band.band.toPercent(), 0)}"
    is LimitBreach -> {
        val label = when (value.limit.key) {
            LimitKey.POSITION_SHARE -> "позиция"
            LimitKey.ISSUER_SHARE -> "эмитент"
            LimitKey.SECTOR_SHARE -> "сектор"
            LimitKey.FACTOR_SHARE -> "фактор ${value.limit.tag?.let(Labels::factor) ?: ""}".trim()
            LimitKey.TRANCHE_SHARE_OF_CASH -> "транш от денег"
        }
        val subject = if (value.limit.key == LimitKey.FACTOR_SHARE) "" else " ${escapeHtml(value.subject)}"
        "⚠️ $label$subject: ${RuFormat.percent(value.actual)}, ${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"} лимит"
    }
    is CashBelowMinimum -> "⚠️ Доля денег ${RuFormat.percent(value.actual)} ниже минимума ${RuFormat.percent(value.minimum)}"
    is DrawdownAlert -> "⚠️ Просадка ${RuFormat.percent(value.current)} достигла порога ${RuFormat.percent(value.threshold)}"
    is ForbiddenFeatureHeld -> "⚠️ ${ticker(analysis, value.uid)}: запрещённая характеристика ${value.feature.key}"
    is RatingUnknownHeld -> "⚠️ ${ticker(analysis, value.uid)}: рейтинг неизвестен"
    is RatingBelowMinimum -> "⚠️ ${ticker(analysis, value.uid)}: рейтинг ${value.rating.grade} ниже минимума ${value.minimum.grade}"
    is FloaterShareBreach -> "⚠️ Доля флоатеров ${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
    is CorporateIssuerBreach -> "⚠️ Эмитент ${escapeHtml(value.issuerGroup)}: ${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
    is IlliquidHeld -> "⚠️ ${ticker(analysis, value.uid)}: ликвидность ${value.averageTradedValue?.let { nbMoney(it) } ?: "нет данных"}, минимум ${nbMoney(value.minimum)} ₽"
    is QualifiedOnlyHeld -> "⚠️ ${ticker(analysis, value.uid)} доступен только квалифицированным инвесторам"
}

private fun nbMoney(value: BigDecimal): String = RuFormat.number(value, 0)
```

In `Labels.kt`, add:

```kotlin
fun policyAssetClass(assetClass: AssetClass): String = when (assetClass) {
    AssetClass.SHARES -> "акции"
    AssetClass.BONDS -> "облигации"
    AssetClass.FUNDS -> "фонды"
    AssetClass.CASH -> "деньги"
}

fun factor(tag: FactorTag): String = when (tag) {
    FactorTag.BANKS -> "банки"
    FactorTag.RATE_SENSITIVE -> "чувствительные к ставке"
    FactorTag.EXPORTERS -> "экспортёры"
    FactorTag.OIL_EXPORTERS -> "нефтеэкспортёры"
}
```

`RuFormat.number(value, 0)` must omit the decimal separator. Replace its shared `decimal` helper in `RuFormat.kt`; keep the existing rounding for nonzero scales:

```kotlin
private fun decimal(value: BigDecimal, scale: Int): String {
    val pattern = if (scale == 0) "#,##0" else "#,##0." + "0".repeat(scale)
    return format(pattern, value.setScale(scale, RoundingMode.HALF_EVEN))
}
```

In `returns`, compute the formatted `analysis.policy?.benchmark` after MCFTR when non-null, replacing the ASCII minus only for this label:

```kotlin
val policyBenchmark = analysis.policy?.benchmark?.let {
    " · бенчмарк политики ${RuFormat.change(it).replaceFirst('-', '−')} (упрощённый)"
}.orEmpty()
```

Add `policyBenchmark +` immediately after the existing `(returns.mcftr?.let { RuFormat.change(it) } ?: NO_DATA) +` in the non-null TWR branch. Leave the null-TWR string and `RuFormat.change` unchanged.

- [ ] **Step 4: Run digest tests**

Run: `./gradlew :digest:test`
Expected: BUILD SUCCESSFUL; all existing report text remains byte-for-byte identical when policy is null, and the new full-text test contains U+00A0 at every grouped number (`nb()` converts `_` to U+00A0).

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/render/RuFormat.kt digest/src/main/kotlin/ru/enzolu/invest/digest/render/Labels.kt digest/src/main/kotlin/ru/enzolu/invest/digest/render/PortfolioReport.kt digest/src/test/kotlin/ru/enzolu/invest/digest/render/PortfolioReportTest.kt
git commit -m "Render investment policy in portfolio reports"
```

---
### Task 14: Parse `/check` requests and run policy what-if checks

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckModel.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckParser.kt`
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckService.kt`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckParserTest.kt`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckServiceTest.kt`

**Interfaces:**
- Consumes: Task 6 read-only price and catalogue methods; Task 7 `ProfileBuilder`; Task 11 `ProForma`; Task 12 `PortfolioStates` and the `PortfolioAnalysis.analyze(sync, policyLoad, overridesLoad)` overload; Task 5 `MarketDataSync.syncInstrument`; file source types from Tasks 2–3.
- Produces: `CheckRequest`, `CheckResult.Done` / `.Rejected`, `CheckParser.parse(args: String): CheckRequest?`, and `CheckService.check(request: CheckRequest): CheckResult`. It performs no order or other write RPC.

- [ ] **Step 1: Add parser and service-preflight tests first**

Create `CheckParserTest.kt`:

```kotlin
package ru.enzolu.invest.digest.check

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.policy.TradeSide
import java.math.BigDecimal

class CheckParserTest {
    @Test
    fun `parses English and Russian side, normalizes ticker, and accepts optional price`() {
        CheckParser.parse("buy SBER 2") shouldBe CheckRequest(TradeSide.BUY, "SBER", 2, null)
        CheckParser.parse("купить sber 2 296.50") shouldBe
            CheckRequest(TradeSide.BUY, "SBER", 2, BigDecimal("296.50"))
        CheckParser.parse("продать SU26246RMFS7 1 98.5") shouldBe
            CheckRequest(TradeSide.SELL, "SU26246RMFS7", 1, BigDecimal("98.5"))
    }

    @Test
    fun `rejects malformed requests without throwing`() {
        listOf("", "buy", "BUY SBER 0", "sell SBER -1", "buy SBER 1 0", "buy SBER 1 NaN",
            "buy SBER 1 1 2", "hold SBER 1", "buy BAD/TICKER 1").forEach {
            CheckParser.parse(it) shouldBe null
        }
    }
}
```

Create `CheckServiceTest.kt`. All ports are fakes; the existing `FakeMoex` returns one bar with no accrued interest and records calls.

```kotlin
package ru.enzolu.invest.digest.check

import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.policy.TradeStatus
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.*
import ru.enzolu.invest.digest.policy.*
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class CheckServiceTest {
    private val now = Instant.parse("2026-11-06T16:05:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val delegate = FakeBroker(now).apply {
        accounts = listOf(BrokerAccount("main", "Брокерский счёт", null, BrokerAccountType.BROKERAGE))
    }
    private val moex = FakeMoex()
    private val cbr = FakeCbr()
    private val store = inMemoryMarketStore()
    private val bond = sberInstrument(now).copy(
        uid = InstrumentUid("bond-uid"), ticker = "SU26246RMFS7", classCode = "TQOB",
        type = InstrumentType.BOND, sector = "government", nominal = rub("1000"),
    )
    private val buy = CheckRequest(TradeSide.BUY, "SBER", 1, null)
    private val sellBond = CheckRequest(TradeSide.SELL, bond.ticker, 1, BigDecimal("98"))

    @Test
    fun `missing policy rejects before any broker or market call`() {
        var brokerCalls = 0
        val broker = object : BrokerPort by delegate {
            override fun accounts(): List<BrokerAccount> {
                brokerCalls++
                error("must not call broker")
            }
        }
        val service = service(broker, PolicySource { PolicyLoad.Missing("test-policy.yaml") })

        service.check(buy) shouldBe CheckResult.Rejected("Политика не загружена: test-policy.yaml")
        brokerCalls shouldBe 0
        moex.historyCalls.size shouldBe 0
        moex.infoCalls.size shouldBe 0
        cbr.fxCalls.size shouldBe 0
    }

    @Test
    fun `selects the largest nonempty brokerage or IIS account and uses the live quote`() {
        delegate.accounts = listOf(
            BrokerAccount("other", "Другой", null, BrokerAccountType.OTHER),
            BrokerAccount("dfa", "ЦФА", null, BrokerAccountType.DFA),
            BrokerAccount("main", "Брокерский счёт", null, BrokerAccountType.BROKERAGE),
            BrokerAccount("iis", "ИИС", null, BrokerAccountType.IIS),
        )
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account): PortfolioSnapshot = delegate.portfolio(account).let {
                val cash = when (account.brokerAccountId) {
                    "main" -> "10000"
                    "iis" -> "20000"
                    else -> "50000"
                }
                it.copy(cash = rub(cash), totalValue = rub("90000") + rub(cash))
            }
        }
        delegate.quotedPrice = LastPrice(SBER, BigDecimal("300"), now)

        val done = service(broker).check(buy).shouldBeInstanceOf<CheckResult.Done>()

        done.account.brokerAccountId shouldBe "iis"
        done.instrument.uid shouldBe SBER
        done.priceTime shouldBe now
        done.result.outcomes.single().status shouldBe TradeStatus.ACCEPTED
        moex.historyCalls.size shouldBe 0
    }

    @Test
    fun `held bond divides position accrued interest by quantity and uses manual price`() {
        delegate.catalogue = mapOf(bond.uid to bond)
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account): PortfolioSnapshot = delegate.portfolio(account).let {
                val position = it.positions.single().copy(instrumentUid = bond.uid, quantity = BigDecimal("2"),
                    marketValue = rub("1960"), accruedInterest = rub("20"))
                it.copy(positions = listOf(position), totalValue = rub("11980"))
            }
            override fun lastPrice(uid: InstrumentUid): LastPrice? = error("manual price must bypass quote")
        }

        val done = service(broker).check(sellBond).shouldBeInstanceOf<CheckResult.Done>()

        done.priceTime shouldBe null
        done.result.outcomes.single().trade.unitPriceRub shouldBeEqualComparingTo BigDecimal("990")
    }

    @Test
    fun `nonheld bond without accrued interest in its latest bar rejects`() {
        delegate.foundInstrument = bond

        service().check(sellBond) shouldBe CheckResult.Rejected("нет НКД")
        moex.historyCalls.single().secid shouldBe bond.ticker
    }

    @Test
    fun `nonrub price without FX rejects`() {
        delegate.foundInstrument = sberInstrument(now).copy(
            uid = InstrumentUid("usd-uid"), ticker = "USDSTOCK", currency = CurrencyCode.USD,
        )

        service().check(buy.copy(ticker = "USDSTOCK", price = BigDecimal.ONE)) shouldBe
            CheckResult.Rejected("Нет курса ЦБ для USD")
    }

    @Test
    fun `broker error is returned without leaking other failures`() {
        val broker = object : BrokerPort by delegate {
            override fun accounts(): List<BrokerAccount> = throw BrokerException("T-Invest UNAVAILABLE")
        }
        service(broker).check(buy) shouldBe CheckResult.Rejected("T-Invest UNAVAILABLE")

        val badSource = PolicySource { error("SQL details") }
        service(source = badSource).check(buy) shouldBe
            CheckResult.Rejected("внутренняя ошибка, подробности в логах.")
    }

    private fun service(broker: BrokerPort = delegate, source: PolicySource = PolicySource { PolicyLoad.Loaded(policy()) }): CheckService {
        val accounts = InMemoryAccounts()
        val instruments = InMemoryInstruments()
        val snapshots = InMemorySnapshots()
        val operations = InMemoryOperations()
        val sync = PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)
        val market = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock)
        val overrides = OverridesSource { OverridesLoad.Loaded(emptyMap()) }
        val analysis = PortfolioAnalysis(store, operations, snapshots, instruments, clock, source, overrides)
        return CheckService(broker, sync, market, analysis, source, overrides, store, clock)
    }

    private fun policy(): InvestmentPolicy {
        val one = Ratio(BigDecimal.ONE)
        val cap = LimitLevels(one, one)
        return InvestmentPolicy(
            PolicyStatus.APPROVED,
            Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
                AssetClass.entries.associateWith { Band(Ratio.ofPercent("25"), one) }, Ratio.ofPercent("15"),
                Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
            Limits(cap, cap, cap, emptyMap(), cap, Ratio.ZERO, LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
                CreditLimits(CreditRating.parse("AAA")!!, emptySet(), one, one), Ratio.ZERO),
            Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM),
                StagedBuying(3, 5), Ratio.ofPercent("5"), PreCatalystBuy(true, Confidence.HIGH),
                AveragingDown(true, Ratio.ofPercent("10"), 30, 2), setOf(ThesisReviewEvent.REPORT)),
            Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, setOf(CurrencyCode.RUB), 5, 2, 60, emptySet()),
            emptyList(),
        )
    }
}
```

- [ ] **Step 2: Run targeted tests to verify RED**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.check.CheckParserTest' --tests 'ru.enzolu.invest.digest.check.CheckServiceTest'`
Expected: FAIL — compilation errors because `CheckParser`, `CheckRequest`, `CheckResult`, and `CheckService` do not exist yet.

- [ ] **Step 3: Implement parser and check flow**

`CheckParser.kt`:

```kotlin
package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.util.Locale
import ru.enzolu.invest.domain.policy.TradeSide

object CheckParser {
    private val tickerPattern = Regex("[A-Z0-9][A-Z0-9._-]*")
    private val lotsPattern = Regex("[0-9]+")
    private val pricePattern = Regex("[0-9]+(?:\\.[0-9]+)?")

    fun parse(args: String): CheckRequest? {
        val parts = args.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (parts.size !in 3..4) return null
        val side = when (parts[0].lowercase(Locale.ROOT)) {
            "buy", "купить" -> TradeSide.BUY
            "sell", "продать" -> TradeSide.SELL
            else -> return null
        }
        val ticker = parts[1].uppercase(Locale.ROOT)
        if (!tickerPattern.matches(ticker)) return null
        if (!lotsPattern.matches(parts[2])) return null
        val lots = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val price = if (parts.size == 4) {
            if (!pricePattern.matches(parts[3])) return null
            runCatching { BigDecimal(parts[3]) }.getOrNull()?.takeIf { it.signum() > 0 } ?: return null
        } else null
        return CheckRequest(side, ticker, lots, price)
    }
}
```

`CheckModel.kt`:

```kotlin
package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.policy.ProFormaResult
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account

data class CheckRequest(val side: TradeSide, val ticker: String, val lots: Int, val price: BigDecimal?)

sealed interface CheckResult {
    data class Done(
        val account: Account, val instrument: Instrument, val priceUsed: BigDecimal, val priceTime: Instant?,
        val result: ProFormaResult, val policyStatus: PolicyStatus, val before: PortfolioState,
    ) : CheckResult
    data class Rejected(val reason: String) : CheckResult
}
```

`CheckService.kt`:

```kotlin
package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Clock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.policy.ProForma
import ru.enzolu.invest.analytics.policy.ProposedTrade
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.analytics.profile.ProfileOverride
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.analysis.PortfolioStates
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.time.moscowDate

class CheckService(
    private val broker: BrokerPort,
    private val sync: PortfolioSync,
    private val marketSync: MarketDataSync,
    private val analysis: PortfolioAnalysis,
    private val policySource: PolicySource,
    private val overridesSource: OverridesSource,
    private val store: MarketStore,
    private val clock: Clock,
) {
    fun check(request: CheckRequest): CheckResult = try {
        evaluate(request)
    } catch (e: BrokerException) {
        CheckResult.Rejected(e.message ?: "Ошибка T-Invest")
    } catch (e: Exception) {
        log.error("Policy check failed", e)
        CheckResult.Rejected("внутренняя ошибка, подробности в логах.")
    }

    private fun evaluate(request: CheckRequest): CheckResult {
        if (request.lots <= 0 || request.price?.signum()?.let { it <= 0 } == true) {
            return CheckResult.Rejected("Число лотов и цена должны быть положительными")
        }
        val policyLoad = when (val load = policySource.load()) {
            is PolicyLoad.Loaded -> load
            is PolicyLoad.Missing -> return CheckResult.Rejected("Политика не загружена: ${load.path}")
            is PolicyLoad.Invalid -> return CheckResult.Rejected("Ошибка в файле инвестиционной политики")
        }
        val overridesLoad = when (val load = overridesSource.load()) {
            is OverridesLoad.Loaded -> load
            is OverridesLoad.Invalid -> return CheckResult.Rejected("Ошибка в файле ручных уточнений")
        }
        val accountSync = sync.syncAll().filter(PortfolioStates::isEligible)
            .maxByOrNull { it.snapshot.totalValue.amount }
            ?: return CheckResult.Rejected("Нет подходящего брокерского счёта или ИИС")
        val heldInstrument = accountSync.snapshot.positions.firstNotNullOfOrNull { position ->
            accountSync.instruments[position.instrumentUid]?.takeIf { it.ticker.equals(request.ticker, ignoreCase = true) }
        }
        val instrument = heldInstrument ?: broker.findInstrument(request.ticker)
            ?: return CheckResult.Rejected("Инструмент не найден: ${request.ticker}")
        val heldPosition = accountSync.snapshot.positions.firstOrNull { it.instrumentUid == instrument.uid }
        if (heldPosition == null) marketSync.syncInstrument(instrument) // Warnings are logged, never rendered.

        val now = clock.instant()
        val today = now.moscowDate()
        val fxDate = accountSync.snapshot.tradingDate
        val fx = store.fxRates.findRange(fxDate.minusDays(PortfolioAnalysis.FX_LOOKBACK_DAYS), fxDate)
            .sortedBy { it.date }.associate { it.currency to it.toFxRate() }
        fun toRub(amount: BigDecimal, currency: CurrencyCode): BigDecimal? =
            if (currency == CurrencyCode.RUB) amount else fx[currency]?.let { amount * it.rate }
        val cash = accountSync.snapshot.cash
        if (toRub(cash.amount, cash.currency) == null) return CheckResult.Rejected("Не удалось оценить деньги в рублях")
        val heldProfiles = analysis.analyze(accountSync, policyLoad, overridesLoad).profiles
        val (before, unvalued) = PortfolioStates.of(accountSync, heldProfiles, fx::get)
        if (unvalued.isNotEmpty()) return CheckResult.Rejected("Не удалось оценить все позиции в рублях")

        val series = MarketDataSync.seriesOf(instrument)
        val bars = series?.let {
            store.bars.findRange(it.secid, it.board, today.minusDays(PortfolioAnalysis.HISTORY_DAYS), today)
        }.orEmpty()
        val profiles = if (instrument.uid in heldProfiles) heldProfiles else {
            val override = (overridesLoad.overrides[instrument.ticker.uppercase()]
                ?: instrument.isin?.uppercase()?.let(overridesLoad.overrides::get))?.let {
                ProfileOverride(it.issuerGroup, it.tags, it.rating, it.bondFeatures)
            }
            val info = series?.let { store.securityInfo.findBySecids(listOf(it.secid)).singleOrNull() }
            heldProfiles + (instrument.uid to ProfileBuilder.build(instrument, info, InstrumentStats.of(bars), override, now))
        }
        val last = if (request.price == null) broker.lastPrice(instrument.uid) else null
        val price = (request.price ?: last?.price)?.takeIf { it.signum() > 0 }
            ?: return CheckResult.Rejected("Нет цены инструмента")
        fun noFx(currency: CurrencyCode) = CheckResult.Rejected("Нет курса ЦБ для ${currency.code}")
        val unitPriceRub = if (instrument.type == InstrumentType.BOND) {
            val nominal = requireNotNull(instrument.nominal) // Instrument invariant.
            val accruedRub = if (heldPosition != null) {
                val accrued = heldPosition.accruedInterest ?: return CheckResult.Rejected("нет НКД")
                if (heldPosition.quantity.signum() <= 0) return CheckResult.Rejected("нет НКД")
                val perBond = accrued.amount.divide(heldPosition.quantity, BigMath.MC)
                toRub(perBond, accrued.currency) ?: return noFx(accrued.currency)
            } else {
                val accrued = bars.maxByOrNull { it.date }?.accruedInterest ?: return CheckResult.Rejected("нет НКД")
                val currency = series?.let { store.bondSchedules.findBySecids(listOf(it.secid)).singleOrNull()?.faceUnit }
                    ?: nominal.currency
                toRub(accrued, currency) ?: return noFx(currency)
            }
            val cleanRub = toRub((nominal.amount * price).movePointLeft(2), nominal.currency)
                ?: return noFx(nominal.currency)
            cleanRub + accruedRub
        } else {
            toRub(price, instrument.currency) ?: return noFx(instrument.currency)
        }
        if (unitPriceRub.signum() <= 0) return CheckResult.Rejected("Некорректная рублёвая цена")
        val policy = policyLoad.policy
        val trade = ProposedTrade(instrument.uid, request.side, request.lots, instrument.lot, unitPriceRub,
            priority = 1, instrumentType = instrument.type)
        val result = ProForma.run(policy, before, profiles, listOf(trade), tranchePlanOverride = false)
        return CheckResult.Done(accountSync.account, instrument, price, last?.time, result, policy.status, before)
    }

    private companion object {
        val log = LoggerFactory.getLogger(CheckService::class.java)
    }
}
```

File loads are reused for the whole request. Read only stored FX for the snapshot date, with the same lookback as `/portfolio`. For a non-held bond, interpret the MOEX accrued amount in the schedule's face currency when available, otherwise in the broker nominal currency. Do not fall back to a MOEX accrued amount when a held position has missing or unusable НКД. No order RPC is introduced.

- [ ] **Step 4: Run targeted tests and module tests**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.check.CheckParserTest' --tests 'ru.enzolu.invest.digest.check.CheckServiceTest'`
Expected: BUILD SUCCESSFUL; parser and service cases pass with only in-memory repositories and fake ports.

Run: `./gradlew :digest:test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckModel.kt digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckParser.kt digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckService.kt digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckParserTest.kt digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckServiceTest.kt
git commit -m "Add policy what-if check service"
```

---
### Task 15: Render `/check` outcomes as Telegram HTML

**Files:**
- Create: `digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckRenderer.kt`
- Create: `digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckRendererTest.kt`

**Interfaces:**
- Consumes: Task 14 `CheckResult` and Task 11, `TradeOutcome`, `TradeStatus`, `ProFormaNote`, `PolicyStatus`, `InvestmentPolicy`, `AssetClass`, `HardRule`, `LimitRef`; existing `RuFormat` and `escapeHtml`.
- Produces: `class CheckRenderer { fun render(result: CheckResult): String }`; every dynamic string is escaped, every outcome and note is rendered in Russian.

- [ ] **Step 1: Add full Telegram-text golden tests**

Create `CheckRendererTest.kt`:

```kotlin
package ru.enzolu.invest.digest.check

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class CheckRendererTest {
    @Test
    fun `rejected reason is escaped and shown as complete reply`() {
        CheckRenderer().render(CheckResult.Rejected("рейтинг неизвестен <SBER>")) shouldBe
            "<b>Проверка плана</b>\n⚠️ рейтинг неизвестен &lt;SBER&gt;"
    }

    @Test
    fun `blocked corporate bond check renders complete reply and source`() {
        val result = doneWithOutcome(
            ticker = "RU000A10F397",
            policyStatus = PolicyStatus.DRAFT,
            side = TradeSide.BUY,
            lots = 1,
            status = TradeStatus.BLOCKED,
            note = HardRuleBlock(HardRule.RATING_UNKNOWN),
        )

        CheckRenderer().render(result) shouldBe nb("""
            <b>Проверка плана</b> · черновик
            Покупка RU000A10F397 · 1 лот
            Цена: 10,0000 % от номинала · указана владельцем
            Сейчас: 10_000,00 ₽ · деньги 10_000,00 ₽
            После плана: 10_000,00 ₽ · деньги 10_000,00 ₽
            Итог: заблокировано
            ⚠️ рейтинг неизвестен
        """.trimIndent())
    }

    @Test
    fun `last price time renders in Moscow time and escaped ticker stays safe`() {
        val result = doneWithOutcome(
            ticker = "BOND&<1>",
            policyStatus = PolicyStatus.APPROVED,
            side = TradeSide.BUY,
            lots = 2,
            status = TradeStatus.BLOCKED,
            note = HardRuleBlock(HardRule.RATING_UNKNOWN),
            priceTime = Instant.parse("2026-11-09T10:15:00Z"),
        )

        CheckRenderer().render(result) shouldBe nb("""
            <b>Проверка плана</b> · утверждена
            Покупка BOND&amp;&lt;1&gt; · 2 лота
            Цена: 10,0000 % от номинала · на 09.11.2026 13:15 МСК
            Сейчас: 10_000,00 ₽ · деньги 10_000,00 ₽
            После плана: 10_000,00 ₽ · деньги 10_000,00 ₽
            Итог: заблокировано
            ⚠️ рейтинг неизвестен
        """.trimIndent())
    }
}
```

Add these file-level fixture helpers after the `CheckRendererTest` class:

```kotlin
private fun nb(text: String) = text.replace('_', ' ')

private fun doneWithOutcome(
    ticker: String, policyStatus: PolicyStatus, side: TradeSide, lots: Int,
    status: TradeStatus, note: ProFormaNote, priceTime: Instant? = null,
): CheckResult.Done {
    val now = Instant.parse("2026-11-09T10:15:00Z")
    val uid = InstrumentUid("uid-$ticker")
    val instrument = Instrument(
        uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = "TQOB", isin = null,
        type = InstrumentType.BOND, name = ticker, sector = null, lot = 1, currency = CurrencyCode.RUB,
        nominal = Money.of("1000", CurrencyCode.RUB), flags = emptySet(), emitterId = null, updatedAt = now,
    )
    val before = PortfolioState(emptyList(), BigDecimal("10000"))
    val trade = ProposedTrade(uid, side, lots, instrument.lot, BigDecimal("100"), priority = 1)
    val outcome = TradeOutcome(trade, status, if (status == TradeStatus.BLOCKED) 0 else lots, BigDecimal.ZERO, listOf(note))
    val result = ProFormaResult(listOf(outcome), before, Ratio(BigDecimal.ONE), trancheShare = null)
    val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", active = true)
    return CheckResult.Done(account, instrument, BigDecimal("10"), priceTime, result, policyStatus, before)
}
```

The helper constructs the complete bound `CheckResult.Done` and uses only `priceUsed` for the bond quote (percent of nominal), never a fabricated clean RUB price. `Ratio.ONE` is not defined; use `Ratio(BigDecimal.ONE)`. Show requested lots from `TradeOutcome.trade.lots`; show accepted/reduced lots from `TradeOutcome.lots`. The helper's `Account` field is the project portfolio `Account` and has no embedded snapshot; the portfolio-state fixture is the RUB 10,000 cash-only `before` above.

- [ ] **Step 2: Run renderer tests to verify RED**

Run: `./gradlew :digest:test --tests 'ru.enzolu.invest.digest.check.CheckRendererTest'`
Expected: FAIL — compilation errors (`CheckRenderer` unresolved), then golden assertion failure until implementation is added.

- [ ] **Step 3: Implement renderer**

Create `CheckRenderer.kt` with this structure and complete status/note mappings. Only expose broker input text after `escapeHtml`; `Rejected.reason` is already safe for display by contract but still escape it here.

```kotlin
package ru.enzolu.invest.digest.check

import java.time.Instant
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.time.MOSCOW

class CheckRenderer {
    private companion object {
        val MOSCOW_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }

    fun render(result: CheckResult): String = when (result) {
        is CheckResult.Rejected -> "<b>Проверка плана</b>\n⚠️ ${escapeHtml(result.reason)}"
        is CheckResult.Done -> renderDone(result)
    }

    private fun renderDone(done: CheckResult.Done): String = buildList {
        add("<b>Проверка плана</b> · ${if (done.policyStatus == PolicyStatus.DRAFT) "черновик" else "утверждена"}")
        val trade = done.result.outcomes.firstOrNull()?.trade
        val action = if (trade?.side == TradeSide.BUY) "Покупка" else "Продажа"
        val requestedLots = trade?.lots ?: 0
        add("$action ${escapeHtml(done.instrument.ticker)} · $requestedLots ${lotsLabel(requestedLots)}")
        val price = if (done.instrument.type == InstrumentType.BOND) {
            "${RuFormat.number(done.priceUsed, 4)} % от номинала"
        } else {
            "${RuFormat.number(done.priceUsed, 2)} ${done.instrument.currency.code} за штуку"
        }
        val priceTime = done.priceTime?.let { " · на ${MOSCOW_TIME.format(it.atZone(MOSCOW))} МСК" }
            ?: " · указана владельцем"
        add("Цена: $price$priceTime")
        add("Сейчас: ${RuFormat.number(done.before.totalRub, 2)} ₽ · деньги ${RuFormat.number(done.before.cashRub, 2)} ₽")
        add("После плана: ${RuFormat.number(done.result.after.totalRub, 2)} ₽ · деньги ${RuFormat.number(done.result.after.cashRub, 2)} ₽")
        done.result.outcomes.forEach { outcome ->
            val label = when (outcome.status) {
                TradeStatus.ACCEPTED -> "принято ${outcome.lots} ${lotsLabel(outcome.lots)}"
                TradeStatus.REDUCED -> "уменьшено до ${outcome.lots} ${lotsLabel(outcome.lots)}"
                TradeStatus.BLOCKED -> "заблокировано"
            }
            add("Итог: $label")
            outcome.notes.forEach { add(note(it)) }
        }
    }.joinToString("\n")

    private fun lotsLabel(lots: Int): String = when {
        lots % 100 in 11..14 -> "лотов"
        lots % 10 == 1 -> "лот"
        lots % 10 in 2..4 -> "лота"
        else -> "лотов"
    }

    private fun note(value: ProFormaNote): String = when (value) {
        is ReducedToLimit -> "⚠️ Уменьшено до лимита ${escapeHtml(value.limit.key.key)} (${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"})"
        is OverrideUsed -> "⚠️ Использовано исключение для лимита ${escapeHtml(value.limit.key.key)}"
        is HardRuleBlock -> "⚠️ ${when (value.reason) {
            HardRule.FORBIDDEN_FEATURE -> "запрещённая характеристика облигации"
            HardRule.RATING_UNKNOWN -> "рейтинг неизвестен"
            HardRule.RATING_BELOW_MINIMUM -> "рейтинг ниже минимума политики"
            HardRule.ILLIQUID -> "ликвидность ниже минимума политики"
            HardRule.QUALIFIED_ONLY -> "инструмент только для квалифицированных инвесторов"
            HardRule.FEATURES_UNKNOWN -> "характеристики облигации неизвестны"
            HardRule.FLOATER_SHARE -> "доля флоатеров выше лимита политики"
            HardRule.CORPORATE_ISSUER_SHARE -> "доля эмитента облигаций выше лимита политики"
            HardRule.NOT_ENOUGH_CASH -> "недостаточно денег"
            HardRule.MIN_CASH_AFTER_PLAN -> "после плана останется меньше минимальной доли денег"
            HardRule.NOTHING_TO_SELL -> "нет лотов для продажи"
        }}"
    }
}
```

Use the existing `Money` type and instrument type imports; avoid silently assuming all position values are RUB. `CheckResult.Done.before` and `after` are RUB states for this command because Task 14 rejects unavailable conversions. For a SELL that is blocked for `NOTHING_TO_SELL`, the requested side and quantity still appear; every `ProFormaNote` must render, including `OverrideUsed` and `ReducedToLimit`.

- [ ] **Step 4: Run digest tests**

Run: `./gradlew :digest:test`
Expected: BUILD SUCCESSFUL; exact golden text matches and `<`, `&`, `>` from rejected reasons or tickers are escaped.

- [ ] **Step 5: Commit**

```bash
git add digest/src/main/kotlin/ru/enzolu/invest/digest/check/CheckRenderer.kt digest/src/test/kotlin/ru/enzolu/invest/digest/check/CheckRendererTest.kt
git commit -m "Render policy what-if results for Telegram"
```

---
### Task 16: Route `/check` through Telegram and list it in `/help`

**Files:**
- Create: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CheckCommand.kt`
- Modify: `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt`
- Modify: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt`
- Create: `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CheckCommandTest.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`
- Modify: `app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt`

**Interfaces:**
- Consumes: `CheckParser`, `CheckRequest`, `CheckResult`, `CheckService.check`, `CheckRenderer`; existing `PortfolioCommand` and `MarketCommand`.
- Produces: `CheckCommand.run(args: String): String`; `/check` with no/invalid args returns usage; `/check` with valid args returns rendered service result; router accepts English and Russian parser actions, bot suffixes, and arguments.

- [ ] **Step 1: Add exact-output Telegram tests first**

Create `CheckCommandTest.kt`. Inject the service as a function so command tests never construct adapters or call a network.

```kotlin
package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckResult

class CheckCommandTest {
    @Test
    fun `invalid arguments return complete Russian usage`() {
        CheckCommand({ error("service must not run") }, CheckRenderer()).run("buy SBER 0") shouldBe
            "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }

    @Test
    fun `valid request passes parsed request to service and renders reply`() {
        var called = ""
        val command = CheckCommand({ request ->
            called = "${request.side}:${request.ticker}:${request.lots}"
            CheckResult.Rejected("рейтинг неизвестен")
        }, CheckRenderer())

        command.run("купить sber 1") shouldBe "<b>Проверка плана</b>\n⚠️ рейтинг неизвестен"
        called shouldBe "BUY:SBER:1"
    }
}
```

In `CommandRouterTest`, import `CheckResult` and `CheckRenderer` from `ru.enzolu.invest.digest.check`. Add `check` and replace the existing `router` field as below. Pass `check` as the third argument to the `val failing = CommandRouter(...)` construction as well. Replace the existing `help lists the commands` test with `help includes check after market`; add the new route test. Keep all other assertions.

```kotlin
private val check = CheckCommand({ CheckResult.Rejected("test rejection") }, CheckRenderer())
private val router = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check)
```

```kotlin
@Test
fun `help includes check after market`() {
    router.handle("/help") shouldBe """
        <b>Команды</b>
        /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
        /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
        /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена] — проверить план без выставления заявки
        /help — эта справка
    """.trimIndent()
    router.handle("/start") shouldBe router.handle("/help")
}

@Test
fun `check command passes arguments including Telegram bot suffix`() {
    router.handle("/check@enzolu_invest_bot buy SBER 1") shouldBe
        "<b>Проверка плана</b>\n⚠️ test rejection"
    router.handle("/check") shouldBe
        "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
}
```

- [ ] **Step 2: Run Telegram tests to verify RED**

Run: `./gradlew :telegram:test --tests 'ru.enzolu.invest.telegram.CheckCommandTest' --tests 'ru.enzolu.invest.telegram.CommandRouterTest'`
Expected: FAIL — `CheckCommand` unresolved and existing router has no check command parameter or route.

- [ ] **Step 3: Implement command and router changes**

Create `CheckCommand.kt` in package `ru.enzolu.invest.telegram`:

```kotlin
package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult

class CheckCommand(
    private val check: (CheckRequest) -> CheckResult,
    private val renderer: CheckRenderer,
) {
    fun run(args: String): String {
        val request = CheckParser.parse(args) ?: return USAGE
        return renderer.render(check(request))
    }

    private companion object {
        const val USAGE = "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
```

Modify `CommandRouter` in package `ru.enzolu.invest.telegram`; constructor becomes `(portfolio: PortfolioCommand, market: MarketCommand, check: CheckCommand)`. Current command parsing already accepts `/name@bot args`; retain this behavior and pass trailing args only to `/check`:

```kotlin
fun handle(text: String): String {
    val trimmed = text.trim()
    if (!trimmed.startsWith("/")) return FREE_TEXT
    val token = trimmed.substringBefore(' ')
    val command = token.substringBefore('@').lowercase()
    val args = trimmed.substringAfter(' ', "").trim()
    return when (command) {
        "/start", "/help" -> HELP
        "/portfolio" -> portfolio.run()
        "/market" -> market.run()
        "/check" -> check.run(args)
        else -> UNKNOWN
    }
}
```

Replace the companion object's `HELP` value:

```kotlin
val HELP = """
        <b>Команды</b>
        /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
        /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
        /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена] — проверить план без выставления заявки
        /help — эта справка
""".trimIndent()
```

In `DigestConfig.kt`, import `CheckService` and `CheckRenderer` from `ru.enzolu.invest.digest.check` and add:

```kotlin
@Bean
fun checkRenderer() = CheckRenderer()

@Bean
fun checkService(broker: BrokerPort, sync: PortfolioSync, marketSync: MarketDataSync,
    analysis: PortfolioAnalysis, policySource: PolicySource, overridesSource: OverridesSource,
    store: MarketStore, clock: Clock) =
    CheckService(broker, sync, marketSync, analysis, policySource, overridesSource, store, clock)
```

In `TelegramConfig.kt`, import these same classes and `ru.enzolu.invest.telegram.CheckCommand`. Append `checkService: CheckService, checkRenderer: CheckRenderer` to `commandRouter`'s parameter list, and append `CheckCommand(checkService::check, checkRenderer),` after `MarketCommand(overview::snapshot, marketRenderer),` in the `CommandRouter` call. Leave the poller and API unchanged.

- [ ] **Step 4: Run Telegram tests**

Run: `./gradlew :telegram:test`
Expected: BUILD SUCCESSFUL; `/check` args reach parser, `/check@botname` is recognized, and help contains the exact usage.

Run: `./gradlew :app:compileKotlin`
Expected: BUILD SUCCESSFUL; both app bean factories compile with the new router and service.

- [ ] **Step 5: Commit**

```bash
git add telegram/src/main/kotlin/ru/enzolu/invest/telegram/CheckCommand.kt telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt telegram/src/test/kotlin/ru/enzolu/invest/telegram/CheckCommandTest.kt telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt app/src/main/kotlin/ru/enzolu/invest/config/TelegramConfig.kt
git commit -m "Route policy checks through Telegram"
```

---
### Task 17: Mount policy configuration and verify app wiring

**Files:**
- Create: `app/src/test/resources/policy.yaml`
- Create: `app/src/test/resources/instrument-overrides.yaml`
- Modify: `app/src/main/resources/application.yml`
- Modify: `docker-compose.yml`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt`
- Modify: `app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt`

**Interfaces:**
- Consumes: Task 12 `PolicyProperties` and file-backed source beans; Task 16 `CheckService` and Telegram route wiring.
- Produces: explicit `invest.policy.*` deployment configuration, read-only `./config` mount, isolated YAML fixtures for app tests, and a network-free `/check` route assertion.

- [ ] **Step 1: Add app tests and safe test policy resources**

Add test-only resource files. Keep these independent of the owner's configuration and do not read `.env`.

`app/src/test/resources/policy.yaml`:

```yaml
status: draft
strategic:
  horizon_years: 5
  risk_profile: moderate
  contributions: { monthly_rub: 10000, day_of_month: 10 }
  allocation:
    shares: { target: 0.50, band: 0.10 }
    bonds: { target: 0.30, band: 0.10 }
    funds: { target: 0.10, band: 0.05 }
    cash: { target: 0.10, band: 0.05 }
  max_drawdown_alert: 0.15
  rebalancing: { method: contributions_first, trigger: band_breach }
limits:
  position_share: { soft: 0.08, hard: 0.12 }
  issuer_share: { soft: 0.12, hard: 0.18 }
  sector_share: { soft: 0.25, hard: 0.35 }
  factor_share: { banks: { soft: 0.20, hard: 0.30 } }
  tranche_share_of_cash: { soft: 0.10, hard: 0.20 }
  min_cash_share_after_plan: 0.05
  liquidity:
    shares_min_avg_daily_value_rub: 10000000
    bonds_min_avg_daily_value_rub: 1000000
  credit:
    corporate_min_rating: A-
    forbidden: [subordinated, perpetual, structured, defaulted]
    max_floater_share_of_bonds: 0.30
    max_corporate_issuer_share: 0.05
  commission_rate: 0.0004
tactical:
  min_confidence: { BUY: MEDIUM, SELL: MEDIUM }
  staged_buying: { tranches: 3, min_days_between_buys: 5 }
  buy_on_dips: { drawdown_from_20d_high: 0.05 }
  pre_catalyst_buy: { allowed: true, min_confidence: HIGH }
  averaging_down:
    allowed: true
    min_loss_from_avg_price: 0.10
    thesis_confirmed_within_days: 30
    max_times_per_position: 2
  thesis_review: { on: [report, dividend_change, invalidation, review_due] }
universe:
  qualified_investor: false
  shares: MOEXBMI
  bonds: [ofz, corporate]
  funds: true
  currencies: [RUB]
  max_new_candidates_per_week: 5
  max_new_ideas_per_digest: 2
  candidate_cooldown_days: 60
  exclude: []
rules: []
```

`app/src/test/resources/instrument-overrides.yaml`:

```yaml
instruments: []
```

`FilePolicySource` and `FileOverridesSource` accept `Path` and use `Files.exists/readString`; `classpath:` is not supported. Keep two YAML fixtures as test classpath resources, then resolve each to its Gradle test-resource file path in each app test class's `@DynamicPropertySource` callback. Apply the callback to `InvestApplicationTest` and `TelegramWiringTest`; in `DailyCollectionIntegrationTest` add the annotated function to its existing companion object rather than creating another one:

```kotlin
companion object {
    @JvmStatic
    @DynamicPropertySource
    fun policyFiles(registry: DynamicPropertyRegistry) {
        val loader = Thread.currentThread().contextClassLoader
        registry.add("invest.policy.path") {
            Path.of(requireNotNull(loader.getResource("policy.yaml")).toURI()).toString()
        }
        registry.add("invest.policy.overrides-path") {
            Path.of(requireNotNull(loader.getResource("instrument-overrides.yaml")).toURI()).toString()
        }
    }
}
```

Add `DynamicPropertyRegistry`, `DynamicPropertySource`, and `Path` imports as needed. This uses the unpacked files in Gradle's test runtime without relying on the working directory; do not use `classpath:` values, write the resources, or touch the owner's `/app/config` files.

Extend `TelegramWiringTest`, importing `CheckService`, `CommandRouter`, and Kotest `shouldBe` / `shouldNotBe` (reuse existing imports):

```kotlin
@Test
fun `check service is wired and invalid command does not sync broker`() {
    context.getBean(CheckService::class.java) shouldNotBe null
    context.getBean(CommandRouter::class.java).handle("/check") shouldBe
        "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
}
```

This parse-failure test invokes no service collaborator; avoid a valid command in app wiring tests unless test broker and market ports are explicitly faked.

- [ ] **Step 2: Mount production policy files**

Add under `invest` in `application.yml`:

```yaml
  policy:
    path: ${INVEST_POLICY_PATH:/app/config/policy.yaml}
    overrides-path: ${INVEST_POLICY_OVERRIDES_PATH:/app/config/instrument-overrides.yaml}
```

Under `app` in `docker-compose.yml`, add:

```yaml
    volumes:
      - ./config:/app/config:ro
```

Leave `.env` untouched, add no secrets, and do not add a live endpoint to app test config.

- [ ] **Step 3: Run app tests and all tests**

Run: `./gradlew :app:test`
Expected: BUILD SUCCESSFUL; properties parse, app context loads test policy from test resources, `/check` without args returns usage without invoking the broker, and the Telegram wiring test uses only localhost port 9.

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL; integration tests use `@Primary` fakes and schedule cron `-`.

- [ ] **Step 4: Commit**

```bash
git add app/src/test/resources/policy.yaml app/src/test/resources/instrument-overrides.yaml app/src/main/resources/application.yml docker-compose.yml app/src/test/kotlin/ru/enzolu/invest/InvestApplicationTest.kt app/src/test/kotlin/ru/enzolu/invest/TelegramWiringTest.kt app/src/test/kotlin/ru/enzolu/invest/DailyCollectionIntegrationTest.kt
git commit -m "Mount policy configuration and verify app wiring"
```

---
### Task 18: Document policy controls and run owner-assisted live checks

**Files:**
- Modify: `README.md`
- Modify: `CLAUDE.md`
- Modify: `docs/policy.md`
- Create: `.claude/rules/policy.md`
- Modify: `.claude/rules/market-data.md`
- Modify: `.claude/rules/tinvest.md`

**Interfaces:**
- Consumes: Tasks 1–17 and the bound plan-4 interfaces; current command, config, account, and test behavior.
- Produces: user-facing README and `docs/policy.md` in Russian; AI-facing project and rules docs in English; owner/controller live-check checklist. No live request is made by this task writer.

- [ ] **Step 1: Update README command and portfolio descriptions in Russian**

Replace `## Что умеет бот сейчас` in `README.md` with:

```markdown
## Что умеет бот сейчас

- `/portfolio` — состояние открытых брокерских и ИИС-счетов: стоимость, деньги, позиции, прибыль/убыток, структура,
  доходность и доходы. Для счетов с политикой показывает «Политику»: целевые доли классов, отклонения, факторы,
  упрощённый бенчмарк и фактическую комиссию за последние 90 дней. Снимок сохраняется. Если T-Invest недоступен,
  бот показывает сохранённые данные и причину. Счета «Инвесткопилка» и ЦФА не проходят обычную проверку портфеля.
- `/check <buy|sell|купить|продать> <ТИКЕР> <лоты> [цена]` — проверка гипотетической покупки или продажи по текущей
  политике. Без цены бот запрашивает последнюю цену; для облигации указанная цена задаётся в процентах от номинала.
  Команда ничего не покупает и не продаёт. Неизвестный рейтинг корпоративной облигации блокирует покупку.
- `/market` — индексы Мосбиржи, ключевая ставка, курсы ЦБ и кривая ОФЗ по последнему сбору.
- `/help` — список команд.
- По будням в 19:05 МСК бот синхронизирует портфель и рыночные данные. Первый запуск загружает примерно 400 дней
  рыночной истории. Файлы `config/policy.yaml` и `config/instrument-overrides.yaml` доступны контейнеру только для чтения.

`config/policy.yaml` содержит черновые примерные значения, не согласованную инвестиционную рекомендацию. Поля,
редактирование и статус описаны в [`docs/policy.md`](docs/policy.md); файл перечитывается при каждом `/portfolio`
и `/check`. Изменение политики не разрешает боту выставлять заявки.
```

Keep existing token setup, startup instructions, build commands, and README language Russian.

- [ ] **Step 2: Update AI-facing project map and add policy rule**

Update `CLAUDE.md` module descriptions to include policy loading/profile checks under `digest`, the `/check` command under `telegram`, and `config/` mounted read-only under `app`. Preserve English-only AI-facing prose and existing build/security rules. Add this rule file:

```markdown
# Investment policy, profiles, and what-if checks

- `config/policy.yaml` is a draft example, not an agreed investment policy. The owner approves it by changing only
  `status: draft` to `status: approved` after reviewing `docs/policy.md`.
- `FilePolicySource` and `FileOverridesSource` accept filesystem `Path` values and re-read their files on every load; they do not resolve Spring `classpath:` resources. Policy and override YAML reject unknown keys; parser diagnostics are Russian and name the path. Keep all numeric YAML scalars as text and parse money, rates, ratios and prices as `BigDecimal`; never use `Double`.
- Instrument overrides are optional corrections, not the source of regular instrument facts. Automatic profile facts
  retain their `ProfileSource` and `asOf` provenance. Do not fill unknown ratings, issuer groups or bond features by guess.
- `/portfolio` renders policy deviations only for eligible accounts; missing/invalid policy is visible and must never
  be presented as loaded. Unvalued positions are excluded from policy checks and listed explicitly.
- `/check` is read-only what-if calculation. Never add a broker order/write method. Unknown corporate-bond rating,
  unknown bond features, insufficient liquidity, and qualified-investor restrictions remain hard blocks.
- Do not expose internal exceptions, policy file contents, or source response bodies in bot replies. Escape dynamic text
  as Telegram HTML; only `BrokerException` messages may be shown, escaped.
- Docker mounts `./config:/app/config:ro`. Never put secrets in policy files, tests, or logs.
```

Add these specific updates to `.claude/rules/market-data.md` under the MOEX facts and under wiring/rules:

```markdown
- `/iss/securities/{SECID}.json` description fields used by policy profiles: `EMITTER_ID`, `ISQUALIFIEDINVESTORS`,
  `TYPE`, optional `SECSUBTYPE`; structured bonds are marked by `SECSUBTYPE = Структурные облигации` and/or
  `BOND_TYPE = Структурная облигация`; mortgage bonds use `SECSUBTYPE = Облигации с ипотечным покрытием`.
- The security-info refresh stores the qualified-only flag and description type/subtype. A non-OFZ bond without
  a description or feature override has unknown features (`FEATURES_UNKNOWN` blocks BUY).
- `MarketDataSync.syncInstrument(instrument)` refreshes one candidate's market bars and bond references using the same
  locking, age, and warning behavior as collection of held instruments.
```

Update `.claude/rules/tinvest.md` with the verified account and fee facts:

```markdown
- `Account.type` maps to `BrokerAccountType`: TINKOFF → `BROKERAGE`, TINKOFF_IIS → `IIS`, INVEST_BOX → `INVEST_BOX`,
  DFA → `DFA`; unknown future values → `OTHER`. Stored broker type is refreshed on account sync.
- DFA accounts report total 0 and contain uids that `InstrumentsService` cannot resolve. They render as «ЦФА» and are
  excluded from portfolio consistency warnings and policy checks. Invest Box is excluded from policy what-if checks.
- Executed `BROKER_FEE` operations have `instrument_uid` and `parent_broker_op_id` resolving to a same-account BUY/SELL.
  Actual fee calculation links by `Operation.parentBrokerOpId`; only executed fees and trades in RUB are included.
```

- [ ] **Step 3: Add `/check` usage to Russian policy reference**

Append to the existing Russian `docs/policy.md` created in Task 2:

```markdown
## Проверка плана через Telegram

Команда `/check <buy|sell|купить|продать> <ТИКЕР> <лоты> [цена]` рассчитывает один условный шаг по текущему портфелю.
Она не отправляет заявку. Если цена не указана, бот использует последнюю цену T-Invest; для облигации ручная цена
указывается в процентах от номинала. Облигационная стоимость включает НКД. Если НКД или обязательные данные профиля
отсутствуют, проверка отклоняется или блокируется, а не подставляет оценку.

`/portfolio` показывает фактическую комиссию за 90 дней и сравнивает её с `limits.commission_rate`. Отличие более чем
на 10 % отмечается предупреждением; тариф из политики остаётся расчётным тарифом для pro-forma.
```

Keep the rest of that file's field reference intact and in Russian.

- [ ] **Step 4: Run docs/build verification**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. Check the diff for Russian user-facing docs, English AI-facing docs, correct command usage, and no `.env` or secret values staged.

- [ ] **Step 5: Commit documentation**

```bash
git add README.md CLAUDE.md docs/policy.md .claude/rules/policy.md .claude/rules/market-data.md .claude/rules/tinvest.md
git commit -m "Document investment policy and what-if checks"
```

- [ ] **Step 6: Live check with the controller and owner**

Do not run these service or owner-account checks as part of automated tests. The controller executes them with the owner after the full build; no database query is needed.

1. With the owner available, build and deploy: `./gradlew :app:bootJar && docker compose up -d --build`. Confirm both services are healthy with `docker compose ps`; do not print or inspect `.env`.
2. Confirm config is mounted read-only inside the app: `docker compose exec app sh -c 'test -r /app/config/policy.yaml && test -r /app/config/instrument-overrides.yaml'`. Confirm the app logs show no policy parse or application-startup failure; do not echo policy contents or tokens.
3. Ask the owner to send `/portfolio`. Verify eligible account has `<b>Политика</b> · черновик` (or `· утверждена` if the owner explicitly approved it), classes, factor exposure, commission, and policy benchmark. Check any warning against the actual displayed inputs. Empty, Invest Box, and DFA accounts must not get an ordinary policy section; DFA positions must be labelled «ЦФА» and have no consistency warning.
4. Ask the owner to send `/check buy SBER 1`. Confirm the rendered plan identifies ticker, price source/time, draft/approved status, resulting pro-forma cash/portfolio and acceptance/reduction/block reason; verify no order was placed in T-Bank.
5. Ask the owner to choose a held corporate bond whose rating is unknown and send `/check buy <ticker> 1`. Expected result: blocked with «рейтинг неизвестен»; do not choose or invent an instrument if none is available.
6. If the owner has a DFA account or account named «Счет под ключ», inspect only `/portfolio` output with the owner: DFA displays «ЦФА» without consistency warnings; whether «Счет под ключ» gets a policy section matches its independently verified T-API account type (BROKERAGE/IIS only for non-empty accounts). If that account is not available, record this check as not applicable rather than inventing a result.

Record only owner-confirmed facts in the relevant rule file in English. If live output disagrees, fix the cause, run `./gradlew build`, and commit the fix and verified rule update with explicit file paths. Never run tests against live services.
