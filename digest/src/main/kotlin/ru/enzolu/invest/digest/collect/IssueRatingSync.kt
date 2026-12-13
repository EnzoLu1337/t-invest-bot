package ru.enzolu.invest.digest.collect

import java.time.Clock
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

internal fun AccountSync.heldIssues(): Map<InstrumentUid, String> {
    if (!account.active || account.kind != AccountKind.REAL || account.brokerType == BrokerAccountType.DFA) return emptyMap()
    return buildMap {
        for (position in snapshot.positions) {
            val instrument = instruments[position.instrumentUid] ?: continue
            if (position.quantity.signum() == 0 || instrument.type != InstrumentType.BOND ||
                instrument.classCode == "TQOB" || instrument.sector == "government") continue
            val isin = instrument.isin ?: continue
            if (validIsin(isin)) put(instrument.uid, isin)
        }
    }
}

class IssueRatingSync(
    private val source: IssueRatingSource,
    private val repository: IssueRatingRepository,
    private val clock: Clock,
) {
    /** One check per issue per Moscow date. Rotate the bounded batch by least recent attempt. */
    fun refresh(accounts: List<AccountSync>): Int {
        val now = clock.instant()
        val today = now.moscowDate()
        val isins = accounts.flatMap { it.heldIssues().values }.toSortedSet()
        val last = repository.latest(isins, now)
        val pending = isins.filter { last[it]?.checkedAt?.moscowDate() != today }
            .sortedBy { last[it]?.checkedAt }.take(10)
        var failed = 0
        for (isin in pending) {
            if (Thread.currentThread().isInterrupted || clock.instant().moscowDate() != today) break
            val rows = try {
                source.search(isin, today)
            } catch (_: MarketDataException) {
                failed++
                null
            }
            repository.append(RatingCheck(isin, clock.instant(), rows))
        }
        return failed
    }
}
