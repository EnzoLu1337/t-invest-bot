package ru.enzolu.invest.config

import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalTime
import org.springframework.boot.context.properties.ConfigurationProperties
import ru.enzolu.invest.broker.tinvest.TinvestChannels
import ru.enzolu.invest.digest.render.CalendarMove
import ru.enzolu.invest.digest.run.DigestTiming
import ru.enzolu.invest.telegram.api.WebAppMenuButton

/** T-Invest access. The token must be read-only in stage 1. */
@ConfigurationProperties("invest.tinvest")
data class TinvestProperties(
    val token: String = "",
    val target: String = TinvestChannels.PRODUCTION_TARGET,
    val sandboxEnabled: Boolean = false,
    val sandboxAutomaticEnabled: Boolean = false,
    val sandboxToken: String = "",
    val sandboxTarget: String = TinvestChannels.SANDBOX_TARGET,
) {
    override fun toString() = "TinvestProperties(target=$target, sandboxTarget=$sandboxTarget, token=***)"
}

@ConfigurationProperties("invest.telegram")
data class TelegramProperties(
    val enabled: Boolean = true,
    val botToken: String = "",
    /** The only chat the bot serves; 0 means not configured. */
    val chatId: Long = 0,
    val baseUrl: String = "https://api.telegram.org",
) {
    override fun toString() = "TelegramProperties(enabled=$enabled, chatId=$chatId, baseUrl=$baseUrl, botToken=***)"
}

@ConfigurationProperties("invest.web")
data class WebAppProperties(
    val enabled: Boolean = false,
    val url: String = "",
    val initDataMaxAgeSeconds: Long = 600,
) {
    fun menuButton(): WebAppMenuButton? = url.trim().takeIf { enabled && it.startsWith("https://") }
        ?.let { WebAppMenuButton("Портфель", it) }
}

/** Public market data sources (no credentials) and the startup backfill switch. */
@ConfigurationProperties("invest.market")
data class MarketProperties(
    val moexBaseUrl: String = "https://iss.moex.com",
    val cbrBaseUrl: String = "https://www.cbr.ru",
    /** Runs one market sync after startup; the first run backfills about 400 days of history. */
    val syncOnStartup: Boolean = true,
    val cpiDay: DayOfWeek = DayOfWeek.WEDNESDAY,
    val cpiTime: LocalTime = LocalTime.of(19, 0),
    val auctionDay: DayOfWeek = DayOfWeek.WEDNESDAY,
    val cpiMoves: List<CalendarMove> = emptyList(),
    val auctionMoves: List<CalendarMove> = emptyList(),
)

@ConfigurationProperties("invest.policy")
data class PolicyProperties(
    val path: Path = Path.of("/app/config/policy.yaml"),
    val overridesPath: Path = Path.of("/app/config/instrument-overrides.yaml"),
)

@ConfigurationProperties("invest.digest")
data class DailyDigestProperties(
    val automaticEnabled: Boolean = false,
    val researchEnabled: Boolean = false,
    val testEnabled: Boolean = false,
    val manualCap: Int = DigestTiming.DEFAULT_MANUAL_CAP,
)

@ConfigurationProperties("invest.digest.omniroute")
data class OmniRouteProperties(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "cx/gpt-6.3-astra",
    val assistantEnabled: Boolean = false,
    val assistantRouterEnabled: Boolean = false,
    val assistantModel: String = "",
    val deepModel: String = "",
    val deepReasoningEffort: String = "high",
    val ideasEnabled: Boolean = false,
    val ideasModel: String = "",
    val ideasReasoningEffort: String = "high",
    val managementEnabled: Boolean = false,
    val apiKeyId: String = "",
    val managementApiKey: String = "",
    val maxCallsPerDay: Int = 80,
    val prices: String = "",
) {
    val effectiveIdeasModel get() = ideasModel.ifBlank { model }

    override fun toString() = "OmniRouteProperties(enabled=$enabled, settings=***)"
}
