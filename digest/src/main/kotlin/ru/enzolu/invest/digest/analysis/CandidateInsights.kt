package ru.enzolu.invest.digest.analysis

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.PublicShareFigures
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.WeeklyFigures
import ru.enzolu.invest.domain.time.moscowDate

internal val securityToken = Regex("""[\p{L}\p{N}_]+(?:[.-][\p{L}\p{N}_]+)*@?""")

/** Structured broker facts and reference IDs only. Headlines are untrusted presentation text. */
internal data class CandidateFacts(
    val uid: InstrumentUid, val figures: AssetFigures?, val checkedAt: Instant?, val negative: Set<Ttm>,
    val publicationIds: List<Int>,
)

internal class InsightState(
    val news: DailyHeadlines?, val figures: WeeklyFigures?, val due: Boolean, val delayed: Boolean,
) {
    val recent = news?.let { feed ->
        val first = feed.checkedAt.moscowDate().minusDays(2)
        feed.page.items.filter { it.id > 0 && it.publishedAt <= feed.checkedAt && it.publishedAt.moscowDate() >= first }
            .sortedByDescending(Headline::publishedAt)
    }.orEmpty()

    fun facts(items: List<ReviewTarget>, shares: Set<InstrumentUid>): List<CandidateFacts> {
        val codes = items.flatMap { item ->
            listOfNotNull(item.ticker.takeIf { it.length >= 3 }, item.isin.takeIf(::validIsin))
                .distinct().map { it to item.uid }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.singleOrNull() }
        val mentions = mutableMapOf<InstrumentUid, MutableList<Int>>()
        for (row in recent) {
            val matched = securityToken.findAll(row.title).mapNotNull { codes[it.value] }.toSet()
            for (uid in matched) mentions.getOrPut(uid) { mutableListOf() }.add(row.id)
        }
        return items.map { item ->
            val company = if (item.uid in shares) figures?.rows?.singleOrNull { it.uid == item.uid } else null
            val data = company?.takeIf { it.ticker == item.ticker && it.isin == item.isin }?.figures
            val negative = data?.amounts.orEmpty().filterValues { it.isNegative() }.keys
            CandidateFacts(item.uid, data, figures?.checkedAt?.takeIf { data != null }, negative, mentions[item.uid].orEmpty().distinct())
        }
    }
}

class CandidateInsights(
    private val store: CandidateFeeds,
    private val headlines: NewsSource,
    private val broker: PublicShareFigures,
    private val clock: Clock,
) {
    @Volatile private var newsAfter = Instant.MIN
    @Volatile private var figuresAfter = Instant.MIN

    internal fun current(at: Instant, candidates: Boolean, shares: Boolean): InsightState {
        val news = if (candidates) store.news(at) else null
        val figures = if (shares) store.figures(at) else null
        val needNews = candidates && news == null
        val needData = shares && figures == null
        return InsightState(news, figures, needNews && at >= newsAfter || needData && at >= figuresAfter,
            needNews && at < newsAfter || needData && at < figuresAfter)
    }

    internal fun refresh(day: LocalDate, shares: Boolean) {
        val at = clock.instant()
        if (at.moscowDate() != day) return
        val state = current(at, true, shares)
        if (state.news == null && at >= newsAfter) {
            newsAfter = attempt {
                val page = headlines.headlines()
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
