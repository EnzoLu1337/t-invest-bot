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
class WebCalendarController(private val auth: TelegramWebAppAuth, private val source: WebCorporateCalendarSource) {
    @GetMapping("/calendar")
    fun calendar(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestParam(required = false) from: String?, @RequestParam(required = false) through: String?, @RequestParam(required = false) account: String? = null, @RequestParam(required = false) instrument: String? = null, @RequestParam(required = false) assetClass: String? = null, @RequestParam(required = false) status: String? = null): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (!validRange(from, through)) return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(source.read(ru.enzolu.invest.digest.corporate.CalendarPage.CALENDAR,
            from?.let(LocalDate::parse), through?.let(LocalDate::parse)).filtered(account, instrument, assetClass, status))
    }
}

internal fun validRange(from: String?, through: String?): Boolean = try {
    val start = from?.let(LocalDate::parse)
    val end = through?.let(LocalDate::parse)
    start == null || end == null || !start.isAfter(end)
} catch (_: RuntimeException) { false }
