package ru.enzolu.invest.llm

import java.math.BigDecimal
import ru.enzolu.invest.domain.port.LlmUsage

/** Exact configured route names. Prices are USD per million tokens. */
internal class ModelPrices(config: String) {
    private class Price(val input: BigDecimal, val output: BigDecimal, val cached: BigDecimal?)
    private val rates = buildMap {
        if (config.isBlank()) return@buildMap
        for (entry in config.split(';')) {
            val name = entry.substringBefore('=').trim()
            require(name.isNotEmpty() && name !in this)
            val fields = entry.substringAfter('=', "").split(',')
            require(fields.size in 2..3)
            val values = fields.map {
                val value = it.trim()
                require(value.matches(Regex("""[0-9]{1,6}(?:\.[0-9]{1,6})?""")))
                value.toBigDecimal()
            }
            put(name, Price(values[0], values[1], values.getOrNull(2)))
        }
    }

    fun apply(model: String?, usage: LlmUsage): LlmUsage {
        if (usage.costUsd != null || model == null) return usage
        val rate = rates[model] ?: return usage
        val input = usage.input ?: return usage
        val output = usage.output ?: return usage
        val cached = if (rate.cached == null) 0 else usage.cached ?: return usage
        val amount = rate.input * (input - cached).toBigDecimal() + rate.output * output.toBigDecimal() +
            (rate.cached ?: BigDecimal.ZERO) * cached.toBigDecimal()
        return usage.copy(costUsd = amount.movePointLeft(6).stripTrailingZeros(), estimated = true)
    }
}
