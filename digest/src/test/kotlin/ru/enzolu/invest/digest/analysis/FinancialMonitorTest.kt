package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FinancialObservations
import ru.enzolu.invest.domain.port.FinancialReading
import ru.enzolu.invest.domain.port.GroupResults
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer
import ru.enzolu.invest.domain.port.MagnitYear
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.YandexFigures
import ru.enzolu.invest.domain.port.YandexRelease

class FinancialMonitorTest {
    private val now = Instant.parse("2026-12-13T20:59:59Z")
    private val rows = mutableListOf<FinancialObservation>()
    private val history = object : FinancialObservations {
        override fun append(observation: FinancialObservation) = rows.add(observation)
        override fun recent(at: Instant) = rows.filter { it.checkedAt <= at }.reversed().groupBy { it.issuer }
    }
    private var calls = 0
    private var year = 2025
    private var revenue = "120"
    private var quarter = 2
    private var available = true
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
        fun rub(value: String) = Money(value.toBigDecimal().movePointRight(9), CurrencyCode.RUB)
        override fun magnitFigures(): List<MagnitYear> {
            calls++
            if (!available) error("private")
            return (year - 4..year).map { y ->
                MagnitYear(y, rub(if (y == year) revenue else "100"), Ratio.ofPercent("5"),
                    Ratio.ofPercent(if (y == year) "-0.1" else "0.1"), rub("5"), "1.5".toBigDecimal())
            }
        }
        override fun yandexReleases(year: Int?) = listOf(YandexRelease(2026, quarter))
        override fun yandexFigures(release: YandexRelease): YandexFigures {
            val current = GroupResults(rub("120"), rub("5"), rub("9"))
            val prior = current.copy(revenue = rub("100"))
            return YandexFigures(current, current.copy(revenue = rub("400")), rub("5"), "0.2".toBigDecimal(),
                if (quarter == 2) prior else null, prior)
        }
    }

    private fun command(at: Instant): ResearchCommand {
        val clock = Clock.fixed(at, ZoneOffset.UTC)
        return ResearchCommand({ emptyList() }, clock = clock, events = ResearchEvents({ emptyList() }),
            monitor = FinancialMonitor(pages, history, clock)) { NewsPage(emptyList(), false) }
    }

    @Test
    fun `thresholds include exact boundaries and separate zero bases from missing evidence`() {
        fun material(metric: Indicator, old: String?, value: String) =
            metric.material(FinancialReading(value.toBigDecimal(), old?.toBigDecimal()))
        material(Indicator.REVENUE, "100", "119.999") shouldBe false
        material(Indicator.REVENUE, "100", "80") shouldBe true
        material(Indicator.PROFIT, "-100", "-80") shouldBe true
        material(Indicator.PROFIT, "0", "1") shouldBe true
        material(Indicator.PROFIT, "0", "0") shouldBe false
        material(Indicator.NET_MARGIN, "-0.001", "0.001") shouldBe true
        material(Indicator.EBITDA_MARGIN, "0.01", "0.02999") shouldBe false
        material(Indicator.EBITDA_MARGIN, "0.01", "0.03") shouldBe true
        material(Indicator.LEVERAGE, "1.0", "1.49") shouldBe false
        material(Indicator.LEVERAGE, "1.0", "0.5") shouldBe true
        material(Indicator.TCC_PER_OZ, null, "10") shouldBe false
    }

    @Test
    fun `weekly baseline is not news and corrections compare against saved numbers only once`() {
        val first = command(now)
        first.events() shouldContain "Нет событий"
        calls shouldBe 0
        val baseline = first.financialChanges()
        baseline shouldContain "Первая проверка"
        baseline shouldContain "MGNT"
        baseline shouldContain "Выручка"
        first.events() shouldNotContain "Пересмотр"
        command(now).financialChanges() shouldBe baseline
        calls shouldBe 1
        revenue = "96"
        val next = command(now.plusSeconds(1))
        next.financialChanges() shouldContain "Пересмотр"
        next.events() shouldContain "MGNT"
        next.events() shouldNotContain "Нет событий"
        next.events() shouldNotContain "YDEX"
        calls shouldBe 2
        val repeat = command(now.plusSeconds(604801))
        repeat.financialChanges() shouldContain "Без новых изменений"
        repeat.events() shouldNotContain "MGNT"
        calls shouldBe 3
    }

    @Test
    fun `new annual report compares published years and event callback keeps its original snapshot`() {
        year = 2024
        command(now).financialChanges() shouldContain "MGNT · 2024 год"
        val bot = command(now.plusSeconds(1))
        val before = bot.report().eventReview!!
        year = 2025
        val report = bot.financialChanges()
        report shouldContain "MGNT · 2025 год"
        report shouldContain "Новый период"
        before.value shouldNotContain "MGNT"
        bot.report().eventReview!!.value shouldContain "MGNT"
        bot.events() shouldContain "Чистая маржа"
        bot.events() shouldContain "/news changes"
        val input = DigestRunFixture().modelEligibleInput
        val digest = bot.digest(input.copy(sheet = input.sheet.copy(capturedAt = now.plusSeconds(1))))
        digest.research.lines.joinToString("\n") shouldContain "MGNT"
        digest.research.lines.joinToString("\n") shouldNotContain "/news"
        calls shouldBe 2
    }

    @Test
    fun `new quarter never uses previous quarter or cumulative data as its year ago baseline`() {
        command(now).financialChanges()
        quarter = 3
        val bot = command(now.plusSeconds(1))
        val report = bot.financialChanges()
        report.substringAfter("YDEX").substringBefore("\n\n") shouldContain "Нет сопоставимых данных"
        bot.events() shouldNotContain "YDEX"
    }

    @Test
    fun `failures and regressed periods never replace a good sample or leak stale signals`() {
        command(now).financialChanges()
        available = false
        val next = command(now.plusSeconds(1))
        next.financialChanges() shouldNotContain "private"
        next.financialChanges() shouldContain "MGNT · нет свежих данных"
        calls shouldBe 2
        available = true
        year = 2024
        command(now.plusSeconds(3601)).financialChanges()
        rows.count { it.issuer == Issuer.MGNT } shouldBe 1
        next.events() shouldNotContain "MGNT"
    }
}
