package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import ru.enzolu.invest.digest.analysis.ClaimAge
import ru.enzolu.invest.digest.analysis.ClaimInput
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.KeyRateSearch
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.moscowDate

internal class KeyRateReport(private val pages: ResearchPages, private val search: KeyRateSearch, private val clock: Clock) {
    private val date = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
        .withResolverStyle(ResolverStyle.STRICT)
    private val short = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
    private val decision = Regex(
        """Совет директоров Банка России (\d{1,2} [а-я]+ \d{4}) года принял решение """ +
            """(?:сохранить|повысить|снизить) ключевую ставку (?:на \d+ б\. ?п\. )?(?:на уровне|до) (\d{1,2},\d{2})% годовых\."""
    )
    private val row = Regex("""(\d{2}\.\d{2}\.\d{4}) (\d{1,2},\d{2})""")

    fun render(): String = buildString {
        append("<b>Ключевая ставка Банка России</b>")
        val found = runCatching { search.findTable() }.getOrDefault(false)
        val table = runCatching { pages.keyTable() }.getOrNull()?.takeIf { it.url == KEY_TABLE }
        val match = table?.let { row.matchEntire(it.text) }
        val day = match?.let { runCatching { LocalDate.parse(it.groupValues[1], short) }.getOrNull() }
        if (table != null && match != null && day != null && day <= table.fetchedAt.moscowDate() &&
            table.fetchedAt <= clock.instant()) {
            append("\n<a href=\"$KEY_TABLE\">Таблица ЦБ</a> · ${RuFormat.date(day)} · ${match.groupValues[2]}% годовых")
            append(if (found) "\nПоиск нашёл официальную таблицу." else "\nПрямая проверка по адресу ЦБ.")
            if (day < clock.instant().moscowDate().minusDays(2)) append(" · Архив")
        } else append("\nНе удалось проверить строку таблицы ЦБ.")
        val release = runCatching { pages.keyDecision() }.getOrNull()?.takeIf { it.url == KEY_DECISION }
        append("\n\n<a href=\"$KEY_DECISION\">Пресс-релиз ЦБ</a>")
        val sentence = release?.let { decision.matchEntire(it.text) }
        val whenDecided = sentence?.let { runCatching { LocalDate.parse(it.groupValues[1], date) }.getOrNull() }
        if (sentence == null || whenDecided == null || whenDecided > release.fetchedAt.moscowDate() ||
            release.fetchedAt > clock.instant()) {
            append("\nНе удалось установить дату и ставку по тексту решения.")
            return@buildString
        }
        append("\n«${escapeHtml(release.text)}»")
        val result = runCatching { search.extract(release.text) }.getOrNull()
        if (result == null || result.date != whenDecided.toString() || result.quote != release.text) {
            append("\nИзвлечение не подтверждено. Проверьте цитату.")
            return@buildString
        }
        val extractedRate = result.rate.replace(',', '.').toBigDecimalOrNull()
        if (extractedRate == null || extractedRate <= BigDecimal.ZERO || extractedRate > BigDecimal("30")) {
            append("\nИзвлечение не подтверждено. Проверьте цитату.")
            return@buildString
        }
        if (result.rate != sentence.groupValues[2]) {
            append("\n<b>Расхождение</b> · Цитата содержит ${sentence.groupValues[2]}%, ИИ извлёк ${result.rate}%.")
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
        append("\nДату и ставку извлёк ИИ, бот сверил их с цитатой.")
        append("\nДата решения может отличаться от даты вступления в силу.")
    }
}
