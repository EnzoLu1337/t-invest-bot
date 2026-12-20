package ru.enzolu.invest.telegram.web

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test

class TelegramWebAppAuthTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val auth = TelegramWebAppAuth("123:token", 42, clock)

    @Test
    fun `accepts a fresh Telegram init data signed for the owner`() {
        auth.authenticate(signed(42, now.epochSecond)) shouldBe TelegramWebAppUser(42)
    }

    @Test
    fun `rejects tampering and a different Telegram user`() {
        auth.authenticate(signed(42, now.epochSecond).replace("query_id=abc", "query_id=changed")).shouldBeNull()
        auth.authenticate(signed(7, now.epochSecond)).shouldBeNull()
    }

    @Test
    fun `rejects stale future malformed and duplicate init data`() {
        auth.authenticate(signed(42, now.minusSeconds(601).epochSecond)).shouldBeNull()
        auth.authenticate(signed(42, now.plusSeconds(61).epochSecond)).shouldBeNull()
        auth.authenticate("user=%7B%22id%22%3A42%7D&auth_date=${now.epochSecond}").shouldBeNull()
        auth.authenticate(signed(42, now.epochSecond) + "&auth_date=${now.epochSecond}").shouldBeNull()
    }

    private fun signed(userId: Long, authDate: Long): String {
        val values = linkedMapOf(
            "auth_date" to authDate.toString(),
            "query_id" to "abc",
            "user" to "{\"id\":$userId}",
        )
        val dataCheck = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        val secret = hmac("WebAppData", "123:token".toByteArray(StandardCharsets.UTF_8))
        val hash = hmacBytes(secret, dataCheck.toByteArray(StandardCharsets.UTF_8)).toHex()
        return values.entries.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        } + "&hash=$hash"
    }

    private fun hmac(key: String, value: ByteArray): ByteArray = hmacBytes(key.toByteArray(StandardCharsets.UTF_8), value)

    private fun hmacBytes(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm))
        doFinal(value)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
