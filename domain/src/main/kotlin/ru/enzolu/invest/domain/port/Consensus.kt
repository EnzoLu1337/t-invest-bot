package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode

/** Broker-provided analyst consensus. It is an estimate and never trading evidence by itself. */
data class ConsensusForecast(
    val uid: InstrumentUid,
    val createdAt: Instant,
    val prognosisDate: LocalDate,
    val currency: CurrencyCode,
    val targetPrice: BigDecimal?,
    val targetLow: BigDecimal?,
    val targetHigh: BigDecimal?,
    val buy: Int,
    val hold: Int,
    val sell: Int,
    val consensus: Int,
) {
    init {
        require(uid.value.isNotBlank())
        require(listOf(targetPrice, targetLow, targetHigh).filterNotNull().all { it.signum() > 0 })
        require(targetLow == null || targetHigh == null || targetLow <= targetHigh)
        require(buy >= 0 && hold >= 0 && sell >= 0 && consensus >= 0)
    }
}

fun interface ConsensusSource {
    fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, ConsensusForecast>
}
