package ru.enzolu.invest.telegram.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.IOException
import java.time.Duration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient

class RestTelegramApiTest {
    private val token = "123456:SECRET-token"
    private val base = "https://api.telegram.org/bot$token"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val sleeps = mutableListOf<Duration>()
    private val api = RestTelegramApi(builder, "https://api.telegram.org", token) { sleeps += it }

    @AfterEach
    fun verify() = server.verify()

    private fun json(body: String) = withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body)
    private fun tooManyRequests() = withStatus(HttpStatus.TOO_MANY_REQUESTS)
        .contentType(MediaType.APPLICATION_JSON)
        .body("""{"ok":false,"error_code":429,"description":"Too Many Requests: retry after 2","parameters":{"retry_after":2}}""")

    @Test
    fun `getUpdates long-polls and parses messages`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("""{"offset":42,"timeout":50,"allowed_updates":["message"]}"""))
            .andRespond(json(
                """
                {"ok":true,"result":[
                  {"update_id":42,"message":{"message_id":7,"date":1,"chat":{"id":1001,"type":"private"},"text":"/portfolio"}},
                  {"update_id":43,"edited_message":{"message_id":8,"date":1,"chat":{"id":1001,"type":"private"},"text":"x"}}
                ]}
                """,
            ))

        api.getUpdates(offset = 42, timeoutSeconds = 50) shouldContainExactly listOf(
            Update(42, Message(7, Chat(1001), "/portfolio")),
            Update(43, null),
        )
    }

    @Test
    fun `getUpdates without offset omits it`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(content().json("""{"timeout":0,"allowed_updates":["message"]}""", JsonCompareMode.STRICT))
            .andRespond(json("""{"ok":true,"result":[]}"""))
        api.getUpdates(null, 0) shouldBe emptyList()
    }

    @Test
    fun `sendMessage posts HTML without link previews`() {
        server.expect(requestTo("$base/sendMessage"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json(
                """{"chat_id":1001,"text":"<b>Портфель</b>","parse_mode":"HTML","link_preview_options":{"is_disabled":true}}""",
                JsonCompareMode.STRICT,
            ))
            .andRespond(json("""{"ok":true,"result":{"message_id":9,"date":1,"chat":{"id":1001,"type":"private"}}}"""))
        api.sendMessage(1001, "<b>Портфель</b>")
    }

    @Test
    fun `sendMessage waits retry_after on 429 and retries`() {
        server.expect(ExpectedCount.twice(), requestTo("$base/sendMessage")).andRespond(tooManyRequests())
        server.expect(requestTo("$base/sendMessage")).andRespond(json("""{"ok":true,"result":{}}"""))
        api.sendMessage(1001, "text")
        sleeps shouldContainExactly listOf(Duration.ofSeconds(2), Duration.ofSeconds(2))
    }

    @Test
    fun `sendMessage gives up after three retries`() {
        server.expect(ExpectedCount.times(4), requestTo("$base/sendMessage")).andRespond(tooManyRequests())
        val error = shouldThrow<TelegramException> { api.sendMessage(1001, "text") }
        error.message shouldBe "Telegram sendMessage failed: 429 Too Many Requests: retry after 2"
    }

    @Test
    fun `api errors are reported with code and description`() {
        server.expect(requestTo("$base/sendMessage")).andRespond(
            withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("""{"ok":false,"error_code":400,"description":"Bad Request: can't parse entities"}"""),
        )
        val error = shouldThrow<TelegramException> { api.sendMessage(1001, "<b>") }
        error.message shouldBe "Telegram sendMessage failed: 400 Bad Request: can't parse entities"
    }

    @Test
    fun `transport errors never contain the token`() {
        server.expect(requestTo("$base/getUpdates"))
            .andRespond(withException(IOException("connect to $base/getUpdates failed")))
        val error = shouldThrow<TelegramException> { api.getUpdates(null, 50) }
        error.message shouldContain "Telegram getUpdates failed"
        error.message shouldNotContain token
        error.cause shouldBe null
    }

    @Test
    fun `maskSecret replaces every occurrence and ignores a blank secret`() {
        maskSecret("a $token b $token", token) shouldBe "a *** b ***"
        maskSecret("text", "") shouldBe "text"
    }
}
