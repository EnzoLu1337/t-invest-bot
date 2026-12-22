package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.beans.factory.ObjectProvider
import ru.enzolu.invest.assistant.Assistant
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebAssistantController(private val auth: TelegramWebAppAuth, private val assistant: ObjectProvider<Assistant>) {
    @PostMapping("/assistant")
    fun assistant(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @RequestBody request: WebAssistantRequest): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (request.question.isBlank() || request.question.length > 1000) return ResponseEntity.badRequest().build()
        val service = assistant.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse("DISABLED", "Assistant отключён для этого снимка"))
        return ResponseEntity.ok(WebAssistantResponse("FRESH", service.ask(request.question, request.deep), "telegram_html"))
    }
}

data class WebAssistantResponse(val state: String, val answer: String, val format: String, val generatedAt: String? = null)
