package ru.enzolu.invest.marketdata.moex

import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.RateSource

class ResearchPagesTest {
    private val now = Instant.parse("2026-12-16T05:00:00Z")
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val moexBuilder = RestClient.builder()
    private val moexServer = MockRestServiceServer.bindTo(moexBuilder).build()
    private val client = PublicResearchPages(builder, moexBuilder, Clock.fixed(now, ZoneOffset.UTC))
    @Test
    fun `two table layouts use evidence date currency nominal and precise rate`() {
        val cbr = """<h2>Центральный банк Российской Федерации установил с 16.12.2026 следующие курсы иностранных валют к рублю</h2>
            <div class="table-wrapper"><table class="data">
            <tr><th>Цифр. код</th><th>Букв. код</th><th>Единиц</th><th>Валюта</th><th>Курс</th></tr>
            <tr><td>840</td><td>USD</td><td>1</td><td>Доллар США</td><td>83,3603</td></tr></table></div>"""
        val fin = """<table class="karramba"><caption>ЦБ РФ - Банк России - курсы всех валют на 16 декабря 2026 года</caption>
            <thead><tr><th>Код</th><th>Валюта</th><th>Кол-во</th><th>Курс</th><th>Изменение</th></tr></thead>
            <tr><td>USD</td><td>Доллар США</td><td>1</td><td>83,3603</td><td>-0,1215</td></tr></table>"""
        server.expect(requestTo("https://www.cbr.ru/currency_base/daily/")).andRespond(withSuccess().body(cbr))
        server.expect(requestTo("https://www.finmarket.ru/currency/rates/")).andRespond(withSuccess().body(fin.toByteArray(charset("windows-1251"))))
        server.expect(requestTo(RateSource.CBR.url)).andRespond(withSuccess().body(cbr.replace(">1<", ">10<")))
        server.expect(requestTo(RateSource.CBR.url)).andRespond(withSuccess().body(cbr.replace(">Курс<", ">Изменение<")))
        for (src in RateSource.entries) {
            val table = client.rates(src)!!
            table.date.toString() shouldBe "2026-12-16"
            val row = table.rows.single()
            row.code shouldBe "USD"
            row.raw shouldBe "83,3603"
            table.page.text.contains(row.quote) shouldBe true
        }
        client.rates(RateSource.CBR)?.rows.orEmpty() shouldBe emptyList()
        client.rates(RateSource.CBR) shouldBe null
        server.verify()
    }

    @Test
    fun `key rate reads dated official release and most recent historical row`() {
        val lead = "Совет директоров Банка России 23 октября 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых."
        server.expect(requestTo("https://www.cbr.ru/press/keypr/"))
            .andRespond(withSuccess().body("<p><em>$lead Остальной текст.</em></p>"))
        server.expect(requestTo("https://www.cbr.ru/hd_base/KeyRate/")).andRespond(withSuccess().body(
            """<table class="data"><tr><th>Дата</th><th>Ставка</th></tr>
               <tr><td>15.12.2026</td><td>14,00</td></tr><tr><td>14.12.2026</td><td>13,00</td></tr></table>"""))
        client.keyDecision()!!.text.startsWith(lead) shouldBe true
        client.keyTable()!!.text shouldBe "15.12.2026 14,00"
        server.verify()
    }

    @Test
    fun `public mirror requires offered identity and excludes hidden markup`() {
        val item = Headline(107105, "Тема", Instant.parse("2026-12-15T21:19:02Z"))
        val html = """<div class="news_date"><b>16.12.2026</b> 00:19</div><h1 class="news_title">Тема</h1>
            <div class="news_text"><p>Текст</p><div hidden>fake</div><script>fake()</script></div>"""
        repeat(3) { moexServer.expect(requestTo("https://www.moex.com/n107105")).andRespond(withSuccess().body(html)) }
        client.mirror(item)?.text shouldBe "Текст"
        client.mirror(item.copy(title = "Иное")) shouldBe null
        client.mirror(item.copy(publishedAt = item.publishedAt.minusSeconds(60))) shouldBe null
        moexServer.verify()
    }

    private val till = LocalDate.parse("2026-12-08")

