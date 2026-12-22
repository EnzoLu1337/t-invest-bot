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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebIdeasController(private val auth: TelegramWebAppAuth, private val ideas: WebIdeasService) {
    @GetMapping("/ideas")
    fun ideas(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { ideas.read() }
    @GetMapping("/watch")
    fun watch(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = authResponse(initData, auth) { ideas.read() }
    @PostMapping("/watch")
    fun add(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestBody request: WebWatchRequest): ResponseEntity<Any> = authResponse(initData, auth) {
        if (request.code.isBlank() || request.code.length > 32 || request.board?.length ?: 0 > 16) {
            WebWatchMutationResponse("INCOMPLETE", false, "Нужен корректный тикер и board")
        } else ideas.add(request.code, request.board)
    }
    @DeleteMapping("/watch")
    fun remove(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestParam code: String, @RequestParam(required = false) board: String?): ResponseEntity<Any> = authResponse(initData, auth) {
        if (code.length > 32 || board?.length ?: 0 > 16) WebWatchMutationResponse("INCOMPLETE", false, "Нужен корректный тикер и board")
        else ideas.remove(code, board)
    }
}

internal fun authResponse(initData: String?, auth: TelegramWebAppAuth, body: () -> Any): ResponseEntity<Any> = if (initData == null || auth.authenticate(initData) == null) ResponseEntity.status(HttpStatus.UNAUTHORIZED).build() else ResponseEntity.ok(body())
