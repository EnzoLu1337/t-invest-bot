package ru.enzolu.invest.telegram.web

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class TelegramWebAppUser(val id: Long)

/** Verifies Telegram Mini App init data without exposing the bot token or raw payload. */
class TelegramWebAppAuth(
    private val botToken: String,
    private val ownerId: Long,
    private val clock: Clock = Clock.systemUTC(),
    private val maxAge: Duration = Duration.ofMinutes(10),
) {
    init {
        require(ownerId > 0) { "Telegram Web App owner must be positive" }
        require(!maxAge.isNegative && !maxAge.isZero) { "Telegram Web App max age must be positive" }
    }

    fun authenticate(initData: String): TelegramWebAppUser? {
        if (botToken.isBlank() || initData.length > MAX_INIT_DATA_LENGTH) return null
        val values = parse(initData) ?: return null
        val suppliedHash = values.remove("hash") ?: return null
        if (!HASH.matches(suppliedHash)) return null
        val authDate = values["auth_date"]?.toLongOrNull() ?: return null
        val now = clock.instant().epochSecond
        if (authDate > now + FUTURE_SKEW_SECONDS || now - authDate > maxAge.seconds) return null
        val dataCheckString = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        val expected = hmac(hmac("WebAppData".toByteArray(StandardCharsets.UTF_8), botToken.toByteArray(StandardCharsets.UTF_8)),
            dataCheckString.toByteArray(StandardCharsets.UTF_8))
        val actual = hexToBytes(suppliedHash) ?: return null
        if (!MessageDigest.isEqual(expected, actual)) return null
        val userId = runCatching {
            Json.parseToJsonElement(values["user"] ?: return null).jsonObject["id"]?.jsonPrimitive?.longOrNull
        }.getOrNull() ?: return null
        return userId.takeIf { it == ownerId }?.let(::TelegramWebAppUser)
    }

    private fun parse(raw: String): MutableMap<String, String>? {
        val result = linkedMapOf<String, String>()
        if (raw.isBlank()) return null
        for (part in raw.split('&')) {
            val separator = part.indexOf('=')
            if (separator <= 0) return null
            val key = decode(part.substring(0, separator)) ?: return null
            val value = decode(part.substring(separator + 1)) ?: return null
            if (key.isBlank() || result.put(key, value) != null) return null
        }
        return result
    }

    private fun decode(value: String): String? = runCatching {
        URLDecoder.decode(value, StandardCharsets.UTF_8)
    }.getOrNull()

    private fun hmac(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm))
        doFinal(value)
    }

    private fun hexToBytes(value: String): ByteArray? = runCatching {
        ByteArray(value.length / 2) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }.getOrNull()

    private companion object {
        const val MAX_INIT_DATA_LENGTH = 8_192
        const val FUTURE_SKEW_SECONDS = 60L
        val HASH = Regex("[0-9a-fA-F]{64}")
    }
}
