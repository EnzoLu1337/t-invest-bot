package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

internal enum class PublicationKind { RESTRICTION, RISK_PARAMETERS, INDEX_LAUNCH, TRADING_START }

internal data class PublicationEvent(
    val kind: PublicationKind,
    val starts: LocalDate,
    val code: String? = null,
    val decisionDate: LocalDate? = null,
    val limitPercent: BigDecimal? = null,
)

/** Only affirmative MOEX templates with an explicit effective date in the verified excerpt. */
internal object PublicationEvents {
    private const val NUMERIC = """\d{2}\.\d{2}\.\d{4}"""
    private const val LONG = """\d{1,2} [а-яё]+ \d{4}"""
    private val date = Regex("""\b(?:$NUMERIC|$LONG)\b""")
    private val numeric = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
    private val long = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
        .withResolverStyle(ResolverStyle.STRICT)
    private val restriction = Regex(
        """^Для ценной бумаги ([A-Z0-9][A-Z0-9._-]{2,63}) [^:;!?]{1,100} с торгового дня ($NUMERIC) """ +
            """в ходе Основной торговой сессии применяется следующее ограничение:"""
    )
    private val limit = Regex("""^ \+([0-9]{1,3}(?:,[0-9]{1,4})?) ?% от расч[её]тной цены\.(?: |$)""")
    private val tradingStart = Regex(
        """(?U)^В соответствии с Правилами листинга ПАО Московская Биржа Председателем Правления """ +
            """($NUMERIC) приняты следующие решения: 1 ?\. Определить: ($NUMERIC) как дату начала торгов """ +
            """в процессе обращения следующих ценных бумаг\b"""
    )
    private val risk = Regex("""(?U)^С ($NUMERIC) решением НКО НКЦ \(АО\) устанавливаются следующие риск-параметры\b""")
    private val index = Regex("""(?U)^($LONG) года Московская биржа начинает расч[её]т и публикацию новой группы индексов\b""")

    fun from(quote: String): PublicationEvent? {
        val dates = date.findAll(quote).count()
        return try {
            if (dates == 2) {
                val match = tradingStart.find(quote) ?: return null
                val decision = LocalDate.parse(match.groupValues[1], numeric)
                val start = LocalDate.parse(match.groupValues[2], numeric)
                if (start < decision) return null
                return PublicationEvent(PublicationKind.TRADING_START, start, decisionDate = decision)
            }
            if (dates != 1) return null
            restriction.find(quote)?.let {
                val tail = quote.substring(it.range.last + 1)
                val percent = limit.find(tail)?.groupValues?.get(1)?.replace(',', '.')?.toBigDecimal()
                    ?.takeIf { value -> value.signum() > 0 && quote.count { c -> c == '%' } == 1 }
                return PublicationEvent(PublicationKind.RESTRICTION, LocalDate.parse(it.groupValues[2], numeric),
                    code = it.groupValues[1], limitPercent = percent)
            }
            risk.find(quote)?.let {
                return PublicationEvent(PublicationKind.RISK_PARAMETERS, LocalDate.parse(it.groupValues[1], numeric))
            }
            index.find(quote)?.let {
                PublicationEvent(PublicationKind.INDEX_LAUNCH, LocalDate.parse(it.groupValues[1], long))
            }
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
