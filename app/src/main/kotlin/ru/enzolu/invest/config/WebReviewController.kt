package ru.enzolu.invest.config

import java.time.Clock
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebReviewController(
    private val auth: TelegramWebAppAuth,
    private val review: ObjectProvider<PortfolioReviewService>,
    private val clock: Clock,
) {
    @GetMapping("/review/latest")
    fun latest(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(review.getIfAvailable()?.latest() ?: WebUnavailableResponse(message = "Ревью ещё не запускалось"))
    }

    @PostMapping("/review")
    fun start(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestBody request: WebReviewRequest,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (request.accounts.size > 8 || request.accounts.any { it.isBlank() || it.length > 32 }) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        return ResponseEntity.accepted().body(service.start(ReviewRequest(clock.instant(), request.accounts.toSet(), request.news, request.candidates)))
    }

    @PostMapping("/review/{runId}/retry")
    fun retry(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @PathVariable runId: Long,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (runId <= 0) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        return ResponseEntity.accepted().body(service.retry(runId))
    }
}

data class WebReviewRequest(
    val news: Boolean = true,
    val candidates: Boolean = true,
    val accounts: List<String> = emptyList(),
)
