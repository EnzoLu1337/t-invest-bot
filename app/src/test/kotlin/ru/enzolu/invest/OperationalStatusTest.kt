package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.closeObservation
import ru.enzolu.invest.config.exchangeStatus
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.OperationalComponent
import ru.enzolu.invest.config.OperationalStatus
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.config.marketStatusDetail
import ru.enzolu.invest.config.normalizedOperationalWarnings
import ru.enzolu.invest.config.renderTelegram
import ru.enzolu.invest.config.toWeb
import ru.enzolu.invest.config.supportedInstrumentSeries

class OperationalStatusTest {
    @Test
    fun `persisted rating failures alone degrade a healthy status and worker failure remains visible`() {
        val now = Instant.parse("2026-10-30T16:15:00Z")
        val registry = OperationalStatusRegistry(Clock.fixed(now, ZoneOffset.UTC))
        val failed = ru.enzolu.invest.digest.collect.RatingCoverage(
            required = 1, checked = 1, successful = 0, missing = 0, confirmed = 0,
            lastAttempt = now, lastSuccess = now.minusSeconds(86400), oldestProofAgeSeconds = null,
            stages = mapOf(ru.enzolu.invest.domain.port.RatingStage.REGISTRY_ERROR to 1), unknownErrors = 0,
        )
        val ratings = ru.enzolu.invest.config.ratingStatus(failed, registry.snapshot("ratings"), now)
        ru.enzolu.invest.config.operationalState(listOf(OperationalComponent("FRESH"), ratings), null) shouldBe "WARNING"
        registry.failure("ratings", "Не удалось обновить рейтинги")
        val failedWorker = ru.enzolu.invest.config.ratingStatus(failed, registry.snapshot("ratings"), now)
        failedWorker.state shouldBe "FAILED"
        failedWorker.detail!! shouldContain "Не удалось обновить рейтинги"
        failedWorker.detail shouldContain "реестр ЦБ вернул ошибку поиска"
    }

    @Test
    fun `rating repository application errors are visible without server details`() {
        val registry = OperationalStatusRegistry(Clock.systemUTC())
        registry.recordRatings(mapOf(ru.enzolu.invest.domain.port.RatingStage.REGISTRY_ERROR to 2))
        registry.snapshot("ratings").state shouldBe "INCOMPLETE"
        registry.snapshot("ratings").detail shouldBe "реестр ЦБ вернул ошибку поиска · 2"
    }

    @Test
    fun `unsupported instrument boards are excluded from required market series`() {
        supportedInstrumentSeries(listOf("SBER" to "TQBR", "UNSUPPORTED" to "SPBRU")) shouldBe
            listOf("SBER" to "TQBR")
    }

    @Test
    fun `stale market detail explains freshness separately from series coverage`() {
        marketStatusDetail(23, 23, "STALE") shouldBe "23/23 серий, рыночные данные устарели"
    }

    @Test
    fun `operational warnings omit blank entries`() {
        normalizedOperationalWarnings(listOf("", "  ", "market stale", "market stale")) shouldBe
            listOf("market stale")
    }

    @Test
    fun `registry keeps the latest scheduler outcome and bounded warnings`() {
        val registry = OperationalStatusRegistry(Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC))
        registry.start("market-sync")
        registry.success("market-sync", "2/3 серий", List(20) { "warning-$it" })

        val state = registry.snapshot("market-sync")

        state.state shouldBe "SUCCESS"
        state.detail shouldBe "2/3 серий"
        state.warnings.size shouldBe 8
        state.completedAt shouldBe Instant.parse("2026-12-21T10:00:00Z")
    }

    @Test
    fun `telegram status exposes review coverage and blocked state`() {
        val component = OperationalComponent("SUCCESS", detail = "готово")
        val status = OperationalStatus(
            generatedAt = Instant.parse("2026-12-21T10:00:00Z"),
            overall = "WARNING",
            portfolio = component,
            marketData = component,
            digest = component,
            synchronization = component,
            research = component,
            sandboxExecutor = component,
            ai = component,
            warnings = listOf("review blocked", "Некоторые исследовательские факты устарели"),
            review = OperationalComponent(
                state = "BLOCKED",
                title = "Ревью остановлено",
                detail = "Данные частичные · Решений нет · Попытка 2",
                warnings = listOf("Некоторые исследовательские факты устарели"),
            ),
        )

        val rendered = status.renderTelegram()

        rendered shouldContain "Ревью остановлено"
        rendered shouldContain "Данные частичные · Решений нет · Попытка 2"
        rendered shouldContain "Некоторые исследовательские факты устарели"
    }
    @Test
    fun `weekly outcome describes the failing asset class and bounded totals`() {
        val outcome = ru.enzolu.invest.digest.render.ScreenOutcome(
            java.time.LocalDate.parse("2026-12-21"), ru.enzolu.invest.digest.render.ScreenState.PARTIAL,
            category = ru.enzolu.invest.digest.render.ScreenCategory.BONDS, selected = 2,
            completedCategories = 1, failedCategories = 1)
        outcome.detail shouldContain "облигации"
        outcome.detail shouldContain "кандидатов 2"
        val part = OperationalComponent("SUCCESS")
        val status = OperationalStatus(Instant.EPOCH, "WARNING", part, part, part, part, part, part, part,
            emptyList(), weeklySelection = outcome)
        status.renderTelegram() shouldContain "Отбор выполнен частично"
        status.toWeb().weeklySelection shouldBe outcome
    }
    @Test
    fun `Friday closes remain current on Sunday and a missing index is visible even within 54 hours`() {
        val friday = LocalDate.parse("2026-10-30")
        val now = Instant.parse("2026-11-01T19:00:00Z")
        val ready = MarketDataSync.INDICES.map { it.closeObservation(now, friday) }
        exchangeStatus(now, ready, friday, friday, friday).state shouldBe "FRESH"
        val delayed = ready.map {
            if (it.series.secid == "RGBITR") it.series.closeObservation(now, friday.minusDays(1)) else it
        }
        val status = exchangeStatus(now, delayed, friday, friday, friday)
        status.state shouldBe "STALE"
        status.warnings.single() shouldContain "RGBITR/SNDX"
        status.warnings.single() shouldContain "29.10.2026"
        status.warnings.single() shouldContain "30.10.2026"
        exchangeStatus(now, ready, friday, friday, friday).warnings shouldBe emptyList()
    }
}
