package ru.enzolu.invest.config

import java.time.Clock
import java.time.Duration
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
    private val accountResolver: WebReviewAccountResolver = WebReviewAccountResolver { _, _ -> null },
) {
    private fun PortfolioReviewSource.present(report: ru.enzolu.invest.domain.review.PortfolioReviewReport) =
        report.copy(retryAvailable = canRetry(report.runId))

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
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (runId <= 0 || decisionId < 0) return ResponseEntity.badRequest().build()
        val service = review.getIfAvailable() ?: return ResponseEntity.ok(WebUnavailableResponse(message = "Ревью отключено"))
        val report = service.read(runId) ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        if (report.status != ru.enzolu.invest.domain.review.ReviewRunStatus.SUCCEEDED) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(WebUnavailableResponse(message = "Ревью не содержит проверяемых решений"))
        }
        if (Duration.between(report.capturedAt, clock.instant()) > Duration.ofHours(6)) {
            return ResponseEntity.status(HttpStatus.GONE).body(WebUnavailableResponse(message = "Проверка ревью устарела"))
        }
        val decision = report.decisions.getOrNull(decisionId) ?: return ResponseEntity.badRequest().build()
        val target = when (decision.action) {
            ru.enzolu.invest.domain.review.ReviewAction.BUY -> "BUY" to decision.instrumentRef
            ru.enzolu.invest.domain.review.ReviewAction.SELL -> "SELL" to decision.instrumentRef
            ru.enzolu.invest.domain.review.ReviewAction.REPLACE -> when (leg) {
                "outgoing" -> "SELL" to decision.instrumentRef
                "incoming" -> "BUY" to (decision.replacementInstrumentRef
                    ?: return ResponseEntity.badRequest().body(WebUnavailableResponse(message = "У замены нет новой бумаги")))
                else -> return ResponseEntity.badRequest().body(WebUnavailableResponse(message = "Укажите часть замены для проверки"))
            }
            else -> return ResponseEntity.badRequest().body(WebUnavailableResponse(message = "Для этого решения нет проверки сделки"))
        }
        val side = target.first
        val candidate = report.candidates.firstOrNull {
            it.instrumentRef == target.second && it.accountRef == decision.accountRef
        }
        val code = candidate?.code
            ?: return ResponseEntity.status(HttpStatus.CONFLICT).body(WebUnavailableResponse(message = "Инструмент решения не подтверждён локально"))
        val account = accountResolver.resolve(runId, decision.accountRef)
            ?: return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(WebUnavailableResponse(message = "Привязка счёта устарела. Запустите новое ревью."))
        val lots = candidate.attributes["proposedLots"]?.toIntOrNull()
            ?.takeIf { it in 1..1_000_000 } ?: 1
        val price = candidate.attributes["checkPrice"]?.toBigDecimalOrNull()
            ?.takeIf { it.signum() > 0 && it.scale() <= 9 }
            ?.toPlainString()
        return ResponseEntity.ok(check.check(WebCheckRequest(side, code, lots.toString(), price, account)))
    }
}

private val ACCOUNT_REF = Regex("[A-Za-z0-9._-]{1,32}")

data class WebReviewRequest(
    val news: Boolean = true,
    val candidates: Boolean = true,
    val accounts: List<String> = emptyList(),
)

fun interface WebReviewAccountResolver {
    fun resolve(runId: Long, reviewAccountRef: String): String?
}
