package ru.enzolu.invest.digest.analysis

import java.time.Clock
import java.time.Instant
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.ConsensusForecast
import ru.enzolu.invest.domain.port.ConsensusSource
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.time.moscowDate

private val materialChange = Ratio.ofPercent("20")

internal data class FundamentalChange(val metrics: Set<Ttm>) : EventEvidence

internal class FundamentalReview(val ticker: String, val current: FundamentalSample?, val prior: FundamentalSample?) {
    val comparable = current != null && prior != null && current.figures.assetUid == prior.figures.assetUid &&
        current.figures.currency == prior.figures.currency
    val pairs = current?.figures?.amounts.orEmpty().mapNotNull { (metric, amount) ->
        val old = prior?.figures?.amounts?.get(metric) ?: return@mapNotNull null
        if (comparable) metric to (old to amount) else null
    }.toMap()
    val changes = pairs.filterValues { (old, value) ->
        (value.amount - old.amount).abs() >= old.amount.abs() * materialChange.value
    }
}

class FundamentalsMonitor(
    private val source: FundamentalsSource,
    private val history: FundamentalsHistory,
    private val clock: Clock,
    private val consensus: ConsensusSource? = null,
) {
    private val retryAfter = mutableMapOf<InstrumentUid, Instant>()

    private fun candidates(accounts: List<AccountSync>, watched: List<Watched>) = buildMap {
        for (account in accounts) for (position in account.snapshot.positions) {
            if (position.quantity.signum() == 0) continue
            val share = account.instruments[position.instrumentUid] ?: continue
            if (share.type == InstrumentType.SHARE && share.classCode == "TQBR" && share.currency == CurrencyCode.RUB)
                put(share.uid, share.ticker)
        }
        for (item in watched) if (item.board == "TQBR") putIfAbsent(item.uid, item.ticker)
    }

    @Synchronized
    fun refresh(accounts: List<AccountSync>, watched: List<Watched>): Int {
        val now = clock.instant()
        val uids = candidates(accounts, watched).keys
        val saved = history.recent(uids, now)
        val missing = uids.filter { saved[it]?.firstOrNull()?.week != FinancialObservation.weekOf(now) }
        retryAfter.entries.removeIf { it.value <= now || it.key !in uids }
        val due = missing.filterNot { it in retryAfter }.toSet()
        if (due.isEmpty()) return missing.size
        val fetched = try {
            source.load(due)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
        val consensusRows = loadConsensus(fetched.keys)
        val checked = clock.instant()
        var remaining = missing.size
        for (uid in due) {
            val data = fetched[uid]
            if (data == null) {
                retryAfter[uid] = checked.plusSeconds(3600)
            } else {
                val estimate = consensusRows[uid]?.takeIf { it.uid == uid && it.currency == data.currency }
                history.append(FundamentalSample(uid, checked, data.copy(consensus = estimate)))
                remaining--
            }
        }
        return remaining
    }

    private fun loadConsensus(uids: Set<InstrumentUid>): Map<InstrumentUid, ConsensusForecast> {
        val provider = consensus ?: return emptyMap()
        return try {
            provider.load(uids)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    internal fun events(accounts: List<AccountSync>, watched: List<Watched>, at: Instant): List<ResearchEvent> {
        val held = accounts.flatMap { it.snapshot.positions }.filter { it.quantity.signum() != 0 }
            .mapTo(mutableSetOf()) { it.instrumentUid }
        return stored(accounts, watched, at).mapNotNull { review ->
            val sample = review.current ?: return@mapNotNull null
            if (review.changes.isEmpty()) return@mapNotNull null
            ResearchEvent(sample.uid, review.ticker, sample.checkedAt.moscowDate(), Topic.FUNDAMENTALS,
                FundamentalChange(review.changes.keys), watched = sample.uid !in held)
        }
    }

    internal fun stored(accounts: List<AccountSync>, watched: List<Watched>, at: Instant): List<FundamentalReview> {
        val listings = candidates(accounts, watched)
        val saved = history.recent(listings.keys, at)
        return listings.map { (uid, ticker) ->
            val rows = saved[uid].orEmpty()
            val current = rows.firstOrNull()?.takeIf { it.week == FinancialObservation.weekOf(at) }
            FundamentalReview(ticker, current, rows.getOrNull(1))
        }.sortedWith(compareByDescending<FundamentalReview> { it.changes.isNotEmpty() }.thenBy { it.ticker })
    }
}
