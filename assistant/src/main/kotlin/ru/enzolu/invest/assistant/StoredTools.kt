package ru.enzolu.invest.assistant

import java.time.Clock
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** Only read capabilities are injected. Never resolve a ticker by asking the broker. */
class StoredTools(
    private val clock: Clock,
    private val stored: () -> List<AccountSync>,
    private val analyze: (AccountSync) -> AccountAnalysis,
    private val portfolio: (List<AccountSync>) -> String,
    private val market: () -> String,
    private val calendar: (() -> CalendarView)?,
    private val watched: () -> List<Watched>,
    private val last: LastIssue,
    private val history: RecommendationHistory,
    private val research: (String?) -> String,
    private val candidates: () -> List<String> = { emptyList() },
) {
    private val time = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    private fun missing(text: String) = Finding(text, setOf(Signal.MISSING))
    private fun dated(text: String) = Finding(text, setOf(Signal.DATED))

    fun read(query: Query): Finding = when (query.topic) {
        Topic.PORTFOLIO -> dated("Сохранённые снимки\n" + portfolio(stored()))
        Topic.MARKET -> dated(market())
        Topic.DIGEST -> last.firstPart()?.let {
            dated(it.html + if (it.more) "\nПоказана первая часть официальной сводки." else "")
        } ?: missing("Нет доставленной официальной сводки.")
        Topic.EVENTS -> events(query.days)
        Topic.RECOMMENDATIONS -> recommendations(query.days)
        Topic.CANDIDATES -> candidateChanges()
        Topic.WATCHLIST -> {
            val entries = watched()
            if (entries.isEmpty()) missing("Список наблюдения пуст.")
            else dated("<b>Список наблюдения</b>\n" + entries.joinToString("\n") { escapeHtml("${it.ticker} ${it.board}") })
        }
        Topic.RESEARCH -> dated(research(query.instrument?.substringBefore(' ')))
        Topic.POSITION, Topic.QUOTE, Topic.BOND, Topic.THESIS -> instrument(query)
    }

    private fun instrument(query: Query): Finding {
        val symbol = requireNotNull(query.instrument)
        val code = symbol.substringBefore(' ')
        val board = symbol.substringAfter(' ', "")
        val snapshots = stored()
        val matches = snapshots.flatMap { sync ->
            sync.snapshot.positions.mapNotNull { p ->
                val item = sync.instruments[p.instrumentUid] ?: return@mapNotNull null
                if (!item.ticker.equals(code, true) || (board.isNotEmpty() && !item.classCode.equals(board, true))) null
                else Triple(sync, item, p)
            }
        }
        if (matches.isEmpty()) return missing("${escapeHtml(symbol)} · инструмент не найден в сохранённых позициях.")
        val item = matches.first().second
        if (matches.any { it.second.uid != item.uid }) {
            val boards = matches.map { escapeHtml(it.second.classCode) }.distinct().joinToString()
            return Finding("Тикер неоднозначен. Уточните класс · $boards", setOf(Signal.AMBIGUOUS))
        }
        val header = "<b>${escapeHtml(item.ticker)} · ${escapeHtml(item.classCode)}</b>"
        if (query.topic == Topic.THESIS) {
            val day = clock.instant().moscowDate()
            val rec = history.latest(setOf(item.uid), day).singleOrNull() ?: return missing("$header · нет действующего тезиса.")
            val draft = rec.draft
            val link = rec.deliveredAt?.let { at -> draft.trade?.let { "/why ${it.ordinal} ${RuFormat.date(at.moscowDate())}" } }
            return dated(listOfNotNull(header, escapeHtml(draft.thesis.businessView),
                draft.thesis.valuationView?.let(::escapeHtml), "Контраргумент · ${escapeHtml(draft.counterArgument)}",
                "Пересмотр до ${RuFormat.date(rec.reviewBy)}", link).joinToString("\n"))
        }
        if (query.topic == Topic.BOND && item.type != InstrumentType.BOND) return missing("$header · это не облигация.")
        val signals = mutableSetOf<Signal>()
        val body = matches.joinToString("\n\n") { (sync, _, position) ->
            buildString {
                append("${escapeHtml(sync.account.name)} · снимок ${time.format(sync.snapshot.takenAt)} МСК")
                if (query.topic == Topic.POSITION) {
                    append("\n${RuFormat.quantity(position.quantity)} шт · ${RuFormat.money(position.marketValue)}")
                    position.accruedInterest?.let { append(" + НКД ${RuFormat.money(it)}") }
                    signals += Signal.DATED
                }
                val price = position.currentPrice
                if (price == null) {
                    append("\nЦена неизвестна")
                    signals += Signal.MISSING
                } else {
                    append("\nЦена в снимке T-Invest · ${RuFormat.money(price)}")
                    signals += Signal.DATED
                }
                if (!sync.consistency.totalChecked || sync.consistency.problems.isNotEmpty()) {
                    append("\nСверка счёта неполная")
                    signals += Signal.INCOMPLETE
                }
                if (query.topic == Topic.BOND) {
                    val view = analyze(sync).positions.single { it.position.instrumentUid == item.uid }
                    val bond = view.bond
                    if (view.freshness != Freshness.FRESH) {
                        append("\nНет свежего закрытия Мосбиржи")
                        signals += Signal.INCOMPLETE
                    }
                    when (val metrics = bond?.metrics) {
                        is FixedBondMetrics -> {
                            val basis = if (metrics.basis == YieldBasis.OFFER) "оферты" else "погашения"
                            append("\nДоходность до $basis ${RuFormat.date(metrics.horizon)} · ${RuFormat.percent(metrics.ytm)}")
                            append("\nМодифицированная дюрация · ${RuFormat.number(metrics.modifiedYears, 2)} г.")
                            signals += Signal.FIXED
                        }
                        is FloaterMetrics -> {
                            append("\nСледующий купон ${RuFormat.date(metrics.nextCoupon)}. Доходность до погашения не определена.")
                            signals += Signal.FLOATING
                        }
                        null -> {
                            append("\nНедостаточно данных для расчёта доходности")
                            signals += Signal.INCOMPLETE
                        }
                    }
                    bond?.yieldMismatch?.let {
                        append("\nРасчёт минус доходность биржи · ${RuFormat.pp(it)}")
                        signals += Signal.YIELD_GAP
                    }
                }
            }
        }
        return Finding("$header\n$body", signals)
    }

    private fun events(days: Int): Finding {
        val view = calendar?.invoke() ?: return missing("Календарь отключён.")
        val today = view.asOf.moscowDate()
        val range = today..today.plusDays(days - 1L)
        val events = view.accounts.flatMap { it.timeline }.filter { it.date in range }
            .distinctBy { Triple(it.uid, it.date, it.role) }.sortedBy { it.date }
        val incomplete = view.accounts.isEmpty() || view.accounts.any {
            it.scheduleUnavailable || it.warnings.isNotEmpty() || it.bondWarnings.isNotEmpty()
        }
        val html = buildString {
            append("<b>События · ${RuFormat.date(today)} по ${RuFormat.date(range.endInclusive)}</b>")
            if (events.isEmpty()) append("\nСохранённых событий нет.")
            events.take(30).forEach {
                append("\n${RuFormat.date(it.date)} · ${escapeHtml(it.label)} · ${it.role.label()}")
            }
            if (events.size > 30) append("\nОстальные события в /calendar")
            if (incomplete) append("\nПокрытие неполное. Подробнее /calendar")
        }
        return Finding(html, if (incomplete) setOf(Signal.INCOMPLETE) else setOf(Signal.DATED))
    }

    private fun recommendations(days: Int): Finding {
        val today = clock.instant().moscowDate()
        val rows = history.issued(today.minusDays(days - 1L), today)
        if (rows.isEmpty()) return missing("За выбранный период доставленных рекомендаций нет.")
        return dated("<b>История выпусков · условия могли измениться</b>\n" + rows.joinToString("\n") { (date, draft) ->
            val day = RuFormat.date(date)
            val action = when (draft.action) {
                Advice.BUY -> "Покупка"
                Advice.SELL -> "Продажа"
                Advice.WATCH -> "Наблюдать"
                Advice.AVOID -> "Избегать"
                Advice.HOLD -> "Удерживать"
                Advice.CANCEL -> "Отмена"
            }
            "$day · ${escapeHtml(draft.code)} · $action" + (draft.trade?.let { " · /why ${it.ordinal} $day" } ?: "")
        })
    }

    private fun candidateChanges(): Finding {
        val rows = candidates()
        if (rows.isEmpty()) return missing("Сохранённых изменений отбора нет.")
        return dated("<b>Изменения отбора</b>\n" + rows.take(10).joinToString("\n"))
    }

    private fun DateRole.label() = when (this) {
        DateRole.LAST_BUY -> "последний день покупки"
        DateRole.RECORD -> "реестр"
        DateRole.PAYMENT -> "выплата"
        DateRole.REPORT -> "отчёт"
        DateRole.COUPON -> "купон"
        DateRole.AMORTIZATION -> "амортизация"
        DateRole.MATURITY -> "погашение"
        DateRole.OFFER -> "оферта"
    }
}
