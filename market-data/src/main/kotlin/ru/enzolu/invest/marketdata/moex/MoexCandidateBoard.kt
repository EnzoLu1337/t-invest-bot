package ru.enzolu.invest.marketdata.moex

import java.util.Currency
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.BoardQuote
import ru.enzolu.invest.domain.port.CandidateBoard

class MoexCandidateBoard(builder: RestClient.Builder, baseUrl: String) : CandidateBoard {
    private val rest = builder.baseUrl(baseUrl).build()

    override fun rows(market: MoexMarket): List<BoardQuote> {
        val bonds = market == MoexMarket.BONDS
        val path = when (market) {
            MoexMarket.SHARES -> "shares/boards/TQBR"
            MoexMarket.BONDS -> "bonds"
            else -> error("Unsupported candidate market")
        }
        val fields = "SECID,BOARDID,ISIN,STATUS,PREVDATE,PREVPRICE,LOTSIZE,LISTLEVEL,CURRENCYID" +
            if (bonds) ",MATDATE,FACEUNIT" else ""
        val body = rest.get().uri("/iss/engines/stock/markets/$path/securities.json" +
            "?iss.meta=off&iss.only=securities&securities.columns=$fields").exchange { _, response ->
            require(response.statusCode.value() == 200)
            val bytes = response.body.readNBytes(2_000_001)
            require(bytes.size <= 2_000_000)
            bytes.decodeToString(throwOnInvalidSequence = true)
        }
        val table = IssTable.parse(requireNotNull(body)).getValue("securities")
        require(table.hasColumns(fields.split(',')))
        val boards = if (bonds) setOf("TQOB", "TQCB") else setOf("TQBR")
        return table.rows.groupBy { table.string(it, "BOARDID") to table.string(it, "SECID") }
            .mapNotNull { (key, rows) ->
                val row = rows.singleOrNull() ?: return@mapNotNull null
                val board = key.first ?: return@mapNotNull null
                val code = key.second ?: return@mapNotNull null
                if (board !in boards) return@mapNotNull null
                if (table.string(row, "STATUS") != "A") return@mapNotNull null
                try {
                    val isin = requireNotNull(table.string(row, "ISIN"))
                    require(validIsin(isin))
                    BoardQuote(board, code, isin, requireNotNull(table.date(row, "PREVDATE")),
                        requireNotNull(table.decimal(row, "PREVPRICE")).also { require(it.signum() > 0) },
                        requireNotNull(table.int(row, "LOTSIZE")).also { require(it > 0) },
                        requireNotNull(table.int(row, "LISTLEVEL")).also { require(it in 1..3) },
                        currency(table.string(row, "CURRENCYID")),
                        if (bonds) requireNotNull(table.date(row, "MATDATE")) else null,
                        if (bonds) currency(table.string(row, "FACEUNIT")) else null)
                } catch (_: RuntimeException) {
                    null
                }
            }
    }

    private fun currency(code: String?): String {
        if (code == "SUR") return code
        val currency = Currency.getInstance(requireNotNull(code))
        require(currency.defaultFractionDigits >= 0)
        return currency.currencyCode
    }
}
