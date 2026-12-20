package ru.enzolu.invest.storage.instrument

import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchOrigin
import ru.enzolu.invest.domain.port.WatchStatus

@Repository
class JdbcWatchlist(private val jdbc: JdbcClient) : Watchlist {
    override fun entries(): List<Watched> =
        jdbc.sql("select uid, ticker, board, isin from watchlist where status = 'WATCHED' order by added_at, ticker, board")
            .query { row, _ ->
                Watched(InstrumentUid(row.getString("uid")), row.getString("ticker"), row.getString("board"), row.getString("isin"))
            }.list()

    @Transactional
    override fun add(item: Watched): Boolean =
        jdbc.sql("insert into watchlist(uid, ticker, board, isin) values (:uid, :ticker, :board, :isin) on conflict do nothing")
            .param("uid", item.uid.value).param("ticker", item.ticker).param("board", item.board)
            .param("isin", item.isin, Types.VARCHAR).update() == 1

    @Transactional
    override fun remove(uid: InstrumentUid): Boolean =
        jdbc.sql("delete from watchlist where uid = :uid").param("uid", uid.value).update() == 1

    override fun candidates(): List<WatchCandidate> = jdbc.sql("""
        select uid, ticker, board, isin, origin, bucket, need, score, score_breakdown::text,
               status, reason, added_at, last_screened_at, last_researched_at, cooldown_until
        from watchlist
        order by added_at, ticker, board
    """.trimIndent()).query { rs, _ -> rs.toCandidate() }.list()

    @Transactional
    override fun saveCandidate(item: WatchCandidate): Boolean = jdbc.sql("""
        insert into watchlist(uid, ticker, board, isin, origin, bucket, need, score, score_breakdown,
            status, reason, added_at, last_screened_at, last_researched_at, cooldown_until)
        values (:uid, :ticker, :board, :isin, 'SCREEN', :bucket, :need, :score, cast(:breakdown as jsonb),
            'CANDIDATE', :reason, coalesce(:added, now()), :screened, :researched, null)
        on conflict (uid) do update set
            ticker = excluded.ticker,
            board = excluded.board,
            isin = excluded.isin,
            bucket = excluded.bucket,
            need = excluded.need,
            score = excluded.score,
            score_breakdown = excluded.score_breakdown,
            last_screened_at = excluded.last_screened_at
        where watchlist.origin = 'SCREEN' and watchlist.status = 'CANDIDATE'
    """.trimIndent())
        .param("uid", item.uid.value).param("ticker", item.ticker).param("board", item.board)
        .param("isin", item.isin, Types.VARCHAR).param("bucket", item.bucket).param("need", item.need)
        .param("score", item.score).param("breakdown", item.scoreBreakdown)
        .param("reason", item.reason, Types.VARCHAR).param("added", item.addedAt?.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("screened", item.lastScreenedAt?.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("researched", item.lastResearchedAt?.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .update() == 1

    @Transactional
    override fun updateCandidate(
        uid: InstrumentUid,
        status: WatchStatus,
        reason: String?,
        researchedAt: Instant?,
        cooldownUntil: LocalDate?,
    ): Boolean = jdbc.sql("""
        update watchlist
        set status = :status, reason = :reason, last_researched_at = coalesce(:researched, last_researched_at),
            cooldown_until = :cooldown
        where uid = :uid and origin = 'SCREEN'
    """.trimIndent()).param("uid", uid.value).param("status", status.name)
        .param("reason", reason, Types.VARCHAR)
        .param("researched", researchedAt?.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .param("cooldown", cooldownUntil, Types.DATE).update() == 1

    private fun java.sql.ResultSet.toCandidate() = WatchCandidate(
        uid = InstrumentUid(getString("uid")), ticker = getString("ticker"), board = getString("board"),
        isin = getString("isin"), origin = WatchOrigin.valueOf(getString("origin")),
        bucket = getString("bucket"), need = getString("need"), score = getInt("score"),
        scoreBreakdown = getString("score_breakdown"), status = WatchStatus.valueOf(getString("status")),
        reason = getString("reason"), addedAt = getTimestamp("added_at")?.toInstant(),
        lastScreenedAt = getTimestamp("last_screened_at")?.toInstant(),
        lastResearchedAt = getTimestamp("last_researched_at")?.toInstant(),
        cooldownUntil = getObject("cooldown_until", LocalDate::class.java),
    )
}
