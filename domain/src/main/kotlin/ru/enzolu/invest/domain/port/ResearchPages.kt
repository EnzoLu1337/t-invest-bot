package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

enum class CalendarSource(val channel: String, val query: String) {
    ROSSTAT("rosstat_official", "ИПЦ"),
    MINFIN("minfin", "ОФЗ"),
}

data class CalendarPost(val id: Long, val publishedAt: Instant, val text: String)

enum class RateSource(val url: String) {
    CBR("https://www.cbr.ru/currency_base/daily/"),
    FINMARKET("https://www.finmarket.ru/currency/rates/"),
}

data class FetchedPage(val url: String, val text: String, val fetchedAt: Instant)
data class RateRow(val code: String, val raw: String, val quote: String)
data class RateTable(val page: FetchedPage, val date: LocalDate, val rows: List<RateRow>)

enum class DividendIssuer(val ticker: String, val isin: String, val url: String) {
    X5("X5", "RU000A108X38", "https://www.x5.ru/ru/investors/dividends/"),
    PHOR("PHOR", "RU000A0JRKT8", "https://www.phosagro.ru/investors/dividends/"),
    LKOH("LKOH", "RU0009024277", "https://lukoil.ru/InvestorAndShareholderCenter/Securities/Dividends"),
}

enum class ReportIssuer(val issuer: DividendIssuer, val url: String) {
    X5(DividendIssuer.X5, "https://www.x5.ru/ru/investors/financial-statements/"),
    PHOR(DividendIssuer.PHOR, "https://www.phosagro.ru/investors/reports_and_results/"),
}

const val PHOR_REPORTS = "https://www.phosagro.ru/investors/reports/year/"

data class AnnualReport(val year: Int) {
    init { require(year in 2025..2099) }
    val years get() = year - 2..year
    val url get() = "https://ar$year.phosagro.ru/perfomance-review/financial-performance/"
}

/** Unadjusted annual amounts in the reporting currency and the issuer's year-end leverage multiple. */
data class AnnualFigures(
    val year: Int,
    val revenue: Money,
    val profit: Money,
    val ebitda: Money,
    val netDebt: Money,
    val netDebtToEbitda: BigDecimal,
)

const val YANDEX_RELEASES = "https://ir.yandex.ru/financial-releases"

data class YandexRelease(val year: Int, val quarter: Int) {
    init { require(year in 2025..2099 && quarter in 1..4) }
    val date = java.time.YearMonth.of(year, quarter * 3).atEndOfMonth()
    val numeral get() = listOf("I", "II", "III", "IV")[quarter - 1]
    val code get() = "${year}Q$quarter"
    val url get() = "$YANDEX_RELEASES?year=$year&report=q$quarter"

    companion object {
        fun parse(code: String): YandexRelease? {
            if (!Regex("20[0-9]{2}Q[1-4]").matches(code)) return null
            val year = code.take(4).toInt()
            if (year < 2025) return null
            return YandexRelease(year, code.last().digitToInt())
        }
    }
}

data class GroupResults(val revenue: Money, val profit: Money, val adjustedEbitda: Money)

data class YandexFigures(
    val quarter: GroupResults,
    val cumulative: GroupResults?,
    val adjustedNetDebt: Money,
    val adjustedLeverage: BigDecimal,
    val priorQuarter: GroupResults? = null,
    val priorCumulative: GroupResults? = null,
    val roundedDebt: Boolean = false,
)

const val MAGNIT_FIGURES = "https://www.magnit.com/ru/shareholders-and-investors/key-figures/"

data class MagnitYear(
    val year: Int,
    val revenue: Money,
    val ebitdaMargin: Ratio,
    val netMargin: Ratio,
    val capex: Money,
    val leverage: BigDecimal,
)

const val POLYUS_FIGURES = "https://www.polyus.com/ru/investors/"
const val NORNICKEL_2025 = "https://ar2025.nornickel.ru/business-overview/financial-overview/"
const val RUSHYDRO_2025 = "https://ar2025.rushydro.ru/results/economics-and-finance.html"

data class PolyusYear(val year: Int, val revenue: Money, val goldThousandOunces: Int, val tccPerOunce: Money)

