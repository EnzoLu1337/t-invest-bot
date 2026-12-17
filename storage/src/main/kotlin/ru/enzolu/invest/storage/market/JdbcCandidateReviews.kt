package ru.enzolu.invest.storage.market

import java.sql.Timestamp
import java.sql.Types
import java.time.LocalDate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.BoardQuote
import ru.enzolu.invest.domain.port.CandidateReview
import ru.enzolu.invest.domain.port.CandidateReviews
import ru.enzolu.invest.domain.port.Exclusion
import ru.enzolu.invest.domain.time.moscowDate

@Repository
class JdbcCandidateReviews(private val jdbc: JdbcClient) : CandidateReviews {
    override fun save(review: CandidateReview): Boolean = with(review.quote) {
        jdbc.sql("""
            insert into candidate_review (instrument_uid, checked_on, checked_at, board, ticker, isin,
                previous_date, previous_price, lot_size, listing_level, currency, maturity, face_unit, reason, cooldown_until)
            values (:uid, :day, :at, :board, :ticker, :isin, :previous, :price, :lot, :level,
                :currency, :maturity, :unit, :reason, :until)
            on conflict (checked_on, instrument_uid) do nothing
        """.trimIndent()).param("uid", review.uid.value).param("day", review.checkedAt.moscowDate())
            .param("at", Timestamp.from(review.checkedAt)).param("board", board).param("ticker", ticker)
            .param("isin", isin).param("previous", previous).param("price", price).param("lot", lot)
            .param("level", level).param("currency", currency).param("maturity", maturity, Types.DATE)
            .param("unit", faceUnit, Types.VARCHAR).param("reason", review.reason?.name, Types.VARCHAR)
            .param("until", review.cooldownUntil, Types.DATE).update() == 1
    }

    override fun current(day: LocalDate): List<CandidateReview> = jdbc.sql("""
        select * from candidate_review where checked_on = :day or (checked_on < :day and cooldown_until > :day)
    """.trimIndent()).param("day", day).query { rs, _ ->
        val quote = BoardQuote(rs.getString("board"), rs.getString("ticker"), rs.getString("isin"),
            rs.getObject("previous_date", LocalDate::class.java), rs.getBigDecimal("previous_price"),
            rs.getInt("lot_size"), rs.getInt("listing_level"), rs.getString("currency"),
            rs.getObject("maturity", LocalDate::class.java), rs.getString("face_unit"))
        CandidateReview(InstrumentUid(rs.getString("instrument_uid")), rs.getTimestamp("checked_at").toInstant(),
            quote, rs.getString("reason")?.let(Exclusion::valueOf), rs.getObject("cooldown_until", LocalDate::class.java))
    }.list()
}
