package ru.enzolu.invest.llm

import java.time.Clock
import okhttp3.Response
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import tools.jackson.databind.JsonNode

class CallMeter(private val ledger: LlmLedger, private val clock: Clock, private val limit: Int, prices: String = "") {
    private val rates = ModelPrices(prices)
    init { require(limit >= 0) }

    internal fun <T> measure(task: LlmTask, model: String?, send: (Measurement) -> T): T {
        val id = try {
            ledger.reserve(clock.instant(), task, model, limit)
        } catch (_: Exception) {
            throw OmniRouteCallException(NoCommentary.LEDGER_UNAVAILABLE)
        } ?: throw OmniRouteCallException(NoCommentary.DAILY_LIMIT)
        val measurement = Measurement()
        var completed = false
        try {
            return send(measurement).also { completed = true }
        } finally {
            try {
                ledger.finish(id, rates.apply(model, measurement.usage.copy(successful = completed)))
            } catch (_: Exception) {
                // Keep the reservation with an unknown outcome. Never retry a paid request.
            }
        }
    }
}

internal class Measurement {
    @Volatile var usage = LlmUsage(false)
        private set

    fun headers(response: Response) {
        val raw = response.headers("X-OmniRoute-Response-Cost").singleOrNull() ?: return
        val cost = raw.takeIf { it.length <= 40 }?.toBigDecimalOrNull()
            ?.takeIf { it.signum() >= 0 && it.scale() in -11..12 && it.precision() - it.scale() <= 12 }
        usage = usage.copy(costUsd = cost)
    }

    fun tokens(node: JsonNode?) {
        fun JsonNode?.count(key: String) = this?.get(key)?.takeIf { it.isIntegralNumber }
            ?.asString()?.toIntOrNull()?.takeIf { it >= 0 }
        val input = node.count("prompt_tokens")
        val cached = node?.get("prompt_tokens_details").count("cached_tokens")
        usage = usage.copy(input = input, output = node.count("completion_tokens"),
            cached = cached?.takeIf { input != null && it <= input })
    }
}

internal fun <T : Any> CallMeter?.track(task: LlmTask, model: String?, send: (Measurement) -> T): T =
    if (this == null) send(Measurement()) else measure(task, model, send)
