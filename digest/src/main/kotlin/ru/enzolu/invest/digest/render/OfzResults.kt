package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.time.moscowDate

/** The channel dates the publication. Maturity dates do not date the auction. */
internal object OfzResults {
    private const val PREFIX = "Минфин России на аукционе разместил "
    private val headline = Regex(
        PREFIX + """(выпуск|два выпуска) ОФЗ на общую сумму (около )?(\d{1,4}(?:,\d{1,3})?) (млрд|трлн) рублей по номиналу """
    )
    private val placement = Regex(
        """На аукционе по размещению ОФЗ-(ПК|ПД) выпуска № (\d{5})RMFS с датой погашения (\d{1,2} [а-я]+ \d{4}) года """ +
            """было продано бумаг на общую сумму (\d{1,4},\d{3}) млрд рублей\. Выручка от аукциона [–\u2014-] """ +
            """\d{1,4},\d{3} млрд рублей\. Средневзвешенная цена составила (\d{1,3},\d{4})% от номинала""" +
            """(?:, что соответствует доходности (\d{1,3},\d{2})% годовых)?\. """
    )
    private const val MILLIONS = """\d{1,3}(?: \d{3}){0,2},\d{3}"""
    private val additional = Regex(
        """Минфин России информирует о результатах проведения (\d{1,2} [а-я]+ \d{4}) г\. """ +
            """дополнительного размещения после аукциона \(ДРПА\):? (?:ОФЗ-ПД выпуска № (26\d{3})RMFS: )?""" +
            """[–-] объем предложения – ($MILLIONS) млн рублей; [–-] размещенный объем выпуска – ($MILLIONS) млн рублей; """ +
            """[–-] выручка от размещения – $MILLIONS млн рублей; [–-] цена размещения – (\d{1,3},\d{4})%; """ +
            """[–-] доходность по цене размещения – (\d{1,3},\d{2})%\. """
    )
    private val unsuccessful = Regex(
        """Аукцион по размещению облигаций федерального займа с индексируемым номиналом выпуска № (52\d{3})RMFS """ +
            """(\d{1,2} [а-я]+ \d{4}) года признан несостоявшимся в связи с отсутствием заявок по приемлемым уровням цен\."""
    )

    fun render(posts: List<CalendarPost>, today: LocalDate): String? {
        val recent = posts.filter {
            it.publishedAt.moscowDate() in today.minusDays(14)..today && it.text.startsWith(PREFIX)
        }
        val published = recent.maxOfOrNull { it.publishedAt.moscowDate() } ?: return null
        val post = recent.singleOrNull { it.publishedAt.moscowDate() == published } ?: return null
        val text = post.text.removeSuffix(" #ОФЗ")
        if (text == post.text) return null
        val title = headline.matchAt(text, 0) ?: return null
        val (issues, approximate, amount, unit) = title.destructured
        val count = if (issues == "выпуск") 1 else 2
        val ids = mutableSetOf<String>()
        val lines = mutableListOf<String>()
        var offset = title.value.length
        var total = BigDecimal.ZERO
        val terms = mutableMapOf<String, Pair<String, String>>()
        repeat(count) {
            val row = placement.matchAt(text, offset) ?: return null
            val (type, id, maturity, volume, price, yield) = row.destructured
            if (!ids.add(id) || (parseCalendarDate(maturity) ?: return null) <= published) return null
            if (type == "ПК" && (!id.startsWith("29") || yield.isNotEmpty())) return null
            if (type == "ПД" && (!id.startsWith("26") || yield.isEmpty())) return null
            if (volume.decimal().signum() <= 0 || price.decimal().signum() <= 0) return null
            total += volume.decimal()
            if (type == "ПД") terms[id] = price to yield
            lines += "ОФЗ-$type $id · $volume млрд ₽ по номиналу · цена $price%" +
                if (yield.isEmpty()) "" else " · доходность $yield%"
            offset += row.value.length
        }
        val extra = additional.matchAt(text, offset)
        var extraId = ""
        if (extra != null) {
            val (day, id, offered, placed, price, yield) = extra.destructured
            if (parseCalendarDate(day) != published || terms.size != count) return null
            val matches = terms.filterValues { it == (price to yield) }
            if (matches.isEmpty() || (id.isNotEmpty() && id !in matches)) return null
            if (placed.decimal().signum() <= 0 || placed.decimal() > offered.decimal()) return null
            total += placed.decimal().movePointLeft(3)
            extraId = id
            val label = if (id.isEmpty()) "" else " ОФЗ-ПД $id"
            lines += "Допразмещение$label · $placed млн ₽"
            offset += extra.value.length
        }
        val expected = amount.decimal()
        val actual = if (unit == "трлн") total.movePointLeft(3) else total
        val comparable = if (approximate.isEmpty()) actual else actual.setScale(expected.scale(), RoundingMode.HALF_UP)
        if (expected.signum() <= 0 || comparable.compareTo(expected) != 0) return null
        val references = if (count == 1 && extra == null) "аукциона можно ознакомиться по ссылке" else "аукционов можно ознакомиться по ссылкам"
        // Minfin can list the additional placement first, reversing the body order.
        val links = ids.map {
            "ОФЗ выпуска № ${it}RMFS" + if (it == extraId) " Дополнительное размещение" else ""
        }
        val suffix = if (extra != null && extraId.isEmpty()) " Дополнительное размещение" else ""
        val footer = listOf(links, links.reversed()).map {
            "Подробнее с результатами $references: " + it.joinToString(" ") + suffix
        }.firstOrNull { text.startsWith(it, offset) } ?: return null
        val tail = text.substring(offset + footer.length)
        if (tail.isNotEmpty()) {
            val (id, day) = unsuccessful.matchEntire(tail.trimStart())?.destructured ?: return null
            if (parseCalendarDate(day) != published) return null
            lines += "ОФЗ-ИН $id · аукцион не состоялся"
        }
        val source = """<a href="https://t.me/minfin/${post.id}">Минфин</a>"""
        return "Итоги размещения ОФЗ · публикация ${RuFormat.date(published)} · $source\n" + lines.joinToString("\n")
    }

    private fun String.decimal() = replace(" ", "").replace(',', '.').toBigDecimal()
}
