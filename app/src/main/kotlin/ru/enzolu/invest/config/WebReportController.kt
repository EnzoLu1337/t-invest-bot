package ru.enzolu.invest.config

import java.time.Clock
import java.time.LocalDate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import ru.enzolu.invest.domain.time.MOSCOW

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebReportController(
    private val auth: TelegramWebAppAuth,
    private val income: WebIncomeSource,
    private val evaluation: WebEvaluationSource,
    private val clock: Clock,
) {
    @GetMapping("/income")
    fun income(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) through: String?,
    ): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val parsed = parseRange(from, through) ?: return ResponseEntity.badRequest().build()
        return safely { income.read(parsed.first, parsed.second) }
    }

    @GetMapping("/evaluation")
    fun evaluation(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) days: String?,
    ): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val parsed = days?.toLongOrNull()?.takeIf { it in 1..3650 } ?: if (days == null) 365L else null
        return parsed?.let { safely { evaluation.read(it) } } ?: ResponseEntity.badRequest().build()
    }

    private fun authenticated(initData: String?) = initData != null && auth.authenticate(initData) != null

    private fun parseRange(from: String?, through: String?): Pair<LocalDate?, LocalDate>? = try {
        val end = through?.let(LocalDate::parse) ?: clock.instant().atZone(MOSCOW).toLocalDate()
        val start = from?.let(LocalDate::parse)
        if (start != null && start > end) null else start to end
    } catch (_: RuntimeException) {
        null
    }

    private fun safely(block: () -> Any): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (_: RuntimeException) {
        ResponseEntity.internalServerError().build()
    }
}

fun interface WebIncomeSource {
    fun read(from: LocalDate?, through: LocalDate): WebIncomeResponse
}

fun interface WebEvaluationSource {
    fun read(days: Long): WebEvaluationResponse
}

data class WebIncomeResponse(val from: String, val through: String, val accounts: List<WebIncomeAccount>)

data class WebIncomeAccount(
    val name: String,
    val takenAt: String?,
    val availableThrough: String?,
    val complete: Boolean,
    val currencies: List<WebIncomeCurrency>,
)

data class WebIncomeCurrency(
    val currency: String,
    val dividends: String,
    val coupons: String,
    val taxes: String,
    val fees: String,
    val realized: String?,
    val unrealized: String?,
    val total: String?,
)

data class WebEvaluationResponse(
    val from: String,
    val through: String,
    val total: Int,
    val ready: Int,
    val pending: Int,
    val insufficientData: Int,
    val triggered: Int,
    val forecastExcess: String?,
    val signalExcess: String?,
    val missingInstruments: Int,
    val missingBars: Int,
    val shadowOrders: WebShadowExecution,
)

data class WebShadowExecution(
    val orders: Int,
    val planned: Int,
    val filled: Int,
    val partial: Int,
    val rejected: Int,
    val unknown: Int,
    val averageFillRatio: String?,
    val averageAdverseSlippage: String?,
)
