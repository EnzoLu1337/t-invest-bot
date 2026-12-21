package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebDigestController(private val auth: TelegramWebAppAuth) {
    @GetMapping("/digest/latest")
    fun latest(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { WebUnavailableResponse(message = "Сохранённая сводка ещё не доставлена") }
}
