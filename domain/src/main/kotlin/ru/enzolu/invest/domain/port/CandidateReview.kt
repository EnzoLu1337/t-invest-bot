package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.MoexMarket

/** Only fixed market feeds cross this boundary. Match private candidate identities locally. */
fun interface CandidateBoard {
    fun rows(market: MoexMarket): List<BoardQuote>
}

data class BoardQuote(
    val board: String, val ticker: String, val isin: String, val previous: LocalDate,
    val price: BigDecimal, val lot: Int, val level: Int, val currency: String,
    val maturity: LocalDate? = null, val faceUnit: String? = null,
)

enum class Exclusion { NON_RUB_SETTLEMENT, NON_RUB_NOMINAL, MATURED }

data class CandidateReview(
    val uid: InstrumentUid, val checkedAt: Instant, val quote: BoardQuote,
    val reason: Exclusion?, val cooldownUntil: LocalDate?,
)

interface CandidateReviews {
    fun save(review: CandidateReview): Boolean
    fun current(day: LocalDate): List<CandidateReview>
}
