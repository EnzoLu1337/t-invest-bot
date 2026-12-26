package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import java.time.Clock
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.digest.render.summarizeCost
import ru.enzolu.invest.domain.time.moscowDate

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebCostController(private val auth: TelegramWebAppAuth, private val costs: WebCostService) {
    @GetMapping("/cost")
    fun cost(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { costs.read() }
}

data class WebCostResponse(
    val state: String,
    val requests: Int = 0,
    val successful: Int = 0,
    val failed: Int = 0,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val costUsd: String? = null,
    val unpriced: Int = 0,
    val estimated: Int = 0,
    val pending: Int = 0,
    val reviewRequests: Int = 0,
    val dailyLimit: Int? = null,
    val remaining: Int? = null,
    val message: String? = null,
)

class WebCostService(
    private val ledger: LlmLedger?,
    private val clock: Clock,
    private val dailyLimit: Int,
) {
    fun read(): WebCostResponse {
        val calls = ledger?.calls(clock.instant().moscowDate()) ?: return WebCostResponse(
            "UNAVAILABLE", dailyLimit = dailyLimit, message = "Учёт расходов ИИ недоступен",
        )
        val cost = summarizeCost(calls)
        return WebCostResponse(
            state = if (cost.unpriced > 0 || cost.pending > 0) "PARTIAL" else "FRESH",
            requests = calls.size, successful = cost.succeeded, failed = cost.failed,
            unpriced = cost.unpriced, estimated = cost.estimated, pending = cost.pending, reviewRequests = cost.reviews,
            inputTokens = calls.sumOf { it.usage?.input ?: 0 }, outputTokens = calls.sumOf { it.usage?.output ?: 0 },
            costUsd = cost.knownUsd?.toPlainString(), dailyLimit = dailyLimit, remaining = (dailyLimit - calls.size).coerceAtLeast(0),
        )
    }
}
