package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult
import ru.enzolu.invest.digest.check.CheckService
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebCheckController(
    private val auth: TelegramWebAppAuth,
    private val suggestionsSource: WebCheckSuggestionsSource,
    private val checkSource: WebCheckExecutionSource,
) {
    @GetMapping("/check/suggestions")
    fun suggestions(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(suggestionsSource.suggestions())
    }

    @PostMapping("/check")
    fun check(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestBody request: WebCheckRequest,
    ): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val side = request.side.toTradeSide() ?: return ResponseEntity.badRequest().build()
        val ticker = request.ticker.trim().takeIf { it.length in 1..64 && it.all { char -> char.isLetterOrDigit() || char in ".-_@" } }
            ?: return ResponseEntity.badRequest().build()
        val lots = request.lots.toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return ResponseEntity.badRequest().build()
        val account = request.account?.trim()?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,32}")) }
        if (request.account != null && account == null) return ResponseEntity.badRequest().build()
        val price = request.price?.trim()?.takeIf(String::isNotBlank)?.let {
            it.toBigDecimalOrNull()?.takeIf { value -> value.signum() > 0 && value.scale() <= 9 }
        }
        if (request.price != null && price == null) return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(checkSource.check(WebCheckRequest(side.name, ticker, lots.toString(), price?.toPlainString(), account)))
    }

    private fun authenticated(initData: String?) = initData != null && auth.authenticate(initData) != null
}

fun interface WebCheckSuggestionsSource {
    fun suggestions(): List<WebCheckSuggestion>
}

fun interface WebCheckExecutionSource { fun check(request: WebCheckRequest): WebCheckResponse }

data class WebCheckRequest(
    val side: String,
    val ticker: String,
    val lots: String,
    val price: String?,
    val account: String? = null,
)

data class WebCheckSuggestion(val ticker: String, val assetClass: String, val lot: Int, val currency: String)

data class WebCheckResponse(
    val state: String,
    val message: String,
    val submitted: Boolean,
    val ticker: String? = null,
    val side: String? = null,
    val requestedLots: Int? = null,
    val allowedLots: Int? = null,
    val price: String? = null,
    val amountRub: String? = null,
    val policyStatus: String? = null,
    val constraints: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val account: String? = null,
)

fun checkWebSuggestionsSource(service: CheckService): WebCheckSuggestionsSource = WebCheckSuggestionsSource {
    service.suggestions().map {
        WebCheckSuggestion(it.ticker, it.type.name, it.lot, it.currency.code)
    }
}

fun checkWebExecutionSource(service: CheckService): WebCheckExecutionSource = WebCheckExecutionSource { request ->
        val side = request.side.toTradeSide()
        if (side == null) WebCheckResponse("REJECTED", "Неизвестное действие", false) else {
            val result = service.check(CheckRequest(
                side = side,
                ticker = request.ticker,
                lots = request.lots.toInt(),
                price = request.price?.toBigDecimalOrNull(),
                expectedAccount = request.account,
            ))
            when (result) {
            is CheckResult.Rejected -> WebCheckResponse("REJECTED", result.reason, false)
            is CheckResult.Done -> {
                val outcome = result.result.outcomes.single()
                WebCheckResponse(
                    state = outcome.status.name,
                    message = when (outcome.status.name) {
                        "ACCEPTED" -> "План допустим по проверенным правилам политики"
                        "REDUCED" -> "Политика допускает меньший объём"
                        else -> "План заблокирован политикой"
                    },
                    submitted = false,
                    ticker = result.instrument.ticker,
                    side = outcome.trade.side.name,
                    requestedLots = outcome.trade.lots,
                    allowedLots = outcome.lots,
                    price = result.priceUsed.toPlainString(),
                    amountRub = outcome.amountRub.toPlainString(),
                    policyStatus = result.policyStatus.name,
                    constraints = result.context?.inspection?.requested.orEmpty().filter { it.breached }.map { it.key?.name ?: it.rule?.name ?: "LIMIT" },
                    notes = outcome.notes.map { it::class.simpleName ?: "POLICY_NOTE" },
                    account = result.account.name,
                )
            }
        }
    }
    }

private fun String.toTradeSide(): TradeSide? = when (trim().uppercase()) {
    "BUY", "КУПИТЬ", "ПОКУПКА" -> TradeSide.BUY
    "SELL", "ПРОДАТЬ", "ПРОДАЖА" -> TradeSide.SELL
    else -> null
}