data class RusHydroYear(
    val year: Int,
    val ebitda: Money,
    val ebitdaMargin: Ratio,
    val profit: Money,
    val netMargin: Ratio,
)

enum class StatementKind { IFRS, RAS, CONSOLIDATED }

/** Cumulative financial statement listed by its issuer. No inference about the broker's reporting standard. */
data class ListedStatement(val year: Int, val months: Int, val date: LocalDate, val kind: StatementKind) {
    init { require(months in setOf(3, 6, 9, 12)) }
}

enum class MarketSeries { IMOEX, RGBI, USD, EUR, CNY, KEY_RATE }

private val requestDate = DateTimeFormatter.ofPattern("dd/MM/uuuu")

data class MarketWindow(val series: MarketSeries, val from: LocalDate, val till: LocalDate) {
    init { require(from < till) }

    val url: String get() = when (series) {
        MarketSeries.KEY_RATE -> KEY_TABLE
        MarketSeries.USD -> "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=${requestDate.format(from)}" +
            "&date_req2=${requestDate.format(till)}&VAL_NM_RQ=R01235"
        MarketSeries.CNY -> "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=${requestDate.format(from)}" +
            "&date_req2=${requestDate.format(till)}&VAL_NM_RQ=R01375"
        MarketSeries.EUR -> "https://www.cbr.ru/scripts/XML_dynamic.asp?date_req1=${requestDate.format(from)}" +
            "&date_req2=${requestDate.format(till)}&VAL_NM_RQ=R01239"
        MarketSeries.IMOEX, MarketSeries.RGBI ->
            "https://iss.moex.com/iss/history/engines/stock/markets/index/boards/SNDX/securities/${series.name}.json" +
                "?iss.meta=off&iss.only=history&history.columns=SECID,BOARDID,TRADEDATE,CLOSE&from=$from&till=$till"
    }
}

data class MarketValues(val previous: BigDecimal, val current: BigDecimal)

/** Only public pages with fixed hosts. No user-provided URLs or portfolio arguments. */
const val INTERFAX_BUSINESS = "https://www.interfax.ru/business/"

data class InterfaxArticle(val headline: Headline, val page: FetchedPage)

interface ResearchPages {
    fun interfaxIndex(): List<Headline> = emptyList()
    fun interfaxArticle(id: Int): InterfaxArticle? = null

    /** Unique record dates and RUB amounts per ordinary share. Missing rows carry no evidence. */
    fun issuerDividends(issuer: DividendIssuer): Map<LocalDate, Money> = emptyMap()

    fun polyusFigures(): List<PolyusYear> = emptyList()
    fun nornickelFigures(): List<AnnualFigures> = emptyList()
    fun rusHydroFigures(): List<RusHydroYear> = emptyList()

    fun magnitFigures(): List<MagnitYear> = emptyList()

    /** Newest first. Only published quarters of the requested or current index year. */
    fun yandexReleases(year: Int? = null): List<YandexRelease> = emptyList()

    fun yandexFigures(release: YandexRelease): YandexFigures? = null

    fun latestAnnualReport(): AnnualReport? = null

    fun annualFigures(report: AnnualReport): List<AnnualFigures> = emptyList()

    fun statements(issuer: ReportIssuer): List<ListedStatement> = emptyList()

    /** Return both exact, adjacent observations in the requested series or no evidence. */
    fun observations(window: MarketWindow): MarketValues? = null
    /** Decision sentence, optionally followed by a newline and the local-only meeting notice. */
    fun keyDecision(): FetchedPage? = null
    fun keyTable(): FetchedPage? = null
    fun calendarPosts(source: CalendarSource): List<CalendarPost> = emptyList()
    fun rates(source: RateSource): RateTable?
    fun mirror(item: Headline): FetchedPage?
}

const val KEY_DECISION = "https://www.cbr.ru/press/keypr/"
const val KEY_TABLE = "https://www.cbr.ru/hd_base/KeyRate/"

data class RateExtraction(val quote: String, val date: String, val rate: String)

interface KeyRateSearch {
    fun findTable(): Boolean
    fun extract(text: String): RateExtraction?
}
