package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebIdeasController(private val auth: TelegramWebAppAuth) {
    @GetMapping("/ideas")
    fun ideas(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { WebUnavailableResponse(message = "Идеи недоступны: нет подтверждённых кандидатов") }
    @GetMapping("/watch")
    fun watch(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { WebUnavailableResponse(message = "Список наблюдения пуст") }
    @PostMapping("/watch")
    fun add(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestBody request: WebWatchRequest): ResponseEntity<Any> = authResponse(initData, auth) { if (request.code.isBlank() || request.code.length > 32) WebUnavailableResponse("INCOMPLETE", "Нужен корректный тикер") else WebUnavailableResponse("DISABLED", "Изменение watchlist пока отключено") }
    @DeleteMapping("/watch")
    fun remove(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { WebUnavailableResponse("DISABLED", "Изменение watchlist пока отключено") }
}

internal fun authResponse(initData: String?, auth: TelegramWebAppAuth, body: () -> Any): ResponseEntity<Any> = if (initData == null || auth.authenticate(initData) == null) ResponseEntity.status(HttpStatus.UNAUTHORIZED).build() else ResponseEntity.ok(body())
