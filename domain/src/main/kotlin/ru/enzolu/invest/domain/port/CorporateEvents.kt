package ru.enzolu.invest.domain.port

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow

class CorporateSourceException(val failure: CorporateFailure) : RuntimeException(failure.name)

interface CorporateEventsSource {
    fun dividends(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<DividendRow>
    fun reports(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<ReportRow>
}

interface CorporateEventsRepository {
    fun append(check: CorporateCheck)
    fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>>
    fun pending(asOf: Instant): Map<InstrumentUid, LocalDate>
}