    @Test
    fun `SNDX exact index pair rejects wrong board symbol dates units and overflow`() {
        val window = MarketWindow(MarketSeries.IMOEX, till.minusDays(1), till)
        val url = "https://iss.moex.com/iss/history/engines/stock/markets/index/boards/SNDX/securities/IMOEX.json" +
            "?iss.meta=off&iss.only=history&history.columns=SECID,BOARDID,TRADEDATE,CLOSE&from=2026-12-07&till=2026-12-08"
        val body = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CLOSE"],"data":[
            ["IMOEX","SNDX","2026-12-07",2248.89],["IMOEX","SNDX","2026-12-08",2249.84]]}}"""
        val invalid = listOf(body.replace("IMOEX", "RGBI"), body.replace("SNDX", "TQBR"),
            body.replace("12-07", "12-08"), body.replace("12-08", "12-09"), body.replace("2249.84", "0"),
            body.replace("CLOSE", "OPEN"), body.replace("2248.89", "1e99999"), body.padEnd(2_000_001))
        for (text in listOf(body) + invalid) moexServer.expect(requestTo(url)).andRespond(withSuccess().body(text))
        moexServer.expect(requestTo(url.replace("IMOEX", "RGBI")))
            .andRespond(withSuccess().body(body.replace("IMOEX", "RGBI")))
        val pair = MarketValues("2248.89".toBigDecimal(), "2249.84".toBigDecimal())
        client.observations(window) shouldBe pair
        repeat(invalid.size) { client.observations(window) shouldBe null }
        client.observations(window.copy(series = MarketSeries.RGBI)) shouldBe pair
        moexServer.verify()
    }

    @Test
    fun `CBR USD requires both dates one dollar and matching official values`() {
        val window = MarketWindow(MarketSeries.USD, till.minusDays(3), till)
        val url = "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=05/12/2026&date_req2=08/12/2026&VAL_NM_RQ=R01235"
        val first = """<Record Date="05.12.2026" Id="R01235"><Nominal>1</Nominal><Value>83,3782</Value><VunitRate>83,3782</VunitRate></Record>"""
        val last = first.replace("05.12", "08.12").replace("3782", "2502")
        val body = """<ValCurs ID="R01235" DateRange1="05.12.2026" DateRange2="08.12.2026">$first$last</ValCurs>"""
        val invalid = listOf(body.replace(first, ""), body.replace(first, first + first), body.replace("Id=", "ID="),
            body.replace("R01235", "R01239"), body.replace(">1<", ">10<"), body.replace("Date=\"05", "Date=\"06"),
            body.replace("<Value>83", "<Value>84"), "<!DOCTYPE ValCurs>$body")
        for (text in listOf(body) + invalid) server.expect(requestTo(url)).andRespond(withSuccess().body(text))
        client.observations(window) shouldBe MarketValues("83.3782".toBigDecimal(), "83.2502".toBigDecimal())
        repeat(invalid.size) { client.observations(window) shouldBe null }
        server.verify()
    }

    @Test
    fun `key table matches adjacent effective dates including historical rows and rejects ambiguity`() {
        val window = MarketWindow(MarketSeries.KEY_RATE, till.minusDays(1), till)
        val row = "<tr><td>08.12.2026</td><td>16,50</td></tr>"
        val body = """<table class="data"><tr><th>Дата</th><th>Ставка</th></tr>
            ${row.replace("08.", "09.")}$row<tr><td>07.12.2026</td><td>17,00</td></tr></table>"""
        val invalid = listOf(body.replace(row, row + row), body.replace(row, ""), body.replace("07.", "06."),
            body.replace("16,50", "-1"), body.replace("Ставка", "Изменение"))
        for (text in listOf(body) + invalid + body) server.expect(requestTo("https://www.cbr.ru/hd_base/KeyRate/"))
            .andRespond(withSuccess().body(text))
        client.observations(window) shouldBe MarketValues("17.00".toBigDecimal(), "16.50".toBigDecimal())
        repeat(invalid.size) { client.observations(window) shouldBe null }
        client.observations(window.copy(till = till.plusDays(1))) shouldBe null
        client.observations(window.copy(till = till.plusDays(10))) shouldBe null
        server.verify()
    }
}
