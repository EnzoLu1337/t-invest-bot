package ru.enzolu.invest.digest.render

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages

class KeyRateCalendarTest {
    private val lead = "Совет директоров Банка России 18 декабря 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых."
    private val notice = "Следующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос об уровне ключевой ставки, запланировано на 12 февраля 2027 года. Время публикации пресс-релиза о решении Совета директоров Банка России и среднесрочного прогноза – 13:30 по московскому времени."

    private fun report(at: String, announcement: String = notice, decision: String = lead): String {
        val instant = Instant.parse(at)
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun keyDecision() = FetchedPage(KEY_DECISION, "$decision\n$announcement", instant)
        }
        return KeyRateReport(pages, Clock.fixed(instant, ZoneOffset.UTC)).render(ResearchBudget())
    }

    @Test
    fun `calendar switches at Moscow midnight and at announced publication time without inventing a decision`() {
        val future = report("2027-02-11T20:59:59Z")
        future shouldContain "Следующее заседание ЦБ · 12.02.2027"
        future shouldContain "публикация решения в 13:30 МСК"
        future shouldNotContain "запланировано на"
        report("2027-02-11T21:00:00Z") shouldContain "Сегодня заседание ЦБ"
        report("2027-02-12T10:29:59Z") shouldContain "ожидается в 13:30 МСК"
        val late = report("2027-02-12T10:30:00Z")
        late shouldContain "Решение за сегодня пока не подтверждено"
        late shouldNotContain "Решение от 12.02.2027"
        report("2027-02-12T21:00:00Z") shouldNotContain "заседание ЦБ"
    }

    @Test
    fun `ignore invalid or ambiguous calendar data without losing a valid decision`() {
        for (bad in listOf(notice.replace("12 февраля", "29 февраля"), notice.replace("13:30", "24:00"),
            notice.replace("12 февраля 2027", "18 декабря 2026"), "$notice\n$notice", "Прогноз $notice")) {
            val result = report("2026-12-19T13:00:00Z", bad)
            result shouldContain "Решение от 18.12.2026"
            result shouldNotContain "заседание ЦБ"
        }
        report("2026-12-19T13:00:00Z", decision = "unverified") shouldNotContain "заседание ЦБ"
        report("2026-12-19T13:00:00Z", notice.replace(" и среднесрочного прогноза", ""))
            .shouldContain("Следующее заседание ЦБ · 12.02.2027")
    }
}
