package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.util.Locale
import ru.enzolu.invest.domain.policy.TradeSide

object CheckParser {
    private val tickerPattern = Regex("[A-Z0-9][A-Z0-9._-]*")
    private val lotsPattern = Regex("[0-9]+")
    private val pricePattern = Regex("[0-9]+(?:\\.[0-9]+)?")

    fun parse(args: String): CheckRequest? {
        val parts = args.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (parts.size !in 3..4) return null
        val side = when (parts[0].lowercase(Locale.ROOT)) {
            "buy", "купить" -> TradeSide.BUY
            "sell", "продать" -> TradeSide.SELL
            else -> return null
        }
        val ticker = parts[1].uppercase(Locale.ROOT)
        if (!tickerPattern.matches(ticker)) return null
        if (!lotsPattern.matches(parts[2])) return null
        val lots = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val price = if (parts.size == 4) {
            if (!pricePattern.matches(parts[3])) return null
            runCatching { BigDecimal(parts[3]) }.getOrNull()?.takeIf { it.signum() > 0 } ?: return null
        } else null
        return CheckRequest(side, ticker, lots, price)
    }
}
