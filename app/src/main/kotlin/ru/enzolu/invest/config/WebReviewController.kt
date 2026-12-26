package ru.enzolu.invest.config

import java.time.Clock
import ru.enzolu.invest.digest.check.checkableAt
import ru.enzolu.invest.digest.check.ReviewCheckBinding
import ru.enzolu.invest.digest.check.ReviewCheckRegistry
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.digest.review.PortfolioReviewSource
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebReviewController(
    private val auth: TelegramWebAppAuth,
    private val review: ObjectProvider<PortfolioReviewSource>,
    private val check: WebCheckExecutionSource,
    private val clock: Clock,
    accountResolver: WebReviewAccountResolver = WebReviewAccountResolver { _, _, _ -> null },
) {
    private val checks = ReviewCheckRegistry(clock, accountResolver::resolve)

    private fun PortfolioReviewSource.present(report: ru.enzolu.invest.domain.review.PortfolioReviewReport) =
        report.copy(retryAvailable = canRetry(report.runId), checkOptions = checks.issue(report))

    @GetMapping("/review/latest")
    fun latest(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(review.getIfAvailable()?.let { source -> source.latest()?.let { source.present(it) } } ?: WebUnavailableResponse(message = "Ревью ещё не запускалось"))
    }

    @PostMapping("/review")
    fun start(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestBody request: WebReviewRequest,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (request.accounts.size > 8 || request.accounts.any { !ACCOUNT_REF.matches(it) }) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        val report = service.start(ReviewRequest(clock.instant(), request.accounts.toSet(), request.news, request.candidates))
        return ResponseEntity.accepted().body(service.present(report))
    }

    @GetMapping("/review/{runId}")
    fun read(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @PathVariable runId: Long,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (runId <= 0) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        return service.read(runId)?.let { ResponseEntity.ok(service.present(it)) }
            ?: ResponseEntity.status(HttpStatus.NOT_FOUND).build()
    }

    @PostMapping("/review/{runId}/retry")
    fun retry(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @PathVariable runId: Long,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (runId <= 0) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        if (!service.canRetry(runId)) return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(WebUnavailableResponse(message = "Повтор недоступен. Запустите новое ревью."))
        return ResponseEntity.accepted().body(service.present(service.retry(runId)))
    }

    @PostMapping("/review/{runId}/check/{decisionId}")
    fun check(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @PathVariable runId: Long,
        @PathVariable decisionId: Int,
        @RequestParam(required = false) leg: String? = null,
        @RequestHeader("X-Review-Check", required = false) token: String? = null,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (runId <= 0 || decisionId < 0) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        val report = service.read(runId) ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        if (report.status != ru.enzolu.invest.domain.review.ReviewRunStatus.SUCCEEDED) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(WebUnavailableResponse(message = "Ревью не содержит проверяемых решений"))
        }
        if (!report.checkableAt(clock.instant())) {
            return ResponseEntity.status(HttpStatus.GONE).body(WebUnavailableResponse(message = "Проверка ревью устарела"))
        }
        val request = checks.take(token.orEmpty(), runId, decisionId, leg)
            ?: return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(WebUnavailableResponse(message = "Кнопка проверки устарела. Снова откройте ревью."))
        return ResponseEntity.ok(check.check(request))
    }
}

private val ACCOUNT_REF = Regex("[A-Za-z0-9._-]{1,32}")

data class WebReviewRequest(
    val news: Boolean = true,
    val candidates: Boolean = true,
    val accounts: List<String> = emptyList(),
)

fun interface WebReviewAccountResolver {
    fun resolve(runId: Long, reviewAccountRef: String, instrumentRef: String): ReviewCheckBinding?
}
