package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.RatingLookupException
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

private fun Instrument.corporateIsin(): String? = isin?.takeIf {
    type == InstrumentType.BOND && classCode != "TQOB" && sector != "government" && validIsin(it)
}

internal fun AccountSync.heldIssues(): Map<InstrumentUid, String> {
    if (!account.active || account.kind != AccountKind.REAL || account.brokerType == BrokerAccountType.DFA) return emptyMap()
    return buildMap {
        for (position in snapshot.positions) {
            if (position.quantity.signum() == 0) continue
            val instrument = instruments[position.instrumentUid] ?: continue
            instrument.corporateIsin()?.let { put(instrument.uid, it) }
        }
    }
}

class IssueRatingSync(
    private val source: IssueRatingSource,
    private val repository: IssueRatingRepository,
    private val clock: Clock,
) {
    fun refreshCandidate(instrument: Instrument) {
        instrument.corporateIsin()?.let { refreshOne(it, clock.instant().moscowDate()) }
    }

    fun refresh(accounts: List<AccountSync>): Map<RatingStage, Int> {
        val now = clock.instant()
        val today = now.moscowDate()
        val isins = accounts.flatMap { it.heldIssues().values }.toSortedSet()
        val last = repository.latest(isins, now)
        val pending = isins.filter { last[it]?.checkedAt?.moscowDate() != today }
            .sortedBy { last[it]?.checkedAt }.take(10)
        return pending.mapNotNull { refreshOne(it, today) }.groupingBy { it }.eachCount()
    }

    // One shared browser for scheduled collection and /check. Recheck the daily gate under the lock.
    @Synchronized
    internal fun refreshOne(isin: String, today: LocalDate): RatingStage? {
        val now = clock.instant()
        if (Thread.currentThread().isInterrupted || now.moscowDate() != today) return null
        val last = repository.latest(setOf(isin), now)[isin]
        if (last?.checkedAt?.moscowDate() == today) return null
        val rows = try {
            source.search(isin, today).map { it.copy(confirmedAt = null) }
        } catch (e: MarketDataException) {
            repository.append(RatingCheck(isin, clock.instant(), null))
            return (e as? RatingLookupException)?.stage ?: RatingStage.SEARCH_FAILED
        }
        val observation = RatingCheck(isin, clock.instant(), rows)
        val agencyDate = observation.checkedAt.moscowDate()
        val candidate = observation.latestAssignment()
        var stage = if (rows.isEmpty()) RatingStage.NO_RATING else RatingStage.INFORMATIONAL
        val proof = if (candidate == null) null else {
            val previous = last?.confirmedAssignment(last.checkedAt)
            when {
                previous != null && previous.copy(confirmedAt = null) == candidate &&
                    requireNotNull(previous.confirmedAt).moscowDate() > agencyDate.minusDays(90) -> previous.confirmedAt
                Thread.currentThread().isInterrupted -> null
                !repository.reserveAgencyQuery(agencyDate.with(DayOfWeek.MONDAY)) -> {
                    stage = RatingStage.AGENCY_BUDGET
                    null
                }
                else -> try {
                    if (source.confirm(isin, candidate)) clock.instant() else {
                        stage = RatingStage.AGENCY_MISMATCH
                        null
                    }
                } catch (_: MarketDataException) {
                    stage = RatingStage.AGENCY_UNAVAILABLE
                    null
                }
            }
        }
        val verified = if (proof == null) rows else rows.map { if (it == candidate) it.copy(confirmedAt = proof) else it }
        repository.append(RatingCheck(isin, clock.instant(), verified))
        return if (proof != null) RatingStage.CONFIRMED else stage
    }
}
