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
import ru.enzolu.invest.domain.port.Headline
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
}
