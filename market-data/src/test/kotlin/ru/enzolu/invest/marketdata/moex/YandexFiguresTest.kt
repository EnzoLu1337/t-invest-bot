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
import ru.enzolu.invest.domain.port.YandexRelease

class YandexFiguresTest {
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = PublicResearchPages(builder, RestClient.builder(), Clock.systemUTC())
    private val third = YandexRelease.Q3
    private val summary = """
        <table><tbody>
        <tr><td>В млрд руб.</td><td></td><td colspan="3">Три месяца,<br>закончившиеся 30 сентября</td><td colspan="3">Девять месяцев, закончившиеся 30 сентября</td></tr>
        <tr><td></td><td></td><td>2026</td><td>2025</td><td>Изменение</td><td>2026</td><td>2025</td><td>Изменение</td></tr>
        <tr><td></td><td>Выручка</td><td>410,6</td><td>366,1</td><td>12%</td><td>1&nbsp;169,6</td><td>1 005,1</td><td>16%</td></tr>
        <tr><td></td><td>Операционная прибыль</td><td>61,4</td><td>53,0</td><td>16%</td><td>196,3</td><td>113,7</td><td>73%</td></tr>
        <tr><td rowspan="2">Результаты Группы Яндекса</td><td>Скорр. показатель EBITDA</td><td>87,8</td><td>78,1</td><td>12%</td><td>250,0</td><td>193,0</td><td>30%</td></tr>
        <tr><td>Рентабельность скорр. показателя EBITDA</td><td>21,4%</td><td>21,3%</td><td>0,1 п. п.</td><td>21,4%</td><td>19,2%</td><td>2,2 п. п.</td></tr>
        <tr><td></td><td>Чистая прибыль</td><td>42,5</td><td>34,6</td><td>23%</td><td>135,9</td><td>40,1</td><td>239%</td></tr>
        <tr><td></td><td>Скорректированная чистая прибыль</td><td>45,9</td><td>44,7</td><td>2%</td><td>128,1</td><td>87,9</td><td>46%</td></tr>
        <tr><td></td><td>Выручка</td><td>144,7</td><td>138,5</td><td>4%</td><td>404,7</td><td>388,3</td><td>4%</td></tr>
        </tbody></table>
    """.trimIndent()
    private val release = """
        <h1>Яндекс объявляет финансовые результаты за III квартал 2026 года</h1>
        $summary
        <p>Остаток денежных средств, их эквивалентов и краткосрочных депозитов на 30 сентября 2026 года составил 318,2 млрд рублей, а соотношение скорректированного чистого долга по состоянию на 30 сентября 2026 года к скорректированному показателю EBITDA, рассчитанному накопленным итогом за последние четыре квартала, составило 0,005.</p>
        <table>
        <tr><td>В млрд руб.</td><td>По состоянию на</td></tr>
        <tr><td></td><td>30 сентября 2026 г.</td></tr>
        <tr><td>Общий долг (Долговые обязательства долгосрочные и краткосрочные)</td><td>296,4</td></tr>
        <tr><td>Обязательства по аренде автомобилей с правом выкупа и обязательства по аренде складских помещений со сроком аренды более 11 лет</td><td>23,4</td></tr>
        <tr><td>Денежные средства и их эквиваленты и краткосрочные депозиты</td><td>(318,2)</td></tr>
        <tr><td>Скорректированный чистый долг</td><td>1,6</td></tr>
        </table>
    """.trimIndent()

