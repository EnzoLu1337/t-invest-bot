package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.EvidenceCollector
import ru.enzolu.invest.digest.analysis.EvidenceRecord
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.PriceScan
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.ResearchEvents
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AnnualReport
import ru.enzolu.invest.domain.port.GroupResults
import ru.enzolu.invest.domain.port.YandexRelease
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.KeyRateSearch
import ru.enzolu.invest.digest.analysis.IssuerMentions
import ru.enzolu.invest.digest.analysis.PublicationEvents
import ru.enzolu.invest.digest.analysis.PublicationKind
import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

data class NewsReport(
    val html: String,
    val items: List<Headline> = emptyList(),
    val movementReview: Lazy<String>? = null,
    val eventReview: Lazy<String>? = null,
)

class ResearchCommand(
    private val stored: () -> List<AccountSync>,
    val watch: WatchCommand? = null,
    private val cbr: CbrEvents? = null,
    private val issuers: (Collection<String>) -> Map<String, String?> = { emptyMap() },
    private val clock: Clock = Clock.systemUTC(),
    private val moves: ((List<AccountSync>, Instant) -> PriceScan)? = null,
    private val pages: ResearchPages? = null,
    keySearch: KeyRateSearch? = null,
    private val events: ResearchEvents? = null,
    private val source: NewsSource,
) {
    private val time = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    private val token = Regex("""[\p{L}\p{N}_]+(?:[.-][\p{L}\p{N}_]+)*@?""")
    private val question = Regex(
        """(?:сколько у меня|сколько (?:бумаг|акций|позиций) у меня|моя позиция|позиция по|покажи позицию|покажи мою позицию|какая моя позиция по|какая у меня позиция по)\s+([a-z0-9._@-]{1,64}(?:\s+[a-z0-9._@-]{1,64})?)\s*\??""",
        RegexOption.IGNORE_CASE)

    fun question(text: String): String? = question.matchEntire(text.trim())?.let { position(it.groupValues[1]) }

    fun position(args: String): String {
        val parts = args.trim().split(Regex("""\s+"""))
        if (parts.size !in 1..2 || parts.any { it.length > 64 || CheckParser.ticker(it) == null })
            return "/position ТИКЕР [КЛАСС] · например /position SBER"
        val matches = stored().flatMap { sync ->
            sync.snapshot.positions.mapNotNull { p ->
                val i = sync.instruments[p.instrumentUid] ?: return@mapNotNull null
                if (!i.ticker.equals(parts.first(), true) || parts.size == 2 && !i.classCode.equals(parts.last(), true))
                    return@mapNotNull null
                Triple(sync, i, p)
            }
        }
        if (matches.isEmpty()) return "В сохранённых снимках позиция не найдена. Обновить данные /portfolio"
        if (matches.map { it.second.uid }.distinct().size > 1) {
            val boards = matches.map { escapeHtml(it.second.classCode) }.distinct()
            return "Тикер неоднозначен. Классы: ${boards.joinToString()}. Уточните /position ТИКЕР КЛАСС"
        }
        val instrument = matches.first().second
        return buildString {
            append("<b>${escapeHtml(instrument.ticker)} · ${escapeHtml(instrument.classCode)}</b> ${escapeHtml(instrument.name)}")
            for ((sync, _, position) in matches) {
                append("\n\n${escapeHtml(sync.account.name)} · снимок ${time.format(sync.snapshot.takenAt)} МСК")
                append("\n${RuFormat.quantity(position.quantity)} шт · ${RuFormat.money(position.marketValue)}")
                position.accruedInterest?.let { append(" + НКД ${RuFormat.money(it)}") }
                position.currentPrice?.let { append("\nЦена в снимке ${RuFormat.money(it)}") }
                if (sync.consistency.problems.isNotEmpty() || !sync.consistency.totalChecked)
                    append("\n⚠️ Сверка счёта неполная")
            }
        }
    }

    private val keyReport = if (pages != null && keySearch != null) KeyRateReport(pages, keySearch, clock) else null
    val canSearchRate get() = keyReport != null
    fun keyRate() = keyReport?.render() ?: "Поиск ставки отключён."

    val canCompareRates get() = pages != null

    fun rates(): String = pages?.let { compareRates(it, clock) } ?: "Сверка курсов недоступна."

    val canReadFinancials get() = pages != null

    fun financials(): String {
        val report = AnnualReport.PHOR_2025
        val link = "<a href=\"${report.url}\">Годовой отчёт ФосАгро за 2025 год</a>"
        val rows = try { pages?.annualFigures(report).orEmpty() } catch (_: Exception) { emptyList() }
        if (rows.map { it.year } != report.years.toList()) return "Показатели не удалось проверить.\n$link"
        fun millions(value: Money) = RuFormat.number(value.amount.movePointLeft(6), 1)
        return buildString {
            append("<b>ФосАгро · PHOR · 2023–2025</b>\nСуммы в млн ₽. Долг на 31 декабря.")
            for (row in rows.asReversed()) {
                append("\n\n<b>${row.year} год</b>")
                append("\nВыручка ${millions(row.revenue)}")
                append("\nЧистая прибыль ${millions(row.profit)}")
                append("\nEBITDA ${millions(row.ebitda)}")
                append("\nЧистый долг ${millions(row.netDebt)}")
                append("\nЧистый долг / EBITDA за 12 мес. ${RuFormat.number(row.netDebtToEbitda, 1)}×")
            }
            append("\n\n$link")
        }
    }

    fun yandexFinancials(release: YandexRelease): String {
        val period = "${release.numeral} квартал ${release.date.year}"
        val link = "<a href=\"${escapeHtml(release.url)}\">Отчёт Яндекса за $period</a>"
        val data = try { pages?.yandexFigures(release) } catch (_: Exception) { null }
            ?: return "Показатели не удалось проверить.\n$link"
        fun billions(amount: Money) = RuFormat.number(amount.amount.movePointLeft(9), 1)
        fun StringBuilder.results(value: GroupResults) {
            append("\nВыручка ${billions(value.revenue)}")
            append("\nЧистая прибыль ${billions(value.profit)}")
            append("\nСкорректированная EBITDA ${billions(value.adjustedEbitda)}")
        }
        return buildString {
            append("<b>Яндекс · YDEX</b>\nСуммы в млрд ₽")
            append("\n\n<b>$period</b>")
            results(data.quarter)
            data.cumulative?.let {
                append("\n\n<b>${release.date.monthValue} месяцев ${release.date.year}</b>")
                results(it)
            }
            append("\n\n<b>На ${RuFormat.date(release.date)}</b>")
            append("\nСкорректированный чистый долг ${billions(data.adjustedNetDebt)}")
            append("\nК скорректированной EBITDA за 4 квартала ${RuFormat.quantity(data.adjustedLeverage)}×")
            append("\n\n$link")
        }
    }

    fun news(): String = report().html

    val canResearchEvents get() = moves != null || events != null

    fun events(): String {
        val now = clock.instant()
        val accounts = stored()
        val scan = try { moves?.invoke(accounts, now) } catch (_: RuntimeException) { null }
        val watched = watch?.entries().orEmpty()
        val plan = eventPlan(accounts, now, scan, watched)
        if (plan.events.isEmpty()) return eventNews(plan, events?.sharesEnabled == true, false, emptyMap(), now, pages, ::detail)
        val codes = securities(accounts, watched)
        val page = try { source.headlines() } catch (_: Exception) { null }
        val headlines = page?.items.orEmpty().associateWith { item ->
            token.findAll(item.title).mapNotNull { codes[it.value]?.singleOrNull()?.uid }.toSet()
        }
        return eventNews(plan, events?.sharesEnabled == true, page == null || page.partial, headlines, now, pages) { detail(it, codes) }
    }

    private fun eventPlan(accounts: List<AccountSync>, now: Instant, scan: PriceScan?, watched: List<Watched>): EventScan {
        val schedule = events?.scan(accounts, now, watched)
        val triggers = buildList {
            addAll(schedule?.events.orEmpty())
            if (scan != null) scan.moves.forEach { add(ResearchEvent(it.uid, it.ticker, scan.date, Topic.MOVE)) }
        }
        val partial = schedule?.incomplete == true || (moves != null && scan == null) ||
            (scan != null && scan.checked < scan.total)
        return EventScan(triggers, partial, schedule?.missing.orEmpty())
    }

    fun report(): NewsReport {
        val page = try { source.headlines() } catch (_: Exception) { null }
        val now = clock.instant()
        val events = try { cbr?.events(now) } catch (_: Exception) { null }
        val syncs = stored()
        val scan = try { moves?.invoke(syncs, now) } catch (_: Exception) { null }
        val moving = scan?.moves.orEmpty().map { it.uid }.toSet()
        val watched = watch?.entries().orEmpty()
        val codes = securities(syncs, watched)
        fun uid(code: String) = codes[code]?.singleOrNull()?.uid
        val held = codes.entries.mapNotNull { (code, matches) ->
            matches.singleOrNull()?.takeIf { it.issuerEligible && it.ticker == code }?.ticker
        }.toSet()
        val names = IssuerMentions(if (held.isEmpty()) emptyMap() else issuers(held))
        val candidates = (page?.items.orEmpty() + events?.items.orEmpty()).distinct()
        val exact = candidates.associateWith { item ->
            token.findAll(item.title).mapNotNull { uid(it.value) }.toSet()
        }
        val mentions = candidates.associateWith { names.inTitle(it.title) }
        fun priority(item: Headline): Int {
            val ids = exact.getValue(item)
            val tickers = mentions.getValue(item)
            if (item.publishedAt.moscowDate() == scan?.date) {
                if (ids.any { it in moving }) return -2
                if (tickers.any { uid(it) in moving }) return -1
            }
            return when {
                ids.isNotEmpty() -> 0
                tickers.isNotEmpty() -> 1
                else -> 2
            }
        }
        fun match(item: Headline): String {
            val rank = priority(item)
            val label = when (rank) {
                -2, 0 -> " · По коду"
                -1, 1 -> " · По названию · " + mentions.getValue(item).joinToString(limit = 3, truncated = "…") { safeText(it) }
                else -> ""
            }
            return if (rank < 0) "$label · За день движения" else label
        }
        val (related, other) = page?.items.orEmpty().sortedBy(::priority).partition { priority(it) < 2 }
        val matches = related.take(4)
        val selected = matches + other.take(3)
        val html = buildString {
            if (moves != null) {
                append(movementSummary(scan))
                append("\n\n")
            }
            when {
                page == null -> append("Лента Мосбиржи недоступна.")
                page.items.isEmpty() -> append(if (page.partial) "Не удалось проверить публикации Мосбиржи." else "Лента Мосбиржи пуста.")
                else -> {
                    append("<b>Мосбиржа · публикации</b>\nПервая страница, время публикации по Москве.")
                    if (page.partial) append("\n⚠️ Пропущена часть записей.")
                    append("\n\n<b>Совпадения по портфелю и списку наблюдения</b>")
                    if (codes.isEmpty()) append("\nНет сохранённых бумаг для сверки.")
                    else if (related.isEmpty()) append("\nВ заголовках совпадений не найдено.")
                    selected.forEachIndexed { index, item ->
                        if (index == matches.size) append("\n\n<b>Другие публикации</b>")
                        append("\n${index + 1}. ${article(item)}${match(item)}")
                    }
                    append("\n\nВыберите номер для сверки с Мосбиржей.")
                }
            }
            if (cbr != null) {
                append("\n\n<b>Банк России · события и комментарии</b>")
                when {
                    events == null -> append("\nЛента Банка России недоступна.")
                    events.items.isEmpty() -> append(if (events.partial) "\nНет проверенных записей." else "\nЛента пуста.")
                    else -> {
                        if (events.partial) append("\nПропущена часть записей.")
                        for (item in events.items.sortedBy(::priority).take(3)) {
                            append("\n${time.format(item.publishedAt)} МСК · ")
                            append("<a href=\"https://www.cbr.ru/press/event/?id=${item.id}\">${escapeHtml(item.title)}</a>${match(item)}")
                        }
                    }
                }
            }
        }
        // Use the existing move ranking and only articles offered in this response.
        val targets = scan?.moves.orEmpty().asSequence().mapNotNull { move ->
            matches.firstOrNull { it.publishedAt.moscowDate() == scan?.date && move.uid in exact.getValue(it) }
        }.distinctBy { it.id }.take(2).toList()
        val verified = mutableMapOf<Headline, String>()
        fun verify(item: Headline) = verified.getOrPut(item) { detail(item, codes) }
        val review = if (targets.isEmpty()) null else lazy {
            buildString {
                append("<b>Публикации за день движения</b>\nПричина движения не установлена.")
                for (item in targets) {
                    append("\n\nТекст ${selected.indexOf(item) + 1}\n")
                    append(verify(item))
                }
            }
        }
        val eventReview = if (!canResearchEvents) null else {
            val plan = eventPlan(syncs, now, scan, watched)
            val offered = selected.associateWith { exact.getValue(it) }
            val partial = page == null || page.partial
            lazy { eventNews(plan, this.events?.sharesEnabled == true, partial, offered, now, pages, ::verify) }
        }
        return NewsReport(html, selected, review, eventReview)
    }

    private fun movementSummary(scan: PriceScan?): String = buildString {
        if (scan == null) return "Не удалось проверить движения цен."
        append("<b>Движения цен · ${RuFormat.date(scan.date)}</b>")
        append("\nПроверено бумаг в портфеле: ${scan.checked} из ${scan.total}.")
        when {
            scan.total == 0 -> append("\nНет сохранённых акций, фондов или облигаций.")
            scan.checked == 0 -> append("\nНедостаточно данных о закрытиях.")
            scan.moves.isEmpty() -> append("\nСреди проверенных бумаг порог не превышен.")
            else -> {
                for (move in scan.moves.take(3)) {
                    append("\n${safeText(move.ticker)} · ${safeText(move.board)} · ${RuFormat.performance(move.change)}")
                }
                if (scan.moves.size > 3) append("\nЕщё бумаг выше порога: ${scan.moves.size - 3}.")
                append("\nПричина движения не установлена.")
            }
        }
    }

    fun detail(item: Headline): String = detail(item, null)

    private fun detail(item: Headline, codes: Map<String, List<Security>>?): String {
        val publication = try {
            source.article(item)
        } catch (_: Exception) {
            null
        }
        if (publication == null || publication.fetchedAt < item.publishedAt)
            return "Не удалось сверить публикацию с Мосбиржей. Обновите /news"
        val mirror = try { pages?.mirror(item) } catch (_: Exception) { null }
        val web = mirror?.takeIf { it.url == "https://www.moex.com/n${item.id}" &&
            it.fetchedAt >= item.publishedAt && it.fetchedAt <= clock.instant() }?.text
        val evidence = web?.let {
            EvidenceCollector.excerpts(
                listOf(
                    ru.enzolu.invest.domain.port.FetchedPage(
                        "https://iss.moex.com/iss/sitenews/${item.id}.json", publication.quote, publication.fetchedAt,
                    ),
                    ru.enzolu.invest.domain.port.FetchedPage("https://www.moex.com/n${item.id}", it.take(300), mirror.fetchedAt),
                ),
                clock.instant(),
            )
        }.orEmpty()
        val differs = web != null && !ClaimVerifier.normalize(web).startsWith(ClaimVerifier.normalize(publication.quote))
        val cutoff = publication.fetchedAt.moscowDate().minusDays(2)
        val age = if (item.publishedAt.moscowDate() < cutoff) "Архив" else "Опубликовано за последние 3 дня"
        return buildString {
            append("<b>Мосбиржа · $age</b>\n${article(item)}\n")
            append("\n<b>Цитата из публикации</b>\n«${escapeHtml(publication.quote)}»")
            if (differs) {
                append("\n\n<b>Расхождение между ISS и сайтом Мосбиржи</b>")
                append("\nНа сайте · «${escapeHtml(web.take(300))}»")
                append("\nДанные события требуют проверки.")
                appendEvidenceStatus(evidence, differs)
            } else {
                if (pages != null) append(if (web == null) "\nСверено только с ISS." else
                    "\nЦитата совпадает с сайтом Мосбиржи. Издатель один.")
                append("\n\n${eventSummary(publication.quote, publication.fetchedAt.moscowDate(), codes)}")
                appendEvidenceStatus(evidence, differs)
            }
            append("\nСверено ${time.format(publication.fetchedAt)} МСК.")
        }
    }

    private fun StringBuilder.appendEvidenceStatus(records: List<EvidenceRecord>, differs: Boolean) {
        if (records.isEmpty()) return
        val comparable = records.size == 2 && records.first().metricKey != null &&
            records.map { it.metricKey to it.unit }.distinct().size == 1 && records.map { it.source }.distinct().size == 2
        val status = when {
            !comparable -> "не подтверждено"
            records.all { it.verification == Verification.CONTESTED } -> "спорное"
            !differs && records.all { it.verification == Verification.CONFIRMED } -> "подтверждено"
            else -> "не подтверждено"
        }
        append("\nЧисловое доказательство: $status")
    }

    private data class Security(val uid: InstrumentUid, val ticker: String, val isin: String?, val held: Boolean, val issuerEligible: Boolean = false)

    private fun securities(syncs: List<AccountSync> = stored(), entries: List<Watched> = watch?.entries().orEmpty()): Map<String, List<Security>> {
        val held = syncs.flatMap { sync ->
            sync.snapshot.positions.filter { it.quantity.signum() != 0 }.mapNotNull { p ->
                sync.instruments[p.instrumentUid]?.let {
                    val eligible = it.type in setOf(InstrumentType.SHARE, InstrumentType.BOND) &&
                        MoexMarket.ofBoard(it.classCode) in setOf(MoexMarket.SHARES, MoexMarket.BONDS)
                    Security(it.uid, it.ticker, it.isin, true, eligible)
                }
            }
        }
        val watched = entries.map { Security(it.uid, it.ticker, it.isin, false) }
        return (held + watched).distinctBy { it.uid }.flatMap { security ->
            listOfNotNull(security.ticker.uppercase().takeIf { it.length >= 3 }, security.isin?.takeIf(::validIsin))
                .distinct().map { it to security }
        }.groupBy({ it.first }, { it.second })
    }

    private fun eventSummary(quote: String, today: LocalDate, codes: Map<String, List<Security>>?): String {
        val event = PublicationEvents.from(quote) ?: return "Дата события не установлена."
        val timing = when {
            event.starts > today -> "впереди"
            event.starts == today -> "сегодня"
            event.starts < today.minusDays(2) -> "ранее трёхдневного окна"
            else -> "за последние 3 дня"
        }
        val label = when (event.kind) {
            PublicationKind.TRADING_START -> "Начало торгов в процессе обращения"
            PublicationKind.RESTRICTION -> "Ограничение торгов"
            PublicationKind.INDEX_LAUNCH -> "Начало расчёта индексов"
            PublicationKind.RISK_PARAMETERS -> "Изменение риск-параметров"
        }
        val relevance = event.code?.let { code ->
            val matches = (codes ?: securities())[code].orEmpty()
            when (val security = matches.singleOrNull()) {
                null -> if (matches.isEmpty()) "Совпадений в снимках и наблюдении нет." else "Код неоднозначен."
                else -> if (security.held) "В портфеле · ${safeText(security.ticker)} (по снимку)"
                    else "В наблюдении · ${safeText(security.ticker)}"
            }
        } ?: "Связь с конкретной позицией не установлена."
        return buildString {
            append("<b>$label</b>")
            event.decisionDate?.let { append("\nДата решения ${RuFormat.date(it)}") }
            append("\nДата начала ${RuFormat.date(event.starts)} · $timing")
            event.limitPercent?.let {
                append("\nЛимит основной сессии +${it.toPlainString().replace('.', ',')}% от расчётной цены")
            }
            append("\n$relevance")
        }
    }

    private fun article(item: Headline) =
        "${time.format(item.publishedAt)} МСК · <a href=\"https://www.moex.com/n${item.id}\">${escapeHtml(item.title)}</a>"
}
