package ru.enzolu.invest.domain.market

/** MOEX ISS stock-engine markets the bot reads history from; [path] is the ISS URL segment. */
enum class MoexMarket(val path: String, val unit: QuoteUnit) {
    SHARES("shares", QuoteUnit.CURRENCY),
    BONDS("bonds", QuoteUnit.PERCENT_OF_NOMINAL),
    INDEX("index", QuoteUnit.POINTS),
    ;

    companion object {
        private val BOARDS = mapOf(
            "TQBR" to SHARES, "TQTF" to SHARES,
            "TQOB" to BONDS, "TQCB" to BONDS, "TQIR" to BONDS,
            "SNDX" to INDEX, "RTSI" to INDEX,
        )
        fun ofBoard(board: String): MoexMarket? = BOARDS[board]
    }
}