    @Test
    fun `first quarter uses standalone group income and has no separate cumulative column`() {
        val first = release.replace(summary, """
            <table>
            <tr><td>В млрд руб.</td><td colspan="3">Три месяца, закончившиеся 31 марта</td></tr>
            <tr><td></td><td>2026</td><td>2025</td><td>Изменение</td></tr>
            <tr><td>Выручка</td><td>372,7</td><td>306,5</td><td>22%</td></tr>
            <tr><td>Операционная прибыль</td><td>46,0</td><td>19,5</td><td>135%</td></tr>
            <tr><td>Скорректированный показатель EBITDA</td><td>73,3</td><td>48,9</td><td>50%</td></tr>
            <tr><td>Чистая прибыль/(убыток)</td><td>28,9</td><td>(10,8)</td><td>н/прим</td></tr>
            <tr><td>Скорректированная чистая прибыль</td><td>34,7</td><td>12,8</td><td>171%</td></tr>
            </table>
            <table><tr><td>Три месяца, закончившиеся 31 марта</td></tr>
            <tr><td>Выручка</td><td>372,7</td><td>306,5</td></tr>
            <tr><td>Чистая прибыль/(убыток)</td><td>28,9</td><td>(10,8)</td></tr></table>
        """).replace("III квартал", "I квартал").replace("30 сентября", "31 марта")
            .replace(" с правом выкупа", "").replace("0,005.", "0,1.")
        server.expect(requestTo("https://ir.yandex.ru/financial-releases?year=2026&report=q1")).andRespond(withSuccess().body(first))
        val data = checkNotNull(client.yandexFigures(YandexRelease.Q1))
        data.quarter.profit shouldBe Money.of("28900000000", CurrencyCode.RUB)
        data.priorQuarter?.profit shouldBe Money.of("-10800000000", CurrencyCode.RUB)
        data.priorCumulative shouldBe null
        data.cumulative shouldBe null
        server.verify()
    }

    @Test
    fun `group figures separate quarterly and cumulative billions from segments and adjusted profit`() {
        server.expect(requestTo("https://ir.yandex.ru/financial-releases?year=2026&report=q3")).andRespond(withSuccess().body(release))
        val data = checkNotNull(client.yandexFigures(third))
        data.quarter.revenue shouldBe Money.of("410600000000", CurrencyCode.RUB)
        data.quarter.profit shouldBe Money.of("42500000000", CurrencyCode.RUB)
        data.quarter.adjustedEbitda shouldBe Money.of("87800000000", CurrencyCode.RUB)
        data.cumulative?.revenue shouldBe Money.of("1169600000000", CurrencyCode.RUB)
        data.cumulative?.profit shouldBe Money.of("135900000000", CurrencyCode.RUB)
        data.priorQuarter?.revenue shouldBe Money.of("366100000000", CurrencyCode.RUB)
        data.priorQuarter?.profit shouldBe Money.of("34600000000", CurrencyCode.RUB)
        data.priorCumulative?.revenue shouldBe Money.of("1005100000000", CurrencyCode.RUB)
        data.priorCumulative?.adjustedEbitda shouldBe Money.of("193000000000", CurrencyCode.RUB)
        data.adjustedNetDebt shouldBe Money.of("1600000000", CurrencyCode.RUB)
        data.adjustedLeverage shouldBe "0.005".toBigDecimal()
        server.verify()
    }

    @Test
    fun `missing prior profit suppresses only that period comparison and never substitutes zero`() {
        server.expect(requestTo(third.url)).andRespond(withSuccess().body(release.replace("34,6", "н/д")))
        val data = checkNotNull(client.yandexFigures(third))
        data.quarter.profit shouldBe Money.of("42500000000", CurrencyCode.RUB)
        data.priorQuarter shouldBe null
        data.priorCumulative?.profit shouldBe Money.of("40100000000", CurrencyCode.RUB)
        server.verify()
    }

    @Test
    fun `reject wrong year scope unit period duplicated figures or unreconciled adjusted debt`() {
        val invalid = listOf(
            release.replace("III квартал", "II квартал"), release.replace("2025", "2026"),
            release.replace("Девять месяцев", "Шесть месяцев"), release.replace("В млрд", "В млн"),
            release.replace("Результаты Группы Яндекса", "Поисковые сервисы и ИИ"), release + summary,
            release.replace("42,5", "42,5%"), release.replace("1&nbsp;169,6", "11 69,6"),
            release.replace("30 сентября 2026 г.", "30 июня 2026 г."), release.replace("(318,2)", "(300,2)"),
            release.replace("0,005.", "0,005%."), release.replace("четыре квартала", "три квартала"),
            release.replace("Чистая прибыль", "Скорректированная чистая прибыль"),
            release.replace("colspan=\"3\"", "colspan=\"2\""),
        )
        invalid.forEach { server.expect(requestTo(third.url)).andRespond(withSuccess().body(it)) }
        invalid.forEach { client.yandexFigures(third) shouldBe null }
        server.verify()
    }
}
