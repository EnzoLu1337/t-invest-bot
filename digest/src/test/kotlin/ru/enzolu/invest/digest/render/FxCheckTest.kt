package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.review.ReviewResearch
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.review.ReviewCoverage

class FxCheckTest {
    private val fixture = DigestRunFixture()
    private val date = fixture.date
    private val base = fixture.modelEligibleInput
    private val rate = "91.10".toBigDecimal()
    private val fx = Fact("F2", FactMetric.FX, FactValue.Decimal(rate, FactUnit.RUB_PER_UNIT, CurrencyCode.USD),
        FactSource.CBR, date, dimension = "USD")
    private val key = Fact("F3", FactMetric.KEY_RATE, FactValue.Decimal(16.toBigDecimal(), FactUnit.PERCENT),
        FactSource.CBR, date)
    private val row = RateRow("USD", "91,1", "USD 1 91,1")
    private val table = RateTable(FetchedPage(RateSource.CBR.url, row.quote, fixture.now), date, listOf(row))
    private var official: RateTable? = table
    private var secondary: RateTable? = null
    private var failed = false
    private val reads = mutableListOf<RateSource>()
    private var observations = 0
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource): RateTable? {
            reads += source
            if (source == RateSource.CBR && failed) error("private-error")
            return if (source == RateSource.CBR) official else secondary
        }
        override fun mirror(item: Headline): FetchedPage? = null
        override fun observations(window: MarketWindow): MarketValues {
            observations++
            return MarketValues(rate, if (window.series == MarketSeries.KEY_RATE) 16.toBigDecimal() else rate)
        }
    }

    private fun checkRate(fact: Fact = fx, budget: ResearchBudget = ResearchBudget(),
        checks: DigestMarketChecks = DigestMarketChecks(pages, fixture.clock)): String {
        val sheet = base.sheet.copy(facts = base.sheet.facts + fact)
        return checks.finish(sheet, emptyList(), budget).lines.joinToString(" ")
    }

    @Test
    fun `missing primary date mismatch malformed rows and conflicts have distinct explanations`() {
        official = null
        secondary = table.copy(page = table.page.copy(url = RateSource.FINMARKET.url))
        checkRate() shouldContain "нет курса ЦБ"
        official = table.copy(date = date.plusDays(1))
        checkRate() shouldContain "другая дата действия"
        official = table.copy(rows = listOf(row, row))
        checkRate() shouldContain "дублирующиеся строки"
        official = table
        checkRate() shouldContain "совпадает"
        val different = RateRow("USD", "91,2", "USD 1 91,2")
        secondary = table.copy(page = FetchedPage(RateSource.FINMARKET.url, different.quote, fixture.now), rows = listOf(different))
        checkRate() shouldContain "расхождение"
        secondary = table.copy(page = FetchedPage(RateSource.FINMARKET.url, row.quote + "\n" + different.quote, fixture.now),
            rows = listOf(row, different))
        checkRate() shouldContain "дублирующиеся строки"
        checkRate(fx.copy(date = date.minusDays(3))) shouldContain "устарел"
        checkRate(fx.copy(value = FactValue.Decimal(rate, FactUnit.RATIO))) shouldContain "единица"
    }

    @Test
    fun `failed requests are attempted once and key rate survives withheld FX in the model`() {
        failed = true
        val checks = DigestMarketChecks(pages, fixture.clock)
        val window = MarketWindow(MarketSeries.KEY_RATE, date.minusDays(1), date)
        repeat(2) { checks.observations(window) }
        val sheet = base.sheet.copy(facts = base.sheet.facts + listOf(fx, key))
        repeat(2) {
            val result = checks.finish(sheet, listOf("private-text"), ResearchBudget())
            result.lines.joinToString(" ") shouldContain "ошибка источника ЦБ"
            result.lines.joinToString(" ") shouldNotContain "private-error"
            val input = base.copy(sheet = sheet, research = result)
            val review = ReviewResearch().collect(input)
            review.coverage shouldBe ReviewCoverage.PARTIAL
            review.gaps.joinToString(" ") shouldContain "USD"
            review.gaps.joinToString(" ") shouldNotContain "private"
            review.evidence.single().id shouldBe key.id
            requireNotNull(input.modelRequest()).facts.map { it.id } shouldBe listOf("F1", "F3")
        }
        reads.count { it == RateSource.CBR } shouldBe 1
        observations shouldBe 1
    }

    @Test
    fun `budget exhaustion does not discard an already verified primary window`() {
        val checks = DigestMarketChecks(pages, fixture.clock)
        checkRate(budget = ResearchBudget(0), checks = checks) shouldContain "лимит проверок"
        checks.observations(MarketWindow(MarketSeries.USD, date.minusDays(1), date))
        checkRate(budget = ResearchBudget(0), checks = checks) shouldContain "совпадает"
        reads.size shouldBe 0
    }
    @Test
    fun `only the primary can confirm the observation`() {
        fxState(rate, null, listOf(rate)) shouldBe "NO_PRIMARY"
        fxState(rate, "91.1".toBigDecimal(), emptyList()) shouldBe "MATCH"
        fxState(rate, rate, listOf("91.2".toBigDecimal())) shouldBe "CONFLICT"
        fxState(0.toBigDecimal(), null, emptyList()) shouldBe "INVALID"
    }
}
