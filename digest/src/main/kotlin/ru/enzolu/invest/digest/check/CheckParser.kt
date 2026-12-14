package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.util.Locale
import ru.enzolu.invest.domain.policy.TradeSide

object CheckParser {
    private val tickerPattern = Regex("[A-Z0-9][A-Z0-9._-]*@?")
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
        val ticker = ticker(parts[1]) ?: return null
        val lots = lots(parts[2]) ?: return null
        val price = if (parts.size == 4) price(parts[3]) ?: return null else null
        return CheckRequest(side, ticker, lots, price)
    }

    fun ticker(input: String): String? = input.uppercase(Locale.ROOT).takeIf(tickerPattern::matches)

    fun lots(input: String): Int? = input.takeIf(lotsPattern::matches)?.toIntOrNull()?.takeIf { it > 0 }

    fun price(input: String): BigDecimal? = input.takeIf(pricePattern::matches)?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
}
