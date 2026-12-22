package ru.enzolu.invest.config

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

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebDividendController(private val auth: TelegramWebAppAuth, private val source: WebCorporateCalendarSource) {
    @GetMapping("/dividends")
    fun dividends(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestParam(required = false) from: String?, @RequestParam(required = false) through: String?, @RequestParam(defaultValue = "summary") view: String = "summary", @RequestParam(required = false) account: String? = null, @RequestParam(required = false) instrument: String? = null, @RequestParam(required = false) assetClass: String? = null, @RequestParam(required = false) status: String? = null): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (!validRange(from, through) || view !in setOf("summary", "details", "history", "days", "months")) return ResponseEntity.badRequest().build()
        val page = when (view) {
            "details" -> ru.enzolu.invest.digest.corporate.CalendarPage.DIVIDEND_DETAILS
            "history" -> ru.enzolu.invest.digest.corporate.CalendarPage.DIVIDEND_HISTORY
            else -> ru.enzolu.invest.digest.corporate.CalendarPage.DIVIDENDS
        }
        return ResponseEntity.ok(source.read(page, from?.let(LocalDate::parse), through?.let(LocalDate::parse)).filtered(account, instrument, assetClass, status))
    }
}
