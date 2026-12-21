package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebDividendController(private val auth: TelegramWebAppAuth) {
    @GetMapping("/dividends")
    fun dividends(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestParam(required = false) from: String?, @RequestParam(required = false) through: String?, @RequestParam(defaultValue = "summary") view: String): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (!validRange(from, through) || view !in setOf("summary", "details", "history", "days", "months")) return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(WebUnavailableResponse(message = "Сохранённые выплаты отсутствуют", items = emptyList()))
    }
}
