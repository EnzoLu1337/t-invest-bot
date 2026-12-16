package ru.enzolu.invest.storage.instrument

import java.sql.Types
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

@Repository
class JdbcWatchlist(private val jdbc: JdbcClient) : Watchlist {
    override fun entries(): List<Watched> =
        jdbc.sql("select uid, ticker, board, isin from watchlist order by added_at, ticker, board")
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
}
