package ru.enzolu.invest.digest.analysis

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Issuer
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.PublicShareFigures
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.WeeklyFigures
import ru.enzolu.invest.domain.time.moscowDate

internal val securityToken = Regex("""[\p{L}\p{N}_]+(?:[.-][\p{L}\p{N}_]+)*@?""")

/** Only structured facts and reference IDs. Untrusted excerpts stay outside the decision input. */
internal data class CandidateFacts(
    val uid: InstrumentUid, val figures: AssetFigures?, val checkedAt: Instant?, val negative: Set<Ttm>,
    val publicationIds: List<Int>, val findings: Map<Int, ArticleFinding>,
    val issuer: Issuer?, val report: FinancialObservation?,
)

internal class InsightState(
    val news: DailyHeadlines?, val figures: WeeklyFigures?, private val at: Instant,
    private val excerpts: List<CandidateExcerpt>, feedDue: Boolean, feedDelayed: Boolean,
    retry: Map<Int, Instant>,
    private val reports: (Instant) -> Map<Issuer, List<FinancialObservation>>,
) {
    val recent = news?.let { feed ->
        val first = feed.checkedAt.moscowDate().minusDays(2)
        feed.page.items.filter { it.id > 0 && it.publishedAt <= feed.checkedAt && it.publishedAt.moscowDate() >= first }
            .sortedByDescending(Headline::publishedAt)
    }.orEmpty()

    private val selected = CandidateArticles.select(recent)
    fun has(id: Int, source: ArticleSource) = excerpts.any { it.id == id && it.source == source }

    private val missing = selected.filter { !has(it.id, ArticleSource.ISS) || !has(it.id, ArticleSource.WEBSITE) }
    val pending = missing.filter { at >= (retry[it.id] ?: Instant.MIN) }
    val due = feedDue || pending.isNotEmpty()
    val delayed = feedDelayed || pending.size < missing.size

    private val currentReports by lazy {
        try {
            reports(at).mapValues { (issuer, rows) ->
                rows.singleOrNull { it.issuer == issuer && it.checkedAt <= at && it.week == FinancialObservation.weekOf(at) }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (_: Exception) {
            null
        }
    }

    val reportsUnavailable get() = currentReports == null

    fun facts(items: List<ReviewTarget>, shares: Set<InstrumentUid>): List<CandidateFacts> {
        val codes = items.flatMap { item ->
            listOfNotNull(item.ticker.takeIf { it.length >= 3 }, item.isin.takeIf(::validIsin))
                .distinct().map { it to item.uid }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.singleOrNull() }
        val verified = CandidateArticles.verify(selected, excerpts, codes, at)
        val mentions = mutableMapOf<InstrumentUid, MutableList<Int>>()
        for (row in recent) {
            val matched = securityToken.findAll(row.title).mapNotNull { codes[it.value] }.toSet()
            for (uid in matched) mentions.getOrPut(uid) { mutableListOf() }.add(row.id)
        }
        return items.map { item ->
            val issuer = if (item.uid in shares && item.board == "TQBR") Issuer.entries.singleOrNull {
                it.name == item.ticker && it.isin == item.isin
            } else null
            val company = if (item.uid in shares) figures?.rows?.singleOrNull { it.uid == item.uid } else null
            val data = company?.takeIf { it.ticker == item.ticker && it.isin == item.isin }?.figures
            val negative = data?.amounts.orEmpty().filterValues { it.isNegative() }.keys
            CandidateFacts(item.uid, data, figures?.checkedAt?.takeIf { data != null }, negative,
                mentions[item.uid].orEmpty().distinct(), verified.filterValues { it.uid == item.uid },
                issuer, issuer?.let { currentReports?.get(it) })
        }
    }
}

class CandidateInsights(
    private val store: CandidateFeeds,
    private val headlines: NewsSource,
    private val broker: PublicShareFigures,
    private val clock: Clock,
    private val reports: (Instant) -> Map<Issuer, List<FinancialObservation>>,
    private val mirror: (Headline) -> FetchedPage?,
) {
    private val retry = ConcurrentHashMap<Int, Instant>()
    @Volatile private var newsAfter = Instant.MIN
    @Volatile private var figuresAfter = Instant.MIN

    internal fun current(at: Instant, candidates: Boolean, shares: Boolean): InsightState {
        val news = if (candidates) store.news(at) else null
        val figures = if (shares) store.figures(at) else null
        val needNews = candidates && news == null
        val needData = shares && figures == null
        val excerpts = if (news == null) emptyList() else store.excerpts(at)
        return InsightState(news, figures, at, excerpts, needNews && at >= newsAfter || needData && at >= figuresAfter,
            needNews && at < newsAfter || needData && at < figuresAfter, retry, reports)
    }

    internal fun refresh(day: LocalDate, shares: Boolean) {
        val at = clock.instant()
        if (at.moscowDate() != day) return
        val budget = ResearchBudget()
        val state = current(at, true, shares)
        if (state.news == null && at >= newsAfter) {
            newsAfter = attempt {
                val page = requireNotNull(budget.query()?.page(headlines::headlines))
                val fetched = clock.instant()
                require(page.items.isNotEmpty() && fetched.moscowDate() == day)
                store.save(DailyHeadlines(fetched, page))
            }
        }
        if (shares && state.figures == null && at >= figuresAfter && !Thread.currentThread().isInterrupted) {
            figuresAfter = attempt {
                val rows = broker.publicFigures()
                val fetched = clock.instant()
                require(rows.isNotEmpty() && FinancialObservation.weekOf(at) == FinancialObservation.weekOf(fetched))
                store.save(WeeklyFigures(fetched, rows))
            }
        }
        val now = clock.instant()
        if (now.moscowDate() != day || Thread.currentThread().isInterrupted) return
        retry.entries.removeIf { it.value <= now }
        val fresh = if (state.news == null) current(now, true, false) else state
        for (item in fresh.pending) {
            if (Thread.currentThread().isInterrupted || clock.instant().moscowDate() != day) return
            val query = budget.query(candidate = true) ?: break
            val after = attempt {
                // A failed ISS identity check also blocks the website request for this ID.
                if (!fresh.has(item.id, ArticleSource.ISS))
                    save(day, item, ArticleSource.ISS, query.page { headlines.candidateArticle(item) })
                if (!fresh.has(item.id, ArticleSource.WEBSITE) && !Thread.currentThread().isInterrupted &&
                    clock.instant().moscowDate() == day) {
                    val web = query.page { mirror(item) }?.takeIf { it.url == "https://www.moex.com/n${item.id}" }
                    save(day, item, ArticleSource.WEBSITE, web?.let { Publication.candidate(it.text, it.fetchedAt) })
                }
            }
            if (after > Instant.MIN) retry[item.id] = after
        }
    }

    private fun save(day: LocalDate, item: Headline, source: ArticleSource, quote: Publication?) {
        requireNotNull(quote)
        require(quote.fetchedAt in item.publishedAt..clock.instant() && quote.fetchedAt.moscowDate() == day)
        store.save(CandidateExcerpt(item.id, source, quote))
    }

    private fun attempt(load: () -> Unit): Instant = try {
        load()
        Instant.MIN
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    } catch (_: Exception) {
        clock.instant().plusSeconds(3600)
    }
}
