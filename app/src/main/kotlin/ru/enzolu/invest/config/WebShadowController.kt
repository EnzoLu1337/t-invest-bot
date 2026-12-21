package ru.enzolu.invest.config

import java.time.Clock
import java.time.ZoneId
import java.math.BigDecimal
import java.math.RoundingMode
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
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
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
    val portfolio: WebSandboxPortfolio? = null,
    val portfolioError: Boolean = false,
)

data class WebSandboxPortfolio(
    val takenAt: String,
    val total: WebMoney?,
    val cash: WebMoney?,
    val positions: List<WebSandboxPosition>,
)

data class WebSandboxPosition(
    val ticker: String?,
    val name: String?,
    val quantity: String,
    val marketValue: WebMoney,
    val accruedInterest: WebMoney?,
)

data class WebShadowActionResponse(val message: String)

fun shadowStatusSource(
    accounts: AccountRepository,
    orders: ShadowOrderRepository,
    properties: TinvestProperties,
    shadow: Optional<ShadowOrderService>,
    sandboxPortfolio: Optional<SandboxPortfolioReader>,
    instruments: InstrumentRepository,
    clock: Clock,
): WebShadowSource = WebShadowSource {
    val through = clock.instant().atZone(MOSCOW).toLocalDate()
    val from = through.minusDays(29)
    val rows = orders.find(from, through)
    val enabled = properties.sandboxEnabled && shadow.isPresent
    val active = accounts.findAllActive().filter { it.kind == AccountKind.SANDBOX_SHADOW }
    val portfolioResult = if (active.size == 1 && sandboxPortfolio.isPresent) {
        runCatching { sandboxPortfolio.get().portfolio(active.single()) }
    } else null
    val portfolio = portfolioResult?.getOrNull()
    val instrumentByUid = portfolio?.positions.orEmpty().let { positions ->
        instruments.findByUids(positions.map { it.instrumentUid }).associateBy { it.uid }
    }
    val fillRatios = rows.mapNotNull { order ->
        order.executedLots.takeIf { it > 0 }?.toBigDecimal()
            ?.divide(order.requestedLots.toBigDecimal(), 8, RoundingMode.HALF_UP)
    }
    val averageFillRatio = fillRatios.takeIf { it.isNotEmpty() }
        ?.reduce(BigDecimal::add)
        ?.divide(fillRatios.size.toBigDecimal(), 4, RoundingMode.HALF_UP)
        ?.toPlainString()
    WebShadowStatusResponse(
        enabled = enabled,
        automaticEnabled = enabled && properties.sandboxAutomaticEnabled,
        activeAccounts = active.size,
        from = from.toString(),
        through = through.toString(),
        execution = WebShadowExecution(
            orders = rows.size,
            planned = rows.count { it.status == ShadowOrderStatus.PLANNED },
            filled = rows.count { it.status == ShadowOrderStatus.FILLED },
            partial = rows.count { it.status == ShadowOrderStatus.PARTIAL },
            rejected = rows.count { it.status == ShadowOrderStatus.REJECTED },
            unknown = rows.count { it.status == ShadowOrderStatus.UNKNOWN },
            averageFillRatio = averageFillRatio,
            averageAdverseSlippage = null,
        ),
        portfolio = portfolio?.toWebSandboxPortfolio(instrumentByUid),
        portfolioError = portfolioResult?.isFailure == true,
    )
}

internal fun ru.enzolu.invest.domain.portfolio.PortfolioSnapshot.toWebSandboxPortfolio(
    instruments: Map<ru.enzolu.invest.domain.instrument.InstrumentUid, ru.enzolu.invest.domain.instrument.Instrument>,
) = WebSandboxPortfolio(
    takenAt = takenAt.toString(),
    total = observedTotalValue?.let { WebMoney(it.amount.toPlainString(), it.currency.code) },
    cash = observedCash?.let { WebMoney(it.amount.toPlainString(), it.currency.code) },
    positions = positions.map { position ->
        val instrument = instruments[position.instrumentUid]
        WebSandboxPosition(
            ticker = instrument?.ticker,
            name = instrument?.name ?: position.instrumentUid.value,
            quantity = position.quantity.toPlainString(),
            marketValue = WebMoney(position.marketValue.amount.toPlainString(), position.marketValue.currency.code),
            accruedInterest = position.accruedInterest?.let { WebMoney(it.amount.toPlainString(), it.currency.code) },
        )
    },
)

private val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")
