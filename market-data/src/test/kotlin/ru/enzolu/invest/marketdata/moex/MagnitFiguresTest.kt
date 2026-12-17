package ru.enzolu.invest.marketdata.moex

import io.kotest.matchers.shouldBe
import java.time.Clock
import org.junit.jupiter.api.Test
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

class MagnitFiguresTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = PublicResearchPages(builder, RestClient.builder(), Clock.fixed(java.time.Instant.parse("2026-12-31T21:00:00Z"), java.time.ZoneOffset.UTC))
    private val url = "https://www.magnit.com/ru/shareholders-and-investors/key-figures/"

    private fun row(vararg cells: String) = cells.mapIndexed { i, value ->
        """<z-table-col index="$i">$value</z-table-col>"""
    }.joinToString("", "<z-table-row>", "</z-table-row>")

    private val revenue = row("Выручка, млрд руб.", "1 856", "2 352", "2 545", "3 043", "3&nbsp;509")
    private val table = """
        <h3>Финансовые показатели</h3>
        <z-table :columns="['Показатель', '2021', '2022', '2023', '2024', '2025']" responsive>
        $revenue
        ${row("Рост выручки год к году, %", "19,5", "26,7", "8,2", "19,6", "15,3")}
        ${row("Маржа EBITDA, %", "7,2", "6,8", "6,5", "5,6", "4,8")}
        ${row("Маржа чистой прибыли, %", "2,8", "1,4", "2,6", "1,6", "-0,5")}
        ${row("Капитальные затраты, млрд руб.", "67", "49", "73", "161", "187")}
        ${row("Чистый долг / EBITDA", "1,5x", "0,7x", "1,0x", "1,5x", "2,9x")}
        </z-table>
    """.trimIndent()

    @Test
    fun `roll forward only to five consecutive years completed in Moscow`() {
        fun shifted(by: Int) = table.replace(Regex("20[0-9]{2}")) { (it.value.toInt() + by).toString() }
        for (body in listOf(shifted(1), shifted(2), shifted(1).replace("2026", "2027")))
            server.expect(requestTo(url)).andRespond(withSuccess().body(body))
        client.magnitFigures().map { it.year } shouldBe (2022..2026).toList()
        repeat(2) { client.magnitFigures() shouldBe emptyList() }
        server.verify()
    }

    @Test
    fun `Magnit reads annual amounts margins and multiples from the financial table only`() {
        server.expect(requestTo(url)).andRespond(withSuccess().body(
            "<h3>Операционные показатели</h3><z-table>$revenue</z-table>$table"))
        val years = client.magnitFigures()
        years.map { it.year } shouldBe listOf(2021, 2022, 2023, 2024, 2025)
        years.first().revenue shouldBe Money.of("1856000000000", CurrencyCode.RUB)
        years.last().apply {
            revenue shouldBe Money.of("3509000000000", CurrencyCode.RUB)
            netMargin shouldBe Ratio.ofPercent("-0.5")
            ebitdaMargin shouldBe Ratio.ofPercent("4.8")
            capex shouldBe Money.of("187000000000", CurrencyCode.RUB)
            leverage shouldBe "2.9".toBigDecimal()
        }
        server.verify()
    }

    @Test
    fun `reject ambiguous headers indices units malformed groups or conflicting growth`() {
        val invalid = listOf(
            table + table, table.replace("2024", "2023"), table.replace(revenue, revenue + revenue),
            table.replace("index=\"4\"", "index=\"3\""), table.replace("3&nbsp;509", "35 09"),
            table.replace("млрд", "млн"), table.replace("2,9x", "2,9%"), table.replace("-0,5", "н/д"),
            table.replace("15,3", "16,3"), table.replace("Маржа EBITDA", "EBITDA"),
        )
        invalid.forEach { server.expect(requestTo(url)).andRespond(withSuccess().body(it)) }
        invalid.forEach { client.magnitFigures() shouldBe emptyList() }
        server.verify()
    }
}
