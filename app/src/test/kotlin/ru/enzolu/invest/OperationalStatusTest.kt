package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.OperationalComponent
import ru.enzolu.invest.config.OperationalStatus
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.config.marketStatusDetail
import ru.enzolu.invest.config.normalizedOperationalWarnings
import ru.enzolu.invest.config.renderTelegram
import ru.enzolu.invest.config.supportedInstrumentSeries

class OperationalStatusTest {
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
                detail = "PARTIAL, решений 1, попытка 2; VALIDATION_FAILED",
                warnings = listOf("Некоторые исследовательские факты устарели"),
            ),
        )

        val rendered = status.renderTelegram()

        rendered shouldContain "Ревью · BLOCKED"
        rendered shouldContain "PARTIAL, решений 1, попытка 2"
        rendered shouldContain "Некоторые исследовательские факты устарели"
    }
}
