package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.time.moscowDate

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebCostController(private val auth: TelegramWebAppAuth, private val ledger: ObjectProvider<LlmLedger>, private val clock: Clock) {
    @GetMapping("/cost")
    fun cost(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) {
        val calls = ledger.getIfAvailable()?.calls(clock.instant().moscowDate()) ?: return@authResponse WebUnavailableResponse("UNAVAILABLE", "Локальный AI ledger не содержит данных")
        mapOf("state" to "FRESH", "requests" to calls.size, "inputTokens" to calls.sumOf { it.usage?.input ?: 0 }, "outputTokens" to calls.sumOf { it.usage?.output ?: 0 }, "costUsd" to calls.mapNotNull { it.usage?.costUsd }.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add).toPlainString())
    }
}
