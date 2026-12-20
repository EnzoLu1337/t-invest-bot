package ru.enzolu.invest.telegram

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
import org.junit.jupiter.api.Test
import ru.enzolu.invest.telegram.api.CallbackQuery
import ru.enzolu.invest.telegram.api.User
import ru.enzolu.invest.telegram.api.Chat
import ru.enzolu.invest.telegram.api.Message
import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.Markup
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.TelegramException
import ru.enzolu.invest.telegram.api.Update
import ru.enzolu.invest.telegram.api.WebAppMenuButton

class TelegramPollerTest {

    private val owner = 1001L

    private class FakeApi : TelegramApi {
        val batches = ArrayDeque<() -> List<Update>>()
        val offsets = mutableListOf<Long?>()
        val sent = mutableListOf<Pair<Long, String>>()
        var failSend = false
        var failEdit = false
        val edits = mutableListOf<Pair<Long, String>>()
        val removed = mutableListOf<Long>()
        override fun editMessage(chatId: Long, messageId: Long, html: String, markup: Markup.Inline?) {
            if (failEdit) throw TelegramException("Edit failed")
            edits += messageId to html
        }
        override fun removeButtons(chatId: Long, messageId: Long) { removed += messageId }
        val events = mutableListOf<String>()
        val markups = mutableListOf<Markup?>()
        var failControl = false

        override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
            offsets += offset
            return batches.removeFirst()()
        }

