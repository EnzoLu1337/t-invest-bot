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
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AnnualReport
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.ListedStatement
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.StatementKind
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
    fun `public calendar accepts only visible original messages with matching owner id and time`() {
        val url = "https://t.me/s/rosstat_official?q=%D0%98%D0%9F%D0%A6"
        val row = """<div class="tgme_widget_message" data-post="rosstat_official/4161">
            <a class="tgme_widget_message_owner_name" href="https://t.me/rosstat_official">Росстат</a>
            <div class="tgme_widget_message_text"><i class="emoji">🧮</i> 100,25% – <mark>ИПЦ</mark><br>#ИПЦ_неделя</div>
            <a class="tgme_widget_message_date" href="https://t.me/rosstat_official/4161"><time datetime="$now"></time></a></div>"""
        val bad = listOf(row.replace("rosstat_official", "other"), row.replace("/4161", "/04161"),
            row.replace("href=\"https://t.me/rosstat_official/4161", "href=\"https://t.me/rosstat_official/8"),
            row.replace("Росстат", "<i class='tgme_widget_message_forwarded_from_name'>other</i>"),
            row.replace("$now", now.plusSeconds(1).toString()), row.replace("data-post", "hidden data-post"), row + row)
        for (page in listOf(row) + bad) server.expect(requestTo(url)).andRespond(withSuccess().body(page))
        client.calendarPosts(CalendarSource.ROSSTAT) shouldBe listOf(CalendarPost(4161, now, "100,25% – ИПЦ #ИПЦ_неделя"))
        for (ignored in bad) client.calendarPosts(CalendarSource.ROSSTAT) shouldBe emptyList()
        server.verify()
    }

    @Test
    fun `business listing and article require exact links and dated publisher markup`() {
        val root = "https://www.interfax.ru/business/"
        val row = """<div><time datetime="2026-12-16T08:00"></time><a href="/business/42"><h3>Рынок акций</h3></a></div>"""
        server.expect(requestTo(root)).andRespond(withSuccess().body(
            """<div class="timeline">$row${row.replace("42", "8?x")}${row.replace("42", "03")}$row</div>"""))
        val html = """
            <link rel="canonical" href="${root}42">
            <meta property="article:published_time" content="2026-12-16T08:00+03:00">
            <article itemprop="articleBody"><h1 itemprop="headline">Рынок акций</h1>
            <p hidden>ignore</p><p>Первый &amp; второй</p><p>Итоги сессии</p><p>Третий</p></article>
        """
        for (page in listOf(html, html.replace("42", "43"), html.replace("+03:00", ""), html.replace("<p>", "<p hidden>")))
            server.expect(requestTo(root + "42")).andRespond(withSuccess().body(page))
        val expected = Headline(42, "Рынок акций", now)
        client.interfaxIndex() shouldBe listOf(expected)
        val article = client.interfaxArticle(42)!!
        article.headline shouldBe expected
        article.page.text shouldBe "Первый & второй\nИтоги сессии"
        article.page.url shouldBe root + "42"
        repeat(3) { client.interfaxArticle(42) shouldBe null }
        client.interfaxArticle(-1) shouldBe null
        server.verify()
    }

    private val phor = AnnualReport(2025)
    private val annual = """
        <h2>Основные финансовые показатели</h2><figure class="b-table">
        <div class="b-table__sticky-head"><table><thead><tr>
        <th>Показатель</th><th>2023</th><th>2024</th><th>2025</th><th>Изменение 2025 к 2024, %</th>
        </tr></thead></table></div>
        <div class="b-table__content"><table><thead aria-hidden="true"><tr><th>2025</th></tr></thead><tbody>
        <tr><td>Выручка, млн руб.</td><td>440 304,0</td><td>507 689,0</td><td><strong>573&nbsp;628,0</strong></td><td>13,0</td></tr>
        <tr><td>EBITDA, млн руб.</td><td>183 038,0</td><td>177 005,0</td><td>176 317,0</td><td>(0,4)</td></tr>
        <tr><td>Чистая прибыль, млн руб.</td><td>86 141,0</td><td>84 469,0</td><td>114 243,0</td><td>35,2</td></tr>
        <tr><td>Чистая прибыль скорректированная, млн руб.</td><td>104 105,0</td><td>100 372,0</td><td>102 904,0</td><td>2,5</td></tr>
        <tr><th></th><th>31.12.2023</th><th>31.12.2024</th><th>31.12.2025</th><th>Изменение 2025 к 2024, %</th></tr>
        <tr><td>Чистый долг, млн руб.</td><td>223 207,0</td><td>325 356,0</td><td>320 468,0</td><td>(1,5)</td></tr>
        <tr><td>Чистый долг / EBITDA скорректированная, за 12 месяцев, коэф.</td><td>1,3</td><td>1,9</td><td>1,6</td><td>(15,7)</td></tr>
        <tr><td>Чистый долг&nbsp;/ EBITDA за 12 месяцев, коэф.</td><td>1,2</td><td>1,8</td><td>1,8</td><td>(1,1)</td></tr>
        </tbody></table></div></figure>
    """.trimIndent()

    @Test
    fun `annual index uses latest completed interactive year and verifies the linked table`() {
        val fixed = Clock.fixed(Instant.parse("2027-01-02T00:00:00Z"), ZoneOffset.UTC)
        val adapter = PublicResearchPages(builder, moexBuilder, fixed)
        val index = "https://www.phosagro.ru/investors/reports/year/"
        fun link(year: Int) = """<a href="https://ar$year.phosagro.ru/">ИНТЕРАКТИВНАЯ ВЕРСИЯ $year</a>"""
        val next = annual.replace("2025", "2026").replace("2024", "2025").replace("2023", "2024")
        server.expect(requestTo(index)).andRespond(withSuccess().body(
            "<template v-slot:body>" + link(2025) + link(2026) + link(2027) + "</template>"))
        val url = "https://ar2026.phosagro.ru/perfomance-review/financial-performance/"
        server.expect(requestTo(url)).andRespond(withSuccess().body(next))
        server.expect(requestTo(url)).andRespond(withSuccess().body(annual))
        val bad = listOf(link(2026).replace(".ru/", ".ru.invalid/"), link(2026).replace("ВЕРСИЯ 2026", "ВЕРСИЯ 2025"),
            "<template>" + link(2026) + "</template>", link(2026) + link(2026))
        bad.forEach { server.expect(requestTo(index)).andRespond(withSuccess().body(it)) }
        val report = checkNotNull(adapter.latestAnnualReport())
        report.year shouldBe 2026
        adapter.annualFigures(report).map { it.year } shouldBe listOf(2024, 2025, 2026)
        adapter.annualFigures(report) shouldBe emptyList()
        bad.forEach { adapter.latestAnnualReport() shouldBe null }
        server.verify()
    }

    @Test
    fun `annual figures use matching headings and unadjusted rows in millions with a separate multiple`() {
        server.expect(requestTo("https://ar2025.phosagro.ru/perfomance-review/financial-performance/")).andRespond(withSuccess().body(annual))
        val rows = client.annualFigures(phor)
        rows.map { it.year } shouldBe listOf(2023, 2024, 2025)
        rows.first().netDebtToEbitda shouldBe "1.2".toBigDecimal()
        rows.last().apply {
            revenue shouldBe Money.of("573628000000", CurrencyCode.RUB)
            profit shouldBe Money.of("114243000000", CurrencyCode.RUB)
            netDebt shouldBe Money.of("320468000000", CurrencyCode.RUB)
            ebitda shouldBe Money.of("176317000000", CurrencyCode.RUB)
            netDebtToEbitda shouldBe "1.8".toBigDecimal()
        }
        server.verify()
    }

    @Test
    fun `reject ambiguous shifted inconsistent or incomplete annual tables`() {
        val invalid = listOf(
            annual + annual, annual.replace("2024</th>", "2023</th>"),
            annual.replace("31.12.2025", "30.09.2025"), annual.replace("Выручка, млн", "Выручка, млрд"),
            annual.replace("Чистая прибыль скорректированная", "Чистая прибыль"),
            annual.replace("573&nbsp;628,0", "57 36 28,0"), annual.replace("114 243,0", "нет данных"),
            annual.replace("<td>507 689,0</td>", ""), annual.replace("1,8", "1,6"),
            annual.replace("Чистый долг&nbsp;/ EBITDA за", "Чистый долг / EBITDA скорректированная, за"),
            annual.replace("</tbody>", "<tr><td>Выручка, млн руб.</td><td>1,0</td><td>2,0</td><td>3,0</td><td>50,0</td></tr></tbody>"),
            annual.replace("320 468,0", "320 468,0%"), annual.replace("176 317,0", "0,0"),
        )
        invalid.forEach { server.expect(requestTo(phor.url)).andRespond(withSuccess().body(it)) }
        invalid.forEach { client.annualFigures(phor) shouldBe emptyList() }
        server.verify()
    }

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
    fun `key decision keeps only a unique visible meeting notice from the release body`() {
        val lead = "Совет директоров Банка России 18 декабря 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых."
        val notice = "Следующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос об уровне ключевой ставки, запланировано на 12 февраля 2027 года. Время публикации пресс-релиза о решении Совета директоров Банка России и среднесрочного прогноза – 13:30 по московскому времени."
        val linked = notice.replace("12 февраля", "<a href='/dkp/cal_mp/#t14'>12&nbsp;февраля</a>")
        for (extra in listOf("<p hidden>$notice</p>", "<p>$notice</p>")) {
            server.expect(requestTo("https://www.cbr.ru/press/keypr/")).andRespond(withSuccess().body(
                """<main id="content"><div class="landing-text"><p><em>$lead Остальной текст.</em></p>
                   <p>30 декабря 2026 года выйдет резюме.</p><p>$linked</p>$extra</div></main><p>$notice</p>"""))
        }
        client.keyDecision()!!.text shouldBe "$lead\n$notice"
        client.keyDecision()!!.text shouldBe lead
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
    fun `CBR CNY requires the yuan fixing and matching official values`() {
        val window = MarketWindow(MarketSeries.CNY, till.minusDays(3), till)
        val url = "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=05/12/2026&date_req2=08/12/2026&VAL_NM_RQ=R01375"
        val first = """<Record Date="05.12.2026" Id="R01375"><Nominal>1</Nominal><Value>12,3782</Value><VunitRate>12,3782</VunitRate></Record>"""
        val last = first.replace("05.12", "08.12").replace("3782", "3602")
        val body = """<ValCurs ID="R01375" DateRange1="05.12.2026" DateRange2="08.12.2026">$first$last</ValCurs>"""
        val invalid = listOf(body.replace(first, ""), body.replace("R01375", "R01376"),
            body.replace("<Value>12", "<Value>13"), body.replace(">1<", ">10<"))
        for (text in listOf(body) + invalid) server.expect(requestTo(url)).andRespond(withSuccess().body(text))
        client.observations(window) shouldBe MarketValues("12.3782".toBigDecimal(), "12.3602".toBigDecimal())
        repeat(invalid.size) { client.observations(window) shouldBe null }
        server.verify()
    }

    @Test
    fun `CBR EUR requires the euro fixing and matching official values`() {
        val window = MarketWindow(MarketSeries.EUR, till.minusDays(3), till)
        val url = "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=05/12/2026&date_req2=08/12/2026&VAL_NM_RQ=R01239"
        val first = """<Record Date="05.12.2026" Id="R01239"><Nominal>1</Nominal><Value>89,3782</Value><VunitRate>89,3782</VunitRate></Record>"""
        val last = first.replace("05.12", "08.12").replace("3782", "2502")
        val body = """<ValCurs ID="R01239" DateRange1="05.12.2026" DateRange2="08.12.2026">$first$last</ValCurs>"""
        val invalid = listOf(body.replace(first, ""), body.replace("R01239", "R01375"),
            body.replace("<Value>89", "<Value>90"), body.replace(">1<", ">10<"))
        for (text in listOf(body) + invalid) server.expect(requestTo(url)).andRespond(withSuccess().body(text))
        client.observations(window) shouldBe MarketValues("89.3782".toBigDecimal(), "89.2502".toBigDecimal())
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

    @Test
    fun `X5 uses only the record and per share columns and rejects ambiguous dates`() {
        val row = """<tr><td>9М 2026</td><td>11 декабря 2026 г.</td><td>12 декабря 2026 г.</td>
            <td>10 декабря 2026 г.</td><td>50 183 377 800,00</td><td>204,00</td></tr>"""
        val table = """<table><thead><tr><th></th><th>Дата закрытия реестра</th><th>Экс-дивидендная дата</th>
            <th>Последний день для покупки акций с&nbsp;дивидендами в&nbsp;режиме Т+1</th>
            <th>Сумма<br>дивидендов, руб.</th><th>Дивиденды на&nbsp;одну акцию, руб.</th></tr></thead>
            <tbody>$row</tbody></table>"""
        val invalid = listOf(table.replace(row, row + row.replace("204,00", "205,00")),
            table.replace("204,00", "0"), table.replace("204,00", "1.2e6"),
            table.replace("11 декабря", "31 ноября"), table.replace("на&nbsp;одну акцию", "на ГДР"),
            table.replace("Дата закрытия реестра", "Дата выплаты"), table + table)
        for (text in listOf(table) + invalid) server.expect(requestTo("https://www.x5.ru/ru/investors/dividends/"))
            .andRespond(withSuccess().body(text))
        client.issuerDividends(DividendIssuer.X5) shouldBe
            mapOf(LocalDate.parse("2026-12-11") to Money.of("204", CurrencyCode.RUB))
        repeat(invalid.size) { client.issuerDividends(DividendIssuer.X5) shouldBe emptyMap() }
        server.verify()
    }

    @Test
    fun `PhosAgro requires a share rather than a GDR and distinguishes decision and record dates`() {
        val row = """<z-table-row><z-table-col index="0">1-2 кв.25</z-table-col><z-table-col index="1">35 353,5</z-table-col>
            <z-table-col index="2">91</z-table-col><z-table-col index="3">273</z-table-col>
            <z-table-col index="4">11.09.2025</z-table-col><z-table-col index="5">01.10.2025</z-table-col></z-table-row>"""
        val table = """<z-table title="История выплат дивидендов"
            :columns="['Квартал', 'Общий размер объявленных дивидендов, млн руб.', 'Размер дивидендов на 1 гдр, руб.', 'Размер дивидендов&lt;br /&gt;на&nbsp;1&nbsp;акцию, руб.', 'Дата принятия решения о выплате', 'Дата списка лиц, имеющих право на&nbsp;получение дивидендов']">
            $row</z-table>"""
        val invalid = listOf(table.replace("акцию", "гдр"), table.replace("Дата списка лиц", "Дата выплаты"),
            table.replace("01.10", "31.09"), table.replace(row, row + row), table.replace("273", "-273"),
            table.replace("""index="3"""", """index="2""""))
        for (text in listOf(table) + invalid) server.expect(requestTo("https://www.phosagro.ru/investors/dividends/"))
            .andRespond(withSuccess().body(text))
        client.issuerDividends(DividendIssuer.PHOR) shouldBe
            mapOf(LocalDate.parse("2025-10-01") to Money.of("273", CurrencyCode.RUB))
        repeat(invalid.size) { client.issuerDividends(DividendIssuer.PHOR) shouldBe emptyMap() }
        server.verify()
    }

    @Test
    fun `Lukoil reads individual declarations across tables and excludes totals and duplicates`() {
        val table = """<table class="ms-rteTable-default"><tbody><tr><th>Год выплаты</th><th>По результатам</th>
            <th>Дивиденд на 1 акцию,<br />руб.</th><th>Размер объявленных дивидендов, руб.</th>
            <th>Дата, на которую определяются лица, имеющие право на получение дивидендов</th></tr>
            <tr><td>2026*</td><td>девяти месяцев 2026 года</td><td>535</td><td>370 683 182 670</td>
            <td>9&#160;декабря 2026&#160;года</td></tr>
            <tr><td>Всего</td><td></td><td>535</td><td></td><td>8 декабря 2026 года</td></tr></tbody></table>"""
        val second = table.replace("9&#160;", "4&#160;").replace("декабря", "мая").replace("535", "278")
        val url = "https://lukoil.ru/InvestorAndShareholderCenter/Securities/Dividends"
        for (page in listOf(table + second, table + table, table.replace("1 акцию", "1 ГДР")))
            server.expect(requestTo(url)).andRespond(withSuccess().body(page))
        client.issuerDividends(DividendIssuer.LKOH) shouldBe mapOf(
            LocalDate.parse("2026-12-09") to Money.of("535", CurrencyCode.RUB),
            LocalDate.parse("2026-05-04") to Money.of("278", CurrencyCode.RUB))
        repeat(2) { client.issuerDividends(DividendIssuer.LKOH) shouldBe emptyMap() }
        server.verify()
    }

    @Test
    fun `X5 assigns standard only from the adjacent statement section and verifies date period and issuer`() {
        val html = """<h2>РСБУ</h2><section class="table-with-fin-result"><div class="table-with-fin-result__desktop">
            <table><thead><tr><td>Название</td><td>Дата</td><td>Документ</td></tr></thead><tbody>
            <tr><td>Бухгалтерская отчетность ПАО «Корпоративный центр ИКС 5» за&nbsp;9 месяцев 2026 г.</td>
            <td>29.10.2026</td><td><a href="https://www.x5.ru/wp-content/uploads/2026/report.pdf">Скачать</a></td></tr>
            </tbody></table></div></section>"""
        for (body in listOf(html, html.replace("РСБУ", "МСФО"), html.replace("ИКС 5", "Другое"),
            html.replace("29.10", "29.09"), html.replace("29.10", "31.11"), html.replace("www.x5.ru", "evil.invalid"),
            html.replace("29.10", "30.12"))) {
            server.expect(requestTo("https://www.x5.ru/ru/investors/financial-statements/")).andRespond(withSuccess().body(body))
        }
        client.statements(ReportIssuer.X5) shouldBe listOf(ListedStatement(2026, 9, LocalDate.parse("2026-10-29"), StatementKind.RAS))
        repeat(6) { client.statements(ReportIssuer.X5) shouldBe emptyList() }
        server.verify()
    }

    @Test
    fun `PhosAgro reads only the financial tab of the matching year and quarter`() {
        val html = """<template v-slot:body=""><template v-slot:content=""><z-tabs-content id="fin-quarter-3_quartal-2026">
            <z-filelist-item icon="pdf" date="23.10.2026"><z-link href="https://cdn.phosagro.ru/upload/iblock/60d/doc.pdf">
            Консолидированная промежуточная сокращенная финансовая отчетность за девять месяцев, закончившихся 30 сентября 2026 года
            </z-link></z-filelist-item></z-tabs-content></template></template>"""
        for (body in listOf(html, html.replace("fin-quarter", "financial-quarter"), html.replace("3_quartal", "2_quartal"), html.replace("fin-quarter", "other"),
            html.replace("девять", "шесть"), html.replace("cdn.phosagro.ru", "evil.invalid"), html.replace("icon=", "hidden icon=")))
            server.expect(requestTo("https://www.phosagro.ru/investors/reports_and_results/")).andRespond(withSuccess().body(body))
        repeat(2) {
            client.statements(ReportIssuer.PHOR) shouldBe listOf(
                ListedStatement(2026, 9, LocalDate.parse("2026-10-23"), StatementKind.CONSOLIDATED))
        }
        repeat(5) { client.statements(ReportIssuer.PHOR) shouldBe emptyList() }
        server.verify()
    }
}
