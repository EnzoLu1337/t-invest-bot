package ru.enzolu.invest.telegram

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
import org.junit.jupiter.api.Test
import ru.enzolu.invest.telegram.api.Chat
import ru.enzolu.invest.telegram.api.Message
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.TelegramException
import ru.enzolu.invest.telegram.api.Update

class TelegramPollerTest {

    private val owner = 1001L

    private class FakeApi : TelegramApi {
        val batches = ArrayDeque<() -> List<Update>>()
        val offsets = mutableListOf<Long?>()
        val sent = mutableListOf<Pair<Long, String>>()
        var failSend = false

        override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
            offsets += offset
            return batches.removeFirst()()
        }

        override fun sendMessage(chatId: Long, html: String) {
            if (failSend) throw TelegramException("Telegram sendMessage failed: 500 Internal")
            sent += chatId to html
        }
    }

    private val api = FakeApi()
    private val handled = mutableListOf<String>()
    private val sleeps = mutableListOf<Duration>()

    private fun poller(handler: (Long, String) -> String? = { _, text -> handled += text; "ответ на $text" }) =
        TelegramPoller(api, handler, owner) { sleeps += it }

    private fun update(id: Long, chatId: Long, text: String?) = Update(id, Message(id, Chat(chatId), text))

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
