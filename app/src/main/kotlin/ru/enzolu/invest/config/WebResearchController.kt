package ru.enzolu.invest.config

import java.time.Clock
import java.time.Instant
import java.time.Duration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WebMode

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebResearchController(
    private val auth: TelegramWebAppAuth,
    private val source: WebResearchSource,
    private val clock: Clock = Clock.systemUTC(),
) {
    @GetMapping("/research")
    fun research(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) limit: String? = null,
        @RequestParam(defaultValue = "news") section: String = "news",
        @RequestParam(required = false) instrument: String? = null,
        @RequestParam(defaultValue = "all") freshness: String = "all",
        @RequestParam(defaultValue = "all") publisher: String = "all",
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }
        val bounded = limit?.toIntOrNull()?.takeIf { it in 1..MAX_LIMIT } ?: if (limit == null) DEFAULT_LIMIT else null
        if (section !in SUPPORTED_SECTIONS || freshness !in FRESHNESS || publisher !in PUBLISHERS) return ResponseEntity.badRequest().build()
        return bounded?.let { safely { source.read(it).filter(section, instrument, freshness, publisher, clock.instant()) } } ?: ResponseEntity.badRequest().build()
    }

    private fun safely(block: () -> WebResearchResponse): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (_: RuntimeException) {
        ResponseEntity.internalServerError().build()
    }

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
        val SUPPORTED_SECTIONS = setOf("news", "fundamentals", "events", "macro", "rates", "financials", "changes", "web")
        val FRESHNESS = setOf("all", "day", "week")
        val PUBLISHERS = setOf("all", "MOEX")
    }
}

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebResearchActionController(private val auth: TelegramWebAppAuth, private val source: WebResearchActionSource) {
    @PostMapping("/research/action")
    fun action(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestBody request: WebResearchActionRequest,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        if (request.action !in ACTIONS || request.instrument?.let { it.length !in 1..16 || !it.all { char -> char.isLetterOrDigit() || char == '_' } } == true) {
            return ResponseEntity.badRequest().build()
        }
        return ResponseEntity.ok(source.run(request))
    }

    private companion object {
        val ACTIONS = setOf("fundamentals", "changes", "events", "web", "web_index", "web_fx", "web_search", "keyrate", "macro_history", "macro", "rates", "financials")
    }
}

fun interface WebResearchSource {
    fun read(limit: Int): WebResearchResponse
}

data class WebResearchResponse(
    val partial: Boolean,
    val items: List<WebResearchItem>,
    val state: String = if (partial) "INCOMPLETE" else "FRESH",
    val sources: List<String> = listOf("MOEX"),
    val section: String = "news",
    val message: String? = null,
)

data class WebResearchItem(
    val id: Int,
    val title: String,
    val publishedAt: String,
    val url: String,
    val source: String = "MOEX",
    val publisher: String = "MOEX",
    val verified: Boolean = true,
    val detailAvailable: Boolean = false,
)

data class WebResearchActionRequest(val action: String, val instrument: String?)

data class WebResearchActionResponse(val state: String, val message: String, val format: String = "telegram_html")

fun interface WebResearchActionSource { fun run(request: WebResearchActionRequest): WebResearchActionResponse }

fun researchWebActionSource(command: ResearchCommand?): WebResearchActionSource = WebResearchActionSource { request ->
    if (command == null) return@WebResearchActionSource WebResearchActionResponse("UNAVAILABLE", "Research-контур отключён")
    try {
        val message = when (request.action) {
            "fundamentals" -> command.fundamentals()
            "changes" -> command.financialChanges()
            "events" -> command.events()
            "web" -> command.web(false)
            "web_index" -> command.web(false, WebMode.INDEX)
            "web_fx" -> command.web(false, WebMode.FX)
            "web_search" -> command.web(true)
            "keyrate" -> command.keyRate()
            "macro_history" -> command.macroHistory()
            "macro" -> command.macro()
            "rates" -> command.rates()
            "financials" -> when (request.instrument?.uppercase()) {
                "MGNT" -> command.magnitFinancials()
                "PHOR" -> command.financials()
                "PLZL" -> command.polyusFinancials()
                "GMKN" -> command.nornickelFinancials()
                "HYDR" -> command.rusHydroFinancials()
                "YDEX" -> command.yandexFinancials(null).html
                else -> "Укажите инструмент отчётности: MGNT, PHOR, PLZL, GMKN, HYDR или YDEX"
            }
            else -> "Раздел недоступен"
        }
        WebResearchActionResponse("FRESH", message)
    } catch (_: RuntimeException) {
        WebResearchActionResponse("UNAVAILABLE", "Раздел временно недоступен")
    }
}

private fun WebResearchResponse.filter(section: String, instrument: String?, freshness: String, publisher: String, now: Instant): WebResearchResponse {
    if (section != "news") return copy(state = "UNAVAILABLE", items = emptyList(), section = section,
        message = "Раздел пока не имеет сохранённого структурированного источника")
    val maxAge = when (freshness) { "day" -> Duration.ofDays(1); "week" -> Duration.ofDays(7); else -> null }
    val filtered = items.filter { item ->
        (instrument.isNullOrBlank() || item.title.contains(instrument, ignoreCase = true)) &&
            (publisher == "all" || item.publisher.equals(publisher, ignoreCase = true)) &&
            (maxAge == null || runCatching { Duration.between(Instant.parse(item.publishedAt), now) <= maxAge }.getOrDefault(false))
    }
    return copy(items = filtered, section = section, state = if (partial) "INCOMPLETE" else "FRESH")
}

fun createWebResearchSource(news: NewsSource, clock: Clock): WebResearchSource = WebResearchSource { limit ->
    val now = clock.instant()
    val page = news.headlines()
    WebResearchResponse(
        partial = page.partial,
        items = page.items.asSequence()
            .filter { it.publishedAt <= now }
            .sortedByDescending(Headline::publishedAt)
            .take(limit)
            .map { it.toWebResearchItem() }
            .toList(),
    )
}

private fun Headline.toWebResearchItem() = WebResearchItem(
    id = id,
    title = title,
    publishedAt = publishedAt.toString(),
    url = "https://www.moex.com/n$id",
)
