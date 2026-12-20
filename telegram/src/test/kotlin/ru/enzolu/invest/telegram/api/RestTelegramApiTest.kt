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
    fun `edit replaces the owner's prompt with HTML and removal uses an empty inline keyboard`() {
        server.expect(requestTo("$base/editMessageText")).andExpect(content().json(
            """{"chat_id":10,"message_id":20,"text":"<b>Лоты</b>","parse_mode":"HTML","link_preview_options":{"is_disabled":true},"reply_markup":{"inline_keyboard":[[{"text":"Назад","callback_data":"a"}]]}}""",
            JsonCompareMode.STRICT,
        )).andRespond(json("""{"ok":true,"result":{"message_id":20}}"""))
        server.expect(requestTo("$base/editMessageReplyMarkup")).andExpect(content().json(
            """{"chat_id":10,"message_id":20,"reply_markup":{"inline_keyboard":[]}}""", JsonCompareMode.STRICT,
        )).andRespond(json("""{"ok":true,"result":{"message_id":20}}"""))
        api.editMessage(10, 20, "<b>Лоты</b>", Markup.Inline(listOf(listOf(Button("Назад", "a")))))
        api.removeButtons(10, 20)
    }

    @Test
    fun `getUpdates long-polls and parses messages`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().json("""{"offset":42,"timeout":50,"allowed_updates":["message","callback_query"]}"""))
            .andRespond(json(
                """
                {"ok":true,"result":[
                  {"update_id":42,"message":{"message_id":7,"date":1,"chat":{"id":1001,"type":"private"},"text":"/portfolio"}},
                  {"update_id":43,"edited_message":{"message_id":8,"date":1,"chat":{"id":1001,"type":"private"},"text":"x"}}
                ]}
                """,
            ))

        api.getUpdates(offset = 42, timeoutSeconds = 50) shouldContainExactly listOf(
            Update(42, Message(7, Chat(1001, "private"), "/portfolio", date = 1)),
            Update(43, null),
        )
    }

    @Test
    fun `getUpdates without offset omits it`() {
        server.expect(requestTo("$base/getUpdates"))
            .andExpect(content().json("""{"timeout":0,"allowed_updates":["message","callback_query"]}""", JsonCompareMode.STRICT))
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
        api.sendMessage(1001, "<b>Портфель</b>") shouldBe 9L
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
        error.message shouldBe "Telegram sendMessage failed: 429"
    }

    @Test
    fun `decodes callback origin including inaccessible and inline messages`() {
        server.expect(requestTo("$base/getUpdates")).andRespond(json("""{"ok":true,"result":[
            {"update_id":1,"callback_query":{"id":"a","from":{"id":12},"message":{"message_id":6,"chat":{"id":12,"type":"private"},"date":0},"data":"n1:market"}},
            {"update_id":2,"callback_query":{"id":"b","from":{"id":12},"inline_message_id":"inline"}}
        ]}"""))
        val updates = api.getUpdates(null, 0)
        updates.first().callback shouldBe CallbackQuery("a", User(12), Message(6, Chat(12, "private"), date = 0), "n1:market")
        updates.last().callback?.inlineMessageId shouldBe "inline"
    }

    @Test
    fun `menu registration is scoped and callback answers do not retry`() {
        server.expect(requestTo("$base/setMyCommands")).andExpect(content().json(
            """{"scope":{"type":"chat","chat_id":12},"commands":[{"command":"help","description":"Справка"}]}""", JsonCompareMode.STRICT,
        )).andRespond(json("""{"ok":true,"result":true}"""))
        server.expect(requestTo("$base/answerCallbackQuery")).andExpect(content().json(
            """{"callback_query_id":"a"}""", JsonCompareMode.STRICT,
        )).andRespond(tooManyRequests())
        api.setMyCommands(12, listOf(BotCommand("help", "Справка")))
        shouldThrow<TelegramException> { api.answerCallbackQuery("a") }
        sleeps shouldBe emptyList()
    }

    @Test
    fun `web app menu registration uses a chat scoped native web app button`() {
        server.expect(requestTo("$base/setChatMenuButton")).andExpect(content().json(
            """{"chat_id":12,"menu_button":{"type":"web_app","text":"Портфель","web_app":{"url":"https://invest.example/web/"}}}""",
            JsonCompareMode.STRICT,
        )).andRespond(json("""{"ok":true,"result":true}"""))
        api.setChatMenuButton(12, "Портфель", "https://invest.example/web/")
    }

    @Test
    fun `sends one native markup object and enforces byte length`() {
        val cases = listOf(
            Markup.Keyboard(listOf(listOf("Меню"))) to """{"keyboard":[[{"text":"Меню"}]],"is_persistent":true,"resize_keyboard":true}""",
            Markup.Remove to """{"remove_keyboard":true}""",
            Markup.Inline(listOf(listOf(Button("Рынок", "n1:market")))) to
                """{"inline_keyboard":[[{"text":"Рынок","callback_data":"n1:market"}]]}""",
        )
        cases.forEach { (_, markup) ->
            server.expect(requestTo("$base/sendMessage")).andExpect(content().json(
                """{"chat_id":12,"text":"x","parse_mode":"HTML","link_preview_options":{"is_disabled":true},"reply_markup":$markup}""",
                JsonCompareMode.STRICT,
            )).andRespond(json("""{"ok":true,"result":{}}"""))
        }
        cases.forEach { (markup, _) -> api.sendMessage(12, "x", markup) }
        Button("x", "я".repeat(32))
        shouldThrow<IllegalArgumentException> { Button("x", "я".repeat(33)) }
        shouldThrow<IllegalArgumentException> { Button("x", "") }
    }

    @Test
    fun `malformed response never exposes raw input`() {
        server.expect(requestTo("$base/getUpdates")).andRespond(json("private-payload $token"))
        val error = shouldThrow<TelegramException> { api.getUpdates(null, 0) }
        error.message shouldBe "Telegram getUpdates failed: unreadable response"
        error.cause shouldBe null
    }

    @Test
    fun `api errors are reported without raw description`() {
        server.expect(requestTo("$base/sendMessage")).andRespond(
            withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("""{"ok":false,"error_code":400,"description":"Bad Request: can't parse entities"}"""),
        )
        val error = shouldThrow<TelegramException> { api.sendMessage(1001, "<b>") }
        error.message shouldBe "Telegram sendMessage failed: 400"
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
    fun `failed callback acknowledgement discards the raw payload and token`() {
        server.expect(requestTo("$base/answerCallbackQuery")).andExpect(content().json(
            """{"callback_query_id":"opaque","text":"Кнопка устарела"}""", JsonCompareMode.STRICT,
        )).andRespond(json("""{"ok":false,"error_code":400,"description":"$token opaque"}"""))
        val error = shouldThrow<TelegramException> { api.answerCallbackQuery("opaque", "Кнопка устарела") }
        error.message shouldBe "Telegram answerCallbackQuery failed: 400"
        error.cause shouldBe null
    }
}
