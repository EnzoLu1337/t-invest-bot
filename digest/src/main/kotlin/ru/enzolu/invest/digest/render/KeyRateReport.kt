package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import ru.enzolu.invest.digest.analysis.ClaimAge
import ru.enzolu.invest.digest.analysis.ClaimInput
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.KeyRateSearch
import ru.enzolu.invest.domain.port.RateExtraction
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

internal class KeyRateReport(private val pages: ResearchPages, private val clock: Clock) {
    private val date = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
        .withResolverStyle(ResolverStyle.STRICT)
    private val short = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
    private val decision = Regex(
        """Совет директоров Банка России (\d{1,2} [а-я]+ \d{4}) года принял решение """ +
            """(сохранить|повысить|снизить) ключевую ставку (?:на \d+ б\. ?п\. )?(?:на уровне|до) (\d{1,2},\d{2})% годовых\."""
    )
    private val row = Regex("""(\d{2}\.\d{2}\.\d{4}) (\d{1,2},\d{2})""")

    private fun validRate(raw: String): Boolean {
        val value = raw.replace(',', '.').toBigDecimalOrNull() ?: return false
        return value > BigDecimal.ZERO && value <= BigDecimal("30")
    }

    data class TableRow(val day: LocalDate, val raw: String)

    private val meeting = Regex(
        """Следующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос """ +
            """об уровне ключевой ставки, запланировано на (\d{1,2} [а-я]+ \d{4}) года\. """ +
            """Время публикации пресс-релиза о решении Совета директоров Банка России""" +
            """(?: и среднесрочного прогноза)? [–-] (\d{2}:\d{2}) по московскому времени\."""
    )

    data class Meeting(val day: LocalDate, val publication: LocalTime)

    data class Decision(
        val page: FetchedPage, val day: LocalDate, val action: String, val rate: String, val next: Meeting?,
    ) {
        fun calendar(at: Instant, includeDecision: Boolean = true): String? {
            val now = at.atZone(MOSCOW)
            val today = now.toLocalDate()
            if (day > today) return null
            val lines = mutableListOf<String>()
            if (includeDecision && day == today) lines += "Сегодня ЦБ опубликовал решение · $action ключевую ставку · $rate%"
            if (next != null && next.day >= today) {
                val time = next.publication
                lines += when {
                    next.day > today -> "Следующее заседание ЦБ · ${RuFormat.date(next.day)} · публикация решения в $time МСК"
                    now.toLocalTime() < time -> "Сегодня заседание ЦБ · решение ожидается в $time МСК"
                    else -> "Сегодня заседание ЦБ · публикация по плану в $time МСК. Решение за сегодня пока не подтверждено."
                }
            }
            return lines.joinToString("\n").ifBlank { null }
        }
    }

    private fun nextMeeting(notice: String, decided: LocalDate): Meeting? {
        val (rawDay, rawTime) = meeting.matchEntire(notice)?.destructured ?: return null
        val day = runCatching { LocalDate.parse(rawDay, date) }.getOrNull() ?: return null
        val time = runCatching { LocalTime.parse(rawTime) }.getOrNull() ?: return null
        return Meeting(day, time).takeIf { day > decided }
    }

    fun readDecision(query: ResearchBudget.Query): Decision? =
        parseDecision(runCatching { query.page(pages::keyDecision) }.getOrNull())

    fun parseDecision(page: FetchedPage?): Decision? {
        if (page == null || page.url != KEY_DECISION || page.fetchedAt > clock.instant()) return null
        // Only the validated decision sentence may enter the optional model request.
        val sentence = page.text.substringBefore('\n')
        val (rawDate, action, rate) = decision.matchEntire(sentence)?.destructured ?: return null
        val day = runCatching { LocalDate.parse(rawDate, date) }.getOrNull() ?: return null
        if (day > page.fetchedAt.moscowDate() || !validRate(rate)) return null
        val next = nextMeeting(page.text.substringAfter('\n', ""), day)
        return Decision(page.copy(text = sentence), day, action, rate, next)
    }

    fun readTable(query: ResearchBudget.Query): TableRow? {
        val table = runCatching { query.page(pages::keyTable) }.getOrNull()?.takeIf { it.url == KEY_TABLE } ?: return null
        val match = row.matchEntire(table.text) ?: return null
        val day = runCatching { LocalDate.parse(match.groupValues[1], short) }.getOrNull() ?: return null
        if (day > table.fetchedAt.moscowDate() || table.fetchedAt > clock.instant() || !validRate(match.groupValues[2])) return null
        return TableRow(day, match.groupValues[2])
    }

    fun render(budget: ResearchBudget, search: KeyRateSearch? = null): String = buildString {
        val query = budget.query()
        if (query == null) {
            append("Лимит проверок ставки исчерпан.")
            return@buildString
        }
        append("<b>Ключевая ставка Банка России</b>")
        val found = search != null && runCatching { query.search(search::findTable) }.getOrNull() == true
        val row = readTable(query)
        if (row != null) {
            append("\n<a href=\"$KEY_TABLE\">Таблица ЦБ</a> · ${RuFormat.date(row.day)} · ${row.raw}% годовых")
            append(if (found) "\nПоиск нашёл официальную таблицу." else "\nПрямая проверка по адресу ЦБ.")
            if (row.day < clock.instant().moscowDate().minusDays(2)) append(" · Архив")
        } else append("\nНе удалось проверить строку таблицы ЦБ.")
        val official = readDecision(query)
        append("\n\n<a href=\"$KEY_DECISION\">Пресс-релиз ЦБ</a>")
        if (official == null) {
            append("\nНе удалось установить дату и ставку по тексту решения.")
            return@buildString
        }
        val (release, whenDecided, _, rate) = official
        append("\n«${escapeHtml(release.text)}»")
        official.calendar(clock.instant(), includeDecision = false)?.let { append("\n$it") }
        val result = if (search == null) {
            RateExtraction(release.text, whenDecided.toString(), rate)
        } else runCatching { query.extract { search.extract(release.text) } }.getOrNull()
        if (result == null || result.date != whenDecided.toString() || result.quote != release.text || !validRate(result.rate)) {
            append("\nИзвлечение не подтверждено. Проверьте цитату.")
            return@buildString
        }
        if (result.rate != rate) {
            append("\n<b>Расхождение</b> · Цитата содержит ${rate}%, ИИ извлёк ${result.rate}%.")
            append("\nДанные требуют ручной проверки.")
            return@buildString
        }
        val input = ClaimInput(KEY_DECISION, result.quote, "CBR:decision:$whenDecided", result.rate, "%",
            whenDecided, topic = "KEY_RATE")
        val claim = ClaimVerifier.verify(listOf(input), listOf(release), clock.instant()).single()
        if (claim.verification != Verification.CONFIRMED) {
            append("\nИзвлечение не подтверждено.")
            return@buildString
        }
        append("\nРешение от ${RuFormat.date(whenDecided)} · ${result.rate}% годовых")
        if (claim.freshness == ClaimAge.BACKGROUND) append(" · Архив")
        if (search != null) append("\nДату и ставку извлёк ИИ, бот сверил их с цитатой.")
        append("\nДата решения может отличаться от даты вступления в силу.")
    }
}
