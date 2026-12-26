package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.securityToken
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.EvidenceCollector
import ru.enzolu.invest.digest.analysis.EvidenceRecord
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.port.MacroCalendar
import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.digest.analysis.FinancialMonitor
import ru.enzolu.invest.digest.analysis.FundamentalsMonitor
import ru.enzolu.invest.digest.analysis.PriceScan
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.PolicyResearchSignal
import ru.enzolu.invest.digest.analysis.toResearchEvent
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.ResearchEvents
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.port.YANDEX_RELEASES
import ru.enzolu.invest.domain.port.YandexRelease
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.KeyRateSearch
import ru.enzolu.invest.digest.analysis.IssuerMentions
import ru.enzolu.invest.digest.analysis.PublicationEvents
import ru.enzolu.invest.digest.analysis.PublicationKind
import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.DigestResearch
import ru.enzolu.invest.digest.review.newsState
import ru.enzolu.invest.domain.review.FeedState
import ru.enzolu.invest.domain.review.ReviewNews
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

data class NewsReport(
    val html: String,
    val items: List<Headline> = emptyList(),
    val movementReview: Lazy<String>? = null,
    val eventReview: Lazy<String>? = null,
    val macroReview: Lazy<String>? = null,
)

class ResearchCommand(
    private val stored: () -> List<AccountSync>,
    val watch: WatchCommand? = null,
    private val cbr: CbrEvents? = null,
    private val issuers: (Collection<String>) -> Map<String, String?> = { emptyMap() },
    private val clock: Clock = Clock.systemUTC(),
    private val moves: ((List<AccountSync>, Instant) -> PriceScan)? = null,
    private val pages: ResearchPages? = null,
    private val keySearch: KeyRateSearch? = null,
    private val events: ResearchEvents? = null,
    private val monitor: FinancialMonitor? = null,
    private val fundamentals: FundamentalsMonitor? = null,
    val shareIdeas: ShareIdeas? = null,
    private val history: ResearchHistory? = null,
    private val macroSearch: (() -> List<Int>?)? = null,
    private val archive: MacroCalendar? = null,
    private val weekly: WeeklyCalendar = WeeklyCalendar(),
    private val policySignals: ((List<AccountAnalysis>, Instant) -> List<PolicyResearchSignal>)? = null,
    private val source: NewsSource,
) {
    private val time = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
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

    val canSearchRate get() = pages != null && keySearch != null
    fun keyRate() = if (pages != null && keySearch != null)
        KeyRateReport(pages, clock).render(ResearchBudget(), keySearch) else "Поиск ставки отключён."

    val canCompareRates get() = pages != null

    fun rates(): String = pages?.let { compareRates(it, clock, ResearchBudget()) } ?: "Сверка курсов недоступна."

    val canSearchMacro get() = pages != null && macroSearch != null

    fun web(search: Boolean, mode: WebMode = WebMode.GENERAL): String {
        if (pages == null || search && macroSearch == null) return "Поиск новостей отключён."
        return macroNews(pages, clock, if (search) macroSearch else null, mode = mode)
    }

    fun macro(): String = macro(ResearchBudget())

    fun macroHistory(): String = try {
        archive?.let { calendarHistory(it.recent(clock.instant())) } ?: "История календаря недоступна."
    } catch (_: Exception) {
        "История календаря недоступна."
    }

    private fun saveCalendar(events: List<MacroEvent>) {
        if (events.isNotEmpty()) runCatching { archive?.record(events) }
    }

    fun archiveOfficialCalendar(input: DigestInput) = saveCalendar(input.calendarEvents)

    private fun macro(budget: ResearchBudget, announcements: OfzAnnouncements = OfzAnnouncements(source)): String {
        val sources = pages ?: return "Сверка ставки и курсов недоступна."
        return KeyRateReport(sources, clock).render(budget) + "\n\n" + compareRates(sources, clock, budget) +
            "\n\n" + weekly.render(sources, clock.instant(), budget, announcements, ::saveCalendar)
    }

    val canReadFinancials get() = pages != null

    fun financials(): String = phorReport(pages)
    fun polyusFinancials(): String = polyusReport(pages)
    fun nornickelFinancials(): String = nornickelReport(pages)
    fun rusHydroFinancials(): String = rusHydroReport(pages)
    fun magnitFinancials(): String = magnitReport(pages)
    fun completedRelease(code: String): YandexRelease? =
        YandexRelease.parse(code)?.takeIf { it.date < clock.instant().moscowDate() }

    data class YandexReport(val html: String, val alternatives: List<YandexRelease>)

    fun yandexFinancials(requested: YandexRelease?): YandexReport {
        val reports = try { pages?.yandexReleases(requested?.year).orEmpty() } catch (_: Exception) { emptyList() }
        val release = requested ?: reports.firstOrNull()
        if (release == null || release !in reports) {
            val url = requested?.let { "$YANDEX_RELEASES?year=${it.year}" } ?: YANDEX_RELEASES
            return YandexReport("Показатели не удалось проверить.\n<a href=\"$url\">Финансовые результаты Яндекса</a>", reports)
        }
        return YandexReport(yandexReport(pages, release), reports - release)
    }

    fun news(): String = report().html

    val canResearchEvents get() = history != null || moves != null || events != null || monitor != null || canReadFundamentals
    val canMonitor get() = monitor != null

    val canReadFundamentals get() = fundamentals != null

    fun fundamentals(): String {
        val service = requireNotNull(fundamentals)
        val accounts = stored()
        val watched = watch?.entries().orEmpty()
        service.refresh(accounts, watched)
        return fundamentalsSummary(service.stored(accounts, watched, clock.instant()))
    }

    fun financialChanges(): String {
        val service = requireNotNull(monitor)
        service.refresh()
        return financialSummary(service.stored(clock.instant()))
    }

    private fun savedChanges(now: Instant, digest: Boolean = false): String = try {
        monitor?.eventSummary(now, digest).orEmpty()
    } catch (_: Exception) {
        "Проверка финансовых отчётов недоступна."
    }

    private fun feeds(query: ResearchBudget.Query?, now: Instant): Pair<NewsPage?, NewsPage?> {
        val page = try { query?.page(source::headlines) } catch (_: Exception) { null }
        val central = try { cbr?.let { query?.page { it.events(now) } } } catch (_: Exception) { null }
        return page to central
    }

    private fun codesIn(item: Headline, codes: Map<String, List<Security>>) =
        securityToken.findAll(item.title).mapNotNull { codes[it.value]?.singleOrNull()?.uid }.toSet()

    fun events(): String {
        val now = clock.instant()
        return reviewEvents(stored(), now, digest = false).text
    }

    /** Use only the admitted run's account snapshots. No refresh, model extraction or chat state. */
    fun digest(input: DigestInput): DigestInput {
        val budget = ResearchBudget(maxExtractions = 0)
        val checks = pages?.let { DigestMarketChecks(it, clock) }
        val review = try {
            reviewEvents(input.analyses.values.map { it.sync }, input.sheet.capturedAt, true, budget, checks,
                input.analyses.values.toList())
                .also { require(it.text.lineSequence().all { line -> line.length <= 4096 }) }
        } catch (_: Exception) {
            Review("Не удалось проверить события и новости по портфелю и рынку.")
        }
        val lines = review.text.lines().filter { it.isNotBlank() }
        val research = try {
            checks?.finish(input.sheet, lines, budget)
        } catch (_: Exception) {
            null
        } ?: DigestResearch(lines + "Сверка рыночных данных недоступна.", withheld = input.sheet.facts.filter {
            it.metric in setOf(FactMetric.FX, FactMetric.KEY_RATE, FactMetric.INDEX_CLOSE)
        }.toSet())
        // Preserve the budget priority of event and stored market checks.
        val marketNews = checks?.let {
            runCatching { macroNews(it, clock, null, budget, input.sheet.capturedAt) }
                .getOrDefault("Лента Интерфакса недоступна.")
        }
        val calendar = checks?.meeting(budget, input.sheet.capturedAt)
        var observations = emptyList<MacroEvent>()
        val schedule = checks?.let { pages ->
            weekly.render(pages, input.sheet.capturedAt, budget, review.announcements) { observations = it }
        }
        val extra = listOfNotNull(marketNews, calendar, schedule).flatMap { it.lines() }.filter { it.isNotBlank() }
        val result = DigestResearch(research.lines + extra, research.verified, research.withheld, research.fxGaps,
            review.news)
        return input.copy(research = result, reviewed = review.reviewed, calendarEvents = observations)
    }

    private data class Review(
        val text: String, val reviewed: Set<InstrumentUid> = emptySet(), val announcements: OfzAnnouncements? = null,
        val news: ReviewNews = ReviewNews(FeedState.UNAVAILABLE, FeedState.UNAVAILABLE),
    )

    private fun reviewEvents(
        accounts: List<AccountSync>, now: Instant, digest: Boolean,
        budget: ResearchBudget = ResearchBudget(maxExtractions = 0), eventPages: ResearchPages? = pages,
        analyses: List<AccountAnalysis>? = null,
    ): Review {
        val scan = try { moves?.invoke(accounts, now) } catch (_: RuntimeException) { null }
        val watched = watch?.entries().orEmpty()
        val codes = securities(accounts, watched)
        val eligible = rotationHoldings(accounts, codes)
        val plan = eventPlan(accounts, now, scan, watched, eligible)
        val changes = savedChanges(now, digest)
        if (!digest && plan.events.isEmpty()) {
            return Review(eventNews(plan, events?.sharesEnabled == true, false, emptyMap(), now, eventPages,
                changes = changes, verify = ::detail))
        }
        val (page, feed) = feeds(budget.query(), now)
        val headlines = page?.items.orEmpty().associateWith { codesIn(it, codes) }
        val titles = feed?.items.orEmpty().associateWith { codesIn(it, codes) }
        val central = cbr?.let {
            CbrReview(matchTitles(plan, titles, now), titles.isNotEmpty(), feed == null || feed.partial)
        }
        val articles = EventQueryPlan(plan, matchTitles(plan, headlines, now), central, now.moscowDate(), eventPages != null)
        val review = eventNews(plan, events?.sharesEnabled == true, page == null || page.partial,
            headlines, now, eventPages, central, changes, articles, budget, digest) {
            detail(it, codes, budget, compact = digest)
        }
        if (!digest) return Review(review)
        val news = ReviewNews(newsState(page, now), newsState(feed, now))
        val overview = digestHeadlines(headlines, titles, eligible, articles.selected,
            central?.linksFor(articles.shown).orEmpty(), now, news)
        val rankingCandidates = try { shareIdeas?.rankingCandidates(now).orEmpty() } catch (_: Exception) { emptyList() }
        val rankingPolicy = try { policySignals?.invoke(analyses.orEmpty(), now).orEmpty().map(PolicyResearchSignal::toResearchEvent) }
            catch (_: Exception) { emptyList() }
        val ranking = renderResearchRanking(plan.events + rankingPolicy, rankingCandidates)
        val heading = if (plan.events.isEmpty()) "<b>События портфеля и рынка</b>" else ""
        val reviewed = if (page?.partial == false && feed?.partial == false) {
            articles.shown.mapNotNull { it.uid }.intersect(eligible.keys)
        } else emptySet()
        return Review(listOf(heading, review, overview, ranking).filter { it.isNotEmpty() }.joinToString("\n"),
            reviewed, OfzAnnouncements(source, articles.selected) { page }, news)
    }

    private data class DigestHeadline(
        val item: Headline, val isCbr: Boolean, val tickers: List<String>, val shown: Boolean,
    )

    /** Match only the admitted holdings. The event review has first use of each publisher's links. */
    private fun digestHeadlines(
        exchange: Map<Headline, Set<InstrumentUid>>, central: Map<Headline, Set<InstrumentUid>>,
        holdings: Map<InstrumentUid, String>, exchangeLinks: List<Headline>, centralLinks: List<Headline>,
        now: Instant, news: ReviewNews,
    ): String {
        val from = now.moscowDate().minusDays(2)
        fun recent(items: Map<Headline, Set<InstrumentUid>>, links: List<Headline>, isCbr: Boolean) =
            items.mapNotNull { (item, ids) ->
                if (item.id <= 0 || item.title.isBlank() || item.publishedAt > now ||
                    item.publishedAt.moscowDate() < from) return@mapNotNull null
                DigestHeadline(item, isCbr, ids.mapNotNull(holdings::get).distinct(), links.any { it.id == item.id })
            }.distinctBy { it.item.id }
        fun DigestHeadline.link() = if (isCbr) cbrLink(item, compact = true) else article(item, compact = true)
        val all = (recent(exchange, exchangeLinks, false) + recent(central, centralLinks, true))
            .sortedByDescending { it.item.publishedAt }
        val held = all.filter { it.tickers.isNotEmpty() }
        val portfolio = held.filterNot { it.shown }.take(3)
        val market = all.asSequence().filterNot { it.shown || it in portfolio }.mapNotNull { row ->
            row.item.digestMarketTheme(now)?.let { it to row }
        }.distinctBy { it.first }.take(2).toList()
        val complete = listOf(news.exchange, news.centralBank).all { it == FeedState.RECENT || it == FeedState.EMPTY }
        return buildList {
            if (portfolio.isNotEmpty()) {
                add("<b>Новости по портфелю · заголовки за три дня</b>")
                for (row in portfolio) {
                    val tickers = row.tickers.joinToString(limit = 3, truncated = "…") { safeText(it) }
                    add("$tickers · ${row.link()}")
                }
            } else if (holdings.isNotEmpty() && held.isEmpty() && complete) {
                add("По кодам бумаг из портфеля совпадений нет в заголовках за три дня.")
            }
            if (market.isNotEmpty()) {
                add("<b>Обзор рынка · заголовки за три дня</b>")
                for ((theme, row) in market) add("$theme · ${row.link()}")
            } else if (complete) {
                add("Других заголовков по темам рынка за три дня не найдено.")
            }
            fun gap(source: String, state: FeedState) {
                when (state) {
                    FeedState.RECENT, FeedState.EMPTY -> Unit
                    FeedState.STALE -> add("Лента $source устарела. За три дня свежих заголовков нет.")
                    FeedState.INVALID -> add("Лента $source содержит некорректные данные.")
                    FeedState.UNAVAILABLE, FeedState.PARTIAL -> add("Лента $source ${state.label}.")
                }
            }
            gap("Мосбиржи", news.exchange)
            gap("Банка России", news.centralBank)
        }.joinToString("\n")
    }

    private fun rotationHoldings(accounts: List<AccountSync>, codes: Map<String, List<Security>>): Map<InstrumentUid, String> {
        val unique = codes.filterKeys { securityToken.matches(it) }.values.mapNotNull { it.singleOrNull()?.uid }.toSet()
        return accounts.flatMap { sync ->
            sync.snapshot.positions.filter { it.quantity.signum() > 0 && it.instrumentUid in unique }
                .mapNotNull { sync.instruments[it.instrumentUid] }
        }.filter { it.type != InstrumentType.CURRENCY }.associate { it.uid to it.ticker }
    }

    private fun eventPlan(
        accounts: List<AccountSync>, now: Instant, scan: PriceScan?, watched: List<Watched>,
        eligible: Map<InstrumentUid, String>,
    ): EventScan {
        val schedule = events?.scan(accounts, now, watched)
        val changes = try {
            fundamentals?.events(accounts, watched, now).orEmpty()
        } catch (_: Exception) {
            null
        }
        val triggers = buildList {
            addAll(schedule?.events.orEmpty())
            addAll(changes.orEmpty())
            if (scan != null) scan.moves.forEach { add(ResearchEvent(it.uid, it.ticker, scan.date, Topic.MOVE)) }
        }
        val partial = schedule?.incomplete == true || (moves != null && scan == null) ||
            (scan != null && scan.checked < scan.total)
        val missing = schedule?.missing.orEmpty() + if (changes == null) setOf(Topic.FUNDAMENTALS) else emptySet()
        val base = EventScan(triggers, partial || changes == null, missing)
        if (history == null) return base
        val candidates = eligible - triggers.mapNotNull { it.uid }.toSet()
        if (candidates.isEmpty()) return base
        val today = now.moscowDate()
        val last = try {
            history.latest(candidates.keys, today)
        } catch (_: Exception) {
            return base.copy(incomplete = true, missing = missing + Topic.ROTATION)
        }
        val due = candidates.keys.filter { uid ->
            val previous = last[uid]
            previous == null || MarketCalendar.tradingDaysBetween(previous, today) >= 10
        }.sortedWith(compareBy<InstrumentUid> { last[it] }.thenBy { it.value })
        return base.copy(events = triggers + due.map {
            ResearchEvent(it, candidates.getValue(it), today, Topic.ROTATION)
        })
    }

    fun report(): NewsReport = report(ResearchBudget())

    internal fun report(budget: ResearchBudget): NewsReport {
        val now = clock.instant()
        val (page, events) = feeds(budget.query(), now)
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
        val exact = candidates.associateWith { codesIn(it, codes) }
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
        val plan = if (canResearchEvents) eventPlan(syncs, now, scan, watched, rotationHoldings(syncs, codes)) else null
        val exchange = page?.items.orEmpty().sortedBy(::priority)
        val central = events?.items.orEmpty().sortedBy(::priority)
        val selection = HeadlinePlan(
            plan ?: EventScan(emptyList(), false), exchange.associateWith { exact.getValue(it) },
            central.associateWith { exact.getValue(it) }, now,
        )
        val (related, other) = exchange.partition { priority(it) < 2 }
        val matches = selection.exchange(related, 4)
        val selected = matches + selection.exchange(other, 3)
        val offeredCbr = selection.central(central)
        val cbrReview = if (cbr == null || plan == null) null else CbrReview(
            selection.cbrMatches.filterValues { it in offeredCbr }, central.isNotEmpty(), events == null || events.partial,
        )
        fun match(item: Headline): String {
            val rank = priority(item)
            val label = when (rank) {
                -2, 0 -> " · По коду"
                -1, 1 -> " · По названию · " + mentions.getValue(item).joinToString(limit = 3, truncated = "…") { safeText(it) }
                else -> ""
            }
            return (if (rank < 0) "$label · За день движения" else label) + selection.label(item)
        }
        val html = buildString {
            if (moves != null) {
                append(movementSummary(scan))
                append("\n\n")
            }
            if (selected.isNotEmpty() || offeredCbr.isNotEmpty()) {
                append(selection.summary(selected + offeredCbr))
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
                        for (item in offeredCbr) append("\n${cbrLink(item)}${match(item)}")
                    }
                }
            }
        }
        val offered = selected.associateWith { exact.getValue(it) }
        val articles = plan?.let {
            EventQueryPlan(it, matchTitles(it, offered, now), cbrReview, now.moscowDate(), pages != null)
        }
        val checks = articles?.selected.orEmpty().associateWith { lazy { detail(it, codes, budget) } }
        fun verify(item: Headline) = checks.getValue(item).value
        val targets = scan?.moves.orEmpty().mapNotNull { move ->
            checks.keys.firstOrNull { it.publishedAt.moscowDate() == scan?.date && move.uid in exact.getValue(it) }
        }.distinct()
        val review = if (targets.isEmpty()) null else lazy {
            buildString {
                append("<b>Публикации за день движения</b>\nПричина движения не установлена.")
                for (item in targets) {
                    append("\n\nТекст ${selected.indexOf(item) + 1}\n")
                    append(verify(item))
                }
            }
        }
        val eventReview = if (plan == null || articles == null) null else {
            val partial = page == null || page.partial
            val changes = savedChanges(now)
            lazy { eventNews(plan, this.events?.sharesEnabled == true, partial, offered, now, pages, cbrReview, changes, articles, budget, verify = ::verify) }
        }
        val announcements = OfzAnnouncements(source, articles?.selected.orEmpty()) { page }
        return NewsReport(html, selected, review, eventReview, pages?.let { lazy { macro(budget, announcements) } })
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

    /** Fetch a fixed feed first. Never send a question or symbol to a search service. */
    fun researchSymbol(code: String?): String {
        val budget = ResearchBudget(maxExtractions = 0)
        val now = clock.instant()
        val feed = try { budget.query()?.page(source::headlines) } catch (_: Exception) { null }
            ?: return "Лента Мосбиржи недоступна."
        val match = feed.items.asSequence().filter { it.publishedAt <= now &&
            (code == null || securityToken.findAll(it.title).any { token -> token.value == code })
        }.maxByOrNull { it.publishedAt }
        val subject = code?.let { " по ${escapeHtml(it)}" }.orEmpty()
        if (match == null) return "В доступной ленте Мосбиржи нет заголовков$subject."
        return detail(match, null, budget, compact = true)
    }

    fun detail(item: Headline): String = detail(item, null, ResearchBudget())

    private fun detail(
        item: Headline, codes: Map<String, List<Security>>?, budget: ResearchBudget, compact: Boolean = false,
    ): String {
        val query = budget.query() ?: return "Лимит проверок публикаций исчерпан."
        val publication = try {
            query.page { source.article(item) }
        } catch (_: Exception) {
            null
        }
        if (publication == null || publication.fetchedAt < item.publishedAt || publication.fetchedAt > clock.instant()) {
            val message = "Не удалось сверить публикацию с Мосбиржей."
            return if (compact) article(item, compact = true) + "\n$message" else "$message Обновите /news"
        }
        val mirror = try { pages?.let { query.page { it.mirror(item) } } } catch (_: Exception) { null }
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
        if (compact) return buildString {
            append(article(item, compact = true))
            append("\n")
            append(when {
                differs -> "Расхождение между ISS и сайтом Мосбиржи. Данные требуют проверки."
                web == null -> "Сверено только с ISS."
                else -> "Цитата совпадает с сайтом Мосбиржи. Издатель один."
            })
            appendEvidenceStatus(evidence, differs)
        }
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

    private fun article(item: Headline, compact: Boolean = false) =
        "${time.format(item.publishedAt)} МСК · <a href=\"https://www.moex.com/n${item.id}\">${if (compact) safeText(item.title) else escapeHtml(item.title)}</a>"
}
