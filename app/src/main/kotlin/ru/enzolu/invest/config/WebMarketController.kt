package ru.enzolu.invest.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebMarketController(private val auth: TelegramWebAppAuth, private val source: WebMarketSource) {
    @GetMapping("/market")
    fun market(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return try { ResponseEntity.ok(source.read()) } catch (_: RuntimeException) { ResponseEntity.internalServerError().build() }
    }
}

fun interface WebMarketSource { fun read(): WebMarketResponse }

data class WebMarketResponse(
    val state: String,
    val takenAt: String,
    val warnings: List<String>,
    val indices: List<WebMarketIndex>,
    val keyRate: WebMarketKeyRate?,
    val fx: List<WebMarketFx>,
    val curveDate: String?,
    val curve: List<WebMarketCurve>,
    val exchangeCny: WebMarketIndex?,
    val breadth: WebMarketBreadth?,
    val commodities: List<WebMarketCommodity>,
)

data class WebMarketIndex(val market: String, val board: String, val secid: String, val date: String?, val close: String?, val dayChange: String?, val freshness: String)
data class WebMarketKeyRate(val percent: String, val since: String?, val previousPercent: String?, val asOf: String?)
data class WebMarketFx(val currency: String, val date: String, val rubPerUnit: String, val change: String?)
data class WebMarketCurve(val tenorYears: String, val yieldPercent: String, val change: String?)
data class WebMarketBreadth(val date: String, val advancers: Int, val decliners: Int, val unchanged: Int, val tradedValue: String?)
data class WebMarketCommodity(val kind: String, val secid: String, val contractDate: String, val date: String, val close: String, val previousClose: String?)

fun createWebMarketSource(overview: MarketOverview): WebMarketSource = WebMarketSource {
    overview.snapshot().toWebMarket()
}

private fun MarketSnapshot.toWebMarket(): WebMarketResponse {
    val indices = indices.map(IndexQuote::toWeb)
    val fxRows = fx.map { WebMarketFx(it.rate.currency.code, it.rate.date.toString(), it.rate.rubPerUnit.toPlainString(), it.change?.value?.toPlainString()) }
    val state = when {
        indices.isEmpty() && keyRate == null && fxRows.isEmpty() && curve.isEmpty() -> "UNAVAILABLE"
        indices.any { it.freshness == Freshness.STALE.name || it.freshness == Freshness.NO_DATA.name } -> "STALE"
        indices.any { it.freshness == Freshness.LAGGING.name } -> "INCOMPLETE"
        else -> "FRESH"
    }
    val warnings = buildList {
        if (state == "UNAVAILABLE") add("Нет сохранённых рыночных данных")
        if (indices.any { it.freshness == Freshness.STALE.name || it.freshness == Freshness.NO_DATA.name }) add("Часть рыночных наблюдений устарела или отсутствует")
        if (keyRate == null) add("Нет сохранённой ключевой ставки")
        if (fxRows.isEmpty()) add("Нет сохранённых курсов ЦБ")
    }.take(4)
    return WebMarketResponse(state, takenAt.toString(), warnings, indices,
        keyRate?.let { WebMarketKeyRate(it.percent.toPlainString(), it.since?.toString(), it.previousPercent?.toPlainString(), it.asOf?.toString()) },
        fxRows, curveDate?.toString(), curve.map { WebMarketCurve(it.tenorYears.toPlainString(), it.yieldPercent.toPlainString(), it.change?.value?.toPlainString()) },
        exchangeCny?.toWeb(), breadth?.let { WebMarketBreadth(it.date.toString(), it.advancers, it.decliners, it.unchanged, it.tradedValue?.toPlainString()) },
        commodities.map { WebMarketCommodity(it.kind.name, it.secid, it.contractDate.toString(), it.date.toString(), it.close.toPlainString(), it.previousClose?.toPlainString()) })
}

private fun IndexQuote.toWeb() = WebMarketIndex(series.market.name, series.board, series.secid, stats?.lastDate?.toString(), stats?.lastClose?.toPlainString(), stats?.dayChange?.value?.toPlainString(), freshness.name)
