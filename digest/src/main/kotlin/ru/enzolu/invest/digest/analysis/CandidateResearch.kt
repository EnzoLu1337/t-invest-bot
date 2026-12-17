package ru.enzolu.invest.digest.analysis

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.BondScreen
import ru.enzolu.invest.domain.port.CandidateBoard
import ru.enzolu.invest.domain.port.CandidateReview
import ru.enzolu.invest.domain.port.CandidateReviews
import ru.enzolu.invest.domain.port.Exclusion
import ru.enzolu.invest.domain.port.FundScreen
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.time.moscowDate

internal data class ReviewTarget(val uid: InstrumentUid, val ticker: String, val isin: String,
    val board: String, val maturity: LocalDate? = null)

internal fun targets(shares: ShareScreen?, bonds: BondScreen?, funds: FundScreen?) = buildList {
    shares?.candidates?.forEach { add(ReviewTarget(it.uid, it.ticker, it.isin, "TQBR")) }
    bonds?.candidates?.forEach { add(ReviewTarget(it.uid, it.ticker, it.isin, it.board, it.maturity)) }
    funds?.candidates?.forEach { with(it.listing) { add(ReviewTarget(uid, ticker, isin, "TQBR")) } }
}

internal class ReviewState(val day: LocalDate, private val rows: List<CandidateReview>) {
    val previous = MarketCalendar.previousTradingDay(day)

    fun excluded(uid: InstrumentUid, isin: String) = rows.any {
        it.reason != null && (it.uid == uid || it.quote.isin == isin)
    }

    fun match(item: ReviewTarget) = rows.singleOrNull { row ->
        row.uid == item.uid && row.quote.ticker == item.ticker && row.quote.board == item.board &&
            row.quote.isin == item.isin && row.quote.maturity == item.maturity &&
            (row.reason != null || row.quote.previous == previous)
    }

    fun missing(items: List<ReviewTarget>) = items.filterNot { excluded(it.uid, it.isin) || match(it) != null }
}

class CandidateResearch(private val store: CandidateReviews, private val source: CandidateBoard, private val clock: Clock) {
    internal fun current(now: Instant): ReviewState {
        val day = now.moscowDate()
        return ReviewState(day, store.current(day).filter { it.checkedAt <= now })
    }

    /** At most one page per market. Failures count, and never imply an exclusion. */
    internal fun refresh(day: LocalDate, items: List<ReviewTarget>, cooldownDays: Int): Boolean {
        val state = current(clock.instant())
        if (state.day != day) return false
        var complete = true
        val groups = state.missing(items).groupBy { requireNotNull(MoexMarket.ofBoard(it.board)) }
        for ((market, pending) in groups) {
            if (Thread.currentThread().isInterrupted) return false
            val rows = try {
                source.rows(market)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            } catch (_: Exception) {
                complete = false
                continue
            }
            val fetched = clock.instant()
            if (fetched.moscowDate() != day) return false
            for (item in pending) {
                val quote = rows.singleOrNull { it.board == item.board && it.ticker == item.ticker }
                if (quote == null || quote.isin != item.isin || quote.previous != state.previous ||
                    quote.maturity != item.maturity || item.maturity != null && quote.faceUnit == null) {
                    complete = false
                    continue
                }
                val reason = when {
                    quote.currency !in RUB -> Exclusion.NON_RUB_SETTLEMENT
                    quote.faceUnit != null && quote.faceUnit !in RUB -> Exclusion.NON_RUB_NOMINAL
                    quote.maturity?.let { it <= day } == true -> Exclusion.MATURED
                    else -> null
                }
                val until = reason?.let { day.plusDays(cooldownDays.toLong()) }
                store.save(CandidateReview(item.uid, fetched, quote, reason, until))
            }
        }
        return complete
    }

    private companion object {
        val RUB = setOf("SUR", "RUB")
    }
}
