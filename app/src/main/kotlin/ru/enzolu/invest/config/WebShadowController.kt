package ru.enzolu.invest.config

import java.time.Clock
import java.time.ZoneId
import java.util.Optional
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web/shadow")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebShadowController(
    private val auth: TelegramWebAppAuth,
    private val source: WebShadowSource,
    private val shadow: Optional<ShadowOrderService>,
) {
    @GetMapping
    fun status(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return safely { source.read() }
    }

    @PostMapping("/import")
    fun importAccounts(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> =
        action(initData, "import")

    @PostMapping("/reconcile")
    fun reconcile(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> =
        action(initData, "reconcile")

    private fun action(initData: String?, command: String): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val service = shadow.orElse(null) ?: return ResponseEntity.status(HttpStatus.CONFLICT).build()
        return try {
            ResponseEntity.ok(WebShadowActionResponse(service.run(command)))
        } catch (_: RuntimeException) {
            ResponseEntity.internalServerError().build()
        }
    }

    private fun authenticated(initData: String?) = initData != null && auth.authenticate(initData) != null

    private fun safely(block: () -> Any): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (_: RuntimeException) {
        ResponseEntity.internalServerError().build()
    }
}

fun interface WebShadowSource {
    fun read(): WebShadowStatusResponse
}

data class WebShadowStatusResponse(
    val enabled: Boolean,
    val automaticEnabled: Boolean,
    val activeAccounts: Int,
    val from: String,
    val through: String,
    val execution: WebShadowExecution,
)

data class WebShadowActionResponse(val message: String)

fun shadowStatusSource(
    accounts: AccountRepository,
    orders: ShadowOrderRepository,
    properties: TinvestProperties,
    shadow: Optional<ShadowOrderService>,
    clock: Clock,
): WebShadowSource = WebShadowSource {
    val through = clock.instant().atZone(MOSCOW).toLocalDate()
    val from = through.minusDays(29)
    val rows = orders.find(from, through)
    val enabled = properties.sandboxEnabled && shadow.isPresent
    WebShadowStatusResponse(
        enabled = enabled,
        automaticEnabled = enabled && properties.sandboxAutomaticEnabled,
        activeAccounts = accounts.findAllActive().count { it.kind == AccountKind.SANDBOX_SHADOW },
        from = from.toString(),
        through = through.toString(),
        execution = WebShadowExecution(
            orders = rows.size,
            planned = rows.count { it.status == ShadowOrderStatus.PLANNED },
            filled = rows.count { it.status == ShadowOrderStatus.FILLED },
            partial = rows.count { it.status == ShadowOrderStatus.PARTIAL },
            rejected = rows.count { it.status == ShadowOrderStatus.REJECTED },
            unknown = rows.count { it.status == ShadowOrderStatus.UNKNOWN },
            averageFillRatio = null,
            averageAdverseSlippage = null,
        ),
    )
}

private val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")
