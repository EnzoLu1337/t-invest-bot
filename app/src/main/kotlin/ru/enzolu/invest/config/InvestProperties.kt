package ru.enzolu.invest.config

import org.springframework.boot.context.properties.ConfigurationProperties
import ru.enzolu.invest.broker.tinvest.TinvestChannels

/** T-Invest access. The token must be read-only in stage 1. */
@ConfigurationProperties("invest.tinvest")
data class TinvestProperties(
    val token: String = "",
    val target: String = TinvestChannels.PRODUCTION_TARGET,
) {
    override fun toString() = "TinvestProperties(target=$target, token=***)"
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
