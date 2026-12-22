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
class WebPositionController(private val auth: TelegramWebAppAuth, private val positions: WebPositionService) {
    @GetMapping("/position")
    fun position(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestParam code: String, @RequestParam(required = false) board: String?): ResponseEntity<Any> = authResponse(initData, auth) {
        if (code.length > 32 || board?.length ?: 0 > 16) WebUnavailableResponse("INCOMPLETE", "Некорректный идентификатор инструмента")
        else positions.read(code, board)
    }
}