        override fun setMyCommands(chatId: Long, commands: List<BotCommand>) {
            events += "register:$chatId:${commands.single().command}"
            if (failControl) throw TelegramException("registration failed")
        }
        override fun setChatMenuButton(chatId: Long, text: String, webAppUrl: String) {
            events += "web:$chatId:$text:$webAppUrl"
            if (failControl) throw TelegramException("menu registration failed")
        }
        override fun answerCallbackQuery(id: String, text: String?) {
            events += "ack:$id:${text != null}"
            if (failControl) throw TelegramException("ack failed")
        }
        override fun sendMessage(chatId: Long, html: String, markup: Markup?): Long {
            if (failSend) throw TelegramException("Telegram sendMessage failed: 500 Internal")
            sent += chatId to html
            markups += markup
            return 100L + sent.size
        }
    }

    private val api = FakeApi()
    private val handled = mutableListOf<String>()
    private val sleeps = mutableListOf<Duration>()

    private fun poller(handler: (Long, String) -> String? = { _, text -> handled += text; "ответ на $text" }) =
        TelegramPoller(api, object : TelegramHandler {
            override val commands = listOf(BotCommand("help", "Справка"))
            override fun message(messageId: Long?, text: String, interactive: Boolean) =
                handler(checkNotNull(messageId), text)?.let { Reply(it, if (interactive) Markup.Remove else null) }
            override fun callback(queryId: String, data: String): (() -> Reply?)? {
                if (data != "n1:market") return null
                return { api.events += "run:$queryId"; Reply("рынок") }
            }
        }, owner) { sleeps += it }

    private fun update(id: Long, chatId: Long, text: String?) = Update(id, Message(id, Chat(chatId, "private"), text, 1, User(chatId)))

    private fun dialogPoller() = TelegramPoller(api, object : TelegramHandler {
        override val commands = emptyList<BotCommand>()
        override var checking = false
        override fun message(messageId: Long?, text: String, interactive: Boolean): Reply? {
            handled += text
            checking = text == "/check" || text == "TEST"
            return when (text) {
                "/digest" -> null
                "finish" -> Reply(text, checkStep = true)
                else -> Reply(text, checkStep = checking)
            }
        }
        override fun callback(queryId: String, data: String): (() -> Reply?)? = null
    }, owner)

    @Test
    fun `check steps and result replace one bot prompt but never replace the next report`() {
        val poller = dialogPoller()
        api.batches += { listOf(update(1, owner, "/check"), update(2, owner, "TEST"),
            update(3, owner, "finish"), update(4, owner, "/market")) }
        poller.pollOnce(null) shouldBe 5L
        api.sent.map { it.second } shouldBe listOf("/check", "/market")
        api.edits shouldBe listOf(101L to "TEST", 101L to "finish")
    }

    @Test
    fun `new check preserves previous report text and targets only the new message`() {
        val poller = TelegramPoller(api, object : TelegramHandler {
            override val commands = emptyList<BotCommand>()
            override val checking = true
            override fun message(messageId: Long?, text: String, interactive: Boolean) =
                Reply(text, checkStep = true, newCheck = text.startsWith("/check"))
            override fun callback(queryId: String, data: String): (() -> Reply?)? = null
        }, owner)
        api.batches += { listOf(update(1, owner, "/check first"), update(2, owner, "/check second"), update(3, owner, "details")) }
        poller.pollOnce(null)
        api.removed shouldBe listOf(101L)
        api.edits shouldBe listOf(102L to "details")
        api.sent.map { it.second } shouldBe listOf("/check first", "/check second")
    }

    @Test
    fun `abandoning a check removes only its own buttons even for silent digest delivery`() {
        val poller = dialogPoller()
        api.batches += { listOf(update(1, owner, "/check"), update(2, owner, "/digest")) }
        poller.pollOnce(null) shouldBe 3L
        api.removed shouldBe listOf(101L)
        api.sent.map { it.second } shouldBe listOf("/check")
    }

    @Test
    fun `failed edit recovers with a fresh prompt and does not repeat command work`() {
        val poller = dialogPoller()
        api.failEdit = true
        api.batches += { listOf(update(1, owner, "/check"), update(2, owner, "TEST")) }
        poller.pollOnce(null)
        api.failEdit = false
        api.batches += { listOf(update(3, owner, "finish")) }
        poller.pollOnce(3)
        api.sent.map { it.second } shouldBe listOf("/check", "TEST")
        api.edits shouldBe listOf(102L to "finish")
        handled shouldBe listOf("/check", "TEST", "finish")
    }

    @Test
    fun `failed registration does not stop polling or send a greeting`() {
        val poller = poller()
        api.failControl = true
        api.batches += { listOf(update(1, owner, "/help")) }
        api.batches += { poller.close(); emptyList() }
        poller.runLoop()
        api.events shouldBe listOf("register:1001:help")
        api.sent shouldBe listOf(owner to "ответ на /help")
    }

    @Test
    fun `enabled web app registers a menu button before polling`() {
        val poller = TelegramPoller(api, object : TelegramHandler {
            override val commands = listOf(BotCommand("help", "Справка"))
            override fun message(messageId: Long?, text: String, interactive: Boolean) = null
            override fun callback(queryId: String, data: String): (() -> Reply?)? = null
        }, owner, menuButton = WebAppMenuButton("Портфель", "https://invest.example/web/"))
        api.batches += { poller.close(); emptyList() }
        poller.runLoop()
        api.events shouldBe listOf("register:1001:help", "web:1001:Портфель:https://invest.example/web/")
    }

    @Test
    fun `a private message from another sender is not an owner input`() {
        api.batches += { listOf(Update(42, Message(3, Chat(owner, "private"), "/portfolio", 1, User(666)))) }
        poller().pollOnce(null) shouldBe 43L
        handled shouldBe emptyList()
        api.sent shouldBe emptyList()
    }

    @Test
    fun `only accessible owner callbacks run and failed acknowledgement does not replay work`() {
        val source = Message(8, Chat(owner, "private"), date = 10)
        val query = CallbackQuery("q", User(owner), source, "n1:market")
        api.failControl = true
        api.batches += { listOf(
            Update(1, callback = query.copy(from = User(2))),
            Update(2, callback = query.copy(message = source.copy(chat = Chat(2, "private")))),
            Update(3, callback = query.copy(message = source.copy(date = 0))),
            Update(4, callback = query.copy(message = null, inlineMessageId = "x")),
            Update(5, callback = query.copy(inlineMessageId = "x")),
            Update(6, source.copy(text = "/market"), query),
            Update(7, callback = query.copy(message = source.copy(chat = Chat(owner, "group")))),
            Update(8, callback = query.copy(id = "")),
            Update(9, callback = query.copy(id = "old", data = "old")),
            Update(10, callback = query),
            update(11, owner, "/help"),
        ) }
        poller().pollOnce(null) shouldBe 12L
        api.events shouldBe listOf("ack:old:true", "ack:q:false", "run:q")
        api.sent shouldBe listOf(owner to "рынок", owner to "ответ на /help")
    }

    @Test
    fun `replies to the owner, skips non-text messages and advances the offset`() {
        api.batches += { listOf(update(10, owner, "/help"), update(11, owner, null)) }

        poller().pollOnce(offset = null) shouldBe 12

        api.offsets shouldContainExactly listOf(null)
        api.sent shouldContainExactly listOf(owner to "ответ на /help")
    }

    @Test
    fun `ignores other chats`() {
        api.batches += { listOf(update(10, 666, "/help")) }

        poller().pollOnce(offset = 5) shouldBe 11

        handled shouldBe emptyList()
        api.sent shouldBe emptyList()
    }

    @Test
    fun `successful strict delivery is not copied through the poller reply path`() {
        var receivedId: Long? = null
        api.batches += { listOf(update(1, owner, "/digest")) }

        poller { id, _ -> receivedId = id; null }.pollOnce(null) shouldBe 2L

        receivedId shouldBe 1L
        api.sent shouldBe emptyList()
    }

    @Test
    fun `another chat cannot invoke handler even with repeated message id`() {
        api.batches += {
            listOf(update(1, 666, "/digest"), update(1, 666, "/calendar"), update(1, 666, "/dividends"),
                update(1, 666, "/income"), update(1, owner, "/help"))
        }

        poller().pollOnce(null) shouldBe 2L

        handled shouldContainExactly listOf("/help")
    }

    @Test
    fun `empty poll keeps the offset`() {
        api.batches += { emptyList() }

        poller().pollOnce(offset = 7) shouldBe 7
    }

    @Test
    fun `command failure replies with an error and the offset still advances`() {
        api.batches += { listOf(update(10, owner, "/portfolio")) }

        poller { _, _ -> error("database is down") }.pollOnce(offset = null) shouldBe 11

        api.sent shouldContainExactly listOf(owner to "Не удалось выполнить команду: внутренняя ошибка, подробности в логах.")
    }

    @Test
    fun `send failure does not stop the batch`() {
        api.failSend = true
        api.batches += { listOf(update(10, owner, "/help"), update(11, owner, "/portfolio")) }

        poller().pollOnce(offset = null) shouldBe 12

        handled shouldContainExactly listOf("/help", "/portfolio")
    }

    @Test
    fun `long replies are sent as several messages in order`() {
        val reply = (1..1000).joinToString("\n") { "строка $it" }
        api.batches += { listOf(update(10, owner, "/portfolio")) }

        poller { _, _ -> reply }.pollOnce(offset = null)

        api.markups shouldBe List(api.sent.size - 1) { null } + Markup.Remove
        api.sent.size shouldBe splitMessage(reply).size
        api.sent.joinToString("\n") { it.second } shouldBe reply
    }

    @Test
    fun `failed polls back off exponentially up to a minute and reset after success`() {
        val poller = poller()
        repeat(7) { api.batches += { throw TelegramException("Telegram getUpdates failed: Connection refused") } }
        api.batches += { emptyList() }
        api.batches += { throw TelegramException("Telegram getUpdates failed: Connection refused") }
        api.batches += { poller.close(); emptyList() }

        poller.runLoop()

        sleeps shouldContainExactly listOf(2L, 4L, 8L, 16L, 32L, 60L, 60L, 2L).map(Duration::ofSeconds)
    }
}
