package ru.enzolu.invest.marketdata.moex

import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

class IssuerHighlightsTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)
    private val pages = PublicResearchPages(builder, RestClient.builder(), clock)

    private fun expect(url: String, bodies: List<String>) = bodies.forEach {
        server.expect(requestTo(url)).andRespond(withSuccess().body(it))
    }

    private fun chart(name: String, data: String) = """
        <div class="text-four-charts__chart" data-chart='{"datasets":[{"data":[$data],"type":"bar","theme":"green2"}],"type":"bar","labels":[2023,2024,2025],"showDataLabels":true,"showLabel":true}'>
        <h3 class="bar-chart-card__title">$name</h3></div>
    """

    @Test
    fun `Polyus aligns chart years and refuses shifted duplicate or invalid series`() {
        val revenue = chart("Выручка, млн долл", "5237,7343,8723")
        val body = """
            <h2 class="dashboard__title">Показатели и результаты за 2025 год</h2>
            <div class="text-four-charts__charts">
            $revenue
            ${chart("ТСС, долл/унция", "360,383,739")}
            ${chart("Общий объем производства золота, тыс. унций", "2799,3002,2529")}
            </div>
        """
        val bad = listOf(body.replaceFirst("2023,2024", "2022,2024"), body.replace("ТСС", "AISC"),
            body.replace(revenue, revenue + revenue), body.replace("7343", "null"),
            body.replace("5237,7343", "5237"), body.replace("5237", "5.237"),
            body.replace("2025", "2026"), body.replaceFirst("2025 год", "2024 год"))
        expect("https://www.polyus.com/ru/investors/", listOf(body) + bad)
        val rows = pages.polyusFigures()
        rows.map { it.year } shouldBe listOf(2023, 2024, 2025)
        rows.last().revenue shouldBe Money.of("8723000000", CurrencyCode.USD)
        rows.last().tccPerOunce shouldBe Money.of("739", CurrencyCode.USD)
        rows.first().goldThousandOunces shouldBe 2799
        bad.forEach { pages.polyusFigures() shouldBe emptyList() }
        server.verify()
    }

    private fun row(vararg cells: String) = cells.joinToString("", "<tr>", "</tr>") { "<td>$it</td>" }

    @Test
    fun `Nornickel uses USD millions and checks both published ratios`() {
        val income = row("Чистая прибыль", "1 815", "2 470", "36%")
        val body = """
            <figure class="b-table"><figcaption>Ключевые показатели, <span class="figure-caption__units">млн&nbsp;долл. США, если не указано иное</span></figcaption>
            <div class="b-table__sticky-head"><table><thead>
            ${row("Показатель", "2024", "2025", "Изменение")}
            </thead></table></div>
            <div class="b-table__content"><table><tbody>
            ${row("Выручка", "12&nbsp;535", "13 763", "10%")}
            ${row("EBITDA<span class='tooltip'>Показатель не МСФО</span>", "5 196", "5 668", "9%")}
            $income
            ${row("Чистый долг", "8 586", "9 138", "6%")}
            ${row("Чистый долг / 12M EBITDA", "1,7x", "1,6x", "–0,1x")}
            </tbody></table></div></figure>
        """
        val bad = listOf(body + body, body.replace("2024", "2023"), body.replace("млн", "млрд"),
            body.replace(income, income + income), body.replace("1,7x", "1,6x"), body.replace("1,6x", "1,7x"),
            body.replace("13 763", "137 63"), body.replace("5 668", "0"))
        expect("https://ar2025.nornickel.ru/business-overview/financial-overview/", listOf(body) + bad)
        val rows = pages.nornickelFigures()
        rows.map { it.year } shouldBe listOf(2024, 2025)
        rows.first().profit shouldBe Money.of("1815000000", CurrencyCode.USD)
        rows.last().netDebtToEbitda shouldBe "1.6".toBigDecimal()
        bad.forEach { pages.nornickelFigures() shouldBe emptyList() }
        server.verify()
    }

    @Test
    fun `RusHydro distinguishes signed group results and margins from relative changes`() {
        val net = row("Чистая прибыль/убыток, млрд руб.", "32,1", "-61,2", "117,8", "292,5")
        val body = """
            <div class="header__title">Годовой отчет 2025</div>
            <div><h4>Показатели прибыли</h4></div><div class="table-container"><table class="table__data"><thead>
            ${row("Показатель", "2023", "2024", "2025", "2025/ 2024, %")}
            </thead><tbody>
            ${row("EBITDA, млрд руб.", "132,1", "150,8", "219,7", "45,7")}
            ${row("Рентабельность по EBITDA, %", "23,2", "23,5", "29,6", "26,0")}
            $net
            ${row("Рентабельность по чистой прибыли, %", "5,6", "-9,5", "15,8", "266,3")}
            </tbody></table></div>
        """
        val bad = listOf(body.replace("2023", "2024"), body.replace("млрд", "млн"), body.replace("-9,5", "9,5"),
            body.replace(net, net + net), body.replace("Показатели прибыли", "Расходы"),
            body.replace("Чистая прибыль/убыток", "Скорректированная чистая прибыль"), body.replace("15,8", "15,8%"))
        expect("https://ar2025.rushydro.ru/results/economics-and-finance.html", listOf(body) + bad)
        val rows = pages.rusHydroFigures()
        rows.map { it.year } shouldBe listOf(2023, 2024, 2025)
        rows[1].profit shouldBe Money.of("-61200000000", CurrencyCode.RUB)
        rows.last().netMargin shouldBe Ratio.ofPercent("15.8")
        rows.first().ebitda shouldBe Money.of("132100000000", CurrencyCode.RUB)
        bad.forEach { pages.rusHydroFigures() shouldBe emptyList() }
        server.verify()
    }
}
