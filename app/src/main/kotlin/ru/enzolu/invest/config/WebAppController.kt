package ru.enzolu.invest.config

import java.time.Instant
import org.slf4j.LoggerFactory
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
class WebAppController(
    private val auth: TelegramWebAppAuth,
    private val source: WebPortfolioSource,
    private val refreshService: WebRefreshService? = null,
) {
    @GetMapping("/portfolio")
    fun portfolio(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }
        return try {
            ResponseEntity.ok(WebPortfolioResponse(source.latestStored().map { account ->
                WebAccountResponse(
                    name = account.account.name,
                    takenAt = account.snapshot.takenAt,
                    total = account.snapshot.observedTotalValue?.let(::webMoney),
                    cash = account.snapshot.observedCash?.let(::webMoney),
                    positions = account.snapshot.positions.map { position ->
                        WebPositionResponse(
                            ticker = account.instruments[position.instrumentUid]?.ticker,
                            name = account.instruments[position.instrumentUid]?.name,
                            assetClass = account.instruments[position.instrumentUid]?.type?.name,
                            quantity = position.quantity.toPlainString(),
                            marketValue = webMoney(position.marketValue),
                            accruedInterest = position.accruedInterest?.let(::webMoney),
                        )
                    },
                )
            }))
        } catch (e: Exception) {
            log.error("Web portfolio read failed: {}", e.javaClass.simpleName)
            ResponseEntity.internalServerError().build()
        }
    }

    @GetMapping("/portfolio/details")
    fun portfolioDetails(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> = portfolio(initData)

    @org.springframework.web.bind.annotation.PostMapping("/portfolio/refresh")
    fun refresh(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.accepted().body(refreshService?.start("portfolio")
            ?: WebUnavailableResponse("DISABLED", "Сервис ручного обновления недоступен"))
    }

    private fun webMoney(money: ru.enzolu.invest.domain.money.Money) = WebMoney(
        amount = money.amount.toPlainString(), currency = money.currency.code,
    )

    private companion object {
        val log = LoggerFactory.getLogger(WebAppController::class.java)
    }
}

data class WebPortfolioResponse(val accounts: List<WebAccountResponse>)

data class WebAccountResponse(
    val name: String,
    val takenAt: Instant,
    val total: WebMoney?,
    val cash: WebMoney?,
    val positions: List<WebPositionResponse>,
)

data class WebPositionResponse(
    val ticker: String?,
    val name: String?,
    val quantity: String,
    val marketValue: WebMoney,
    val accruedInterest: WebMoney?,
    val assetClass: String? = null,
)

data class WebMoney(val amount: String, val currency: String)
