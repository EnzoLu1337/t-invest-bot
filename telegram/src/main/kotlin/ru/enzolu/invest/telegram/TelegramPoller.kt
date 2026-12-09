package ru.enzolu.invest.telegram

import java.time.Duration
import org.slf4j.LoggerFactory
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.Update

/**
 * Long-polling loop on its own daemon thread. Serves only [allowedChatId]; other chats are ignored (logged by id,
 * never by text). Handles one update at a time, so commands never run concurrently.
 */
class TelegramPoller(
    private val api: TelegramApi,
    private val handler: (Long, String) -> String?,
    private val allowedChatId: Long,
    private val pollTimeoutSeconds: Int = 50,
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) : AutoCloseable {

    @Volatile
    private var running = false

    @Volatile
    private var thread: Thread? = null

    fun start() {
        check(thread == null) { "Poller already started" }
        running = true
        thread = Thread(::runLoop, "telegram-poller").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        running = false
        thread?.interrupt()
    }

    /** Polls until [close]; transport failures back off 2, 4, 8 … 60 s. */
    internal fun runLoop() {
        running = true
        var offset: Long? = null
        var failures = 0
        while (running) {
            try {
                offset = pollOnce(offset)
                failures = 0
            } catch (e: InterruptedException) {
                return
            } catch (e: RuntimeException) {
                failures++
                // TelegramException messages are sanitized by TelegramApi. Do not log incoming message text here.
                log.warn("Telegram polling failed", e)
                try {
                    sleeper(backoff(failures))
                } catch (interrupted: InterruptedException) {
                    return
                }
            }
        }
    }

    /** Fetches and handles one batch; returns the offset for the next call. */
    fun pollOnce(offset: Long?): Long? {
        var next = offset
        api.getUpdates(offset, pollTimeoutSeconds).forEach { update ->
            next = update.updateId + 1
            handle(update)
        }
        return next
    }

    private fun handle(update: Update) {
        val message = update.message ?: return
        val text = message.text ?: return
        if (message.chat.id != allowedChatId) {
            log.warn("Ignored message from chat {}", message.chat.id)
            return
        }
        val reply = try {
            handler(message.messageId, text)
        } catch (e: Exception) {
            log.error("Command failed", e)
            COMMAND_FAILED
        }
        if (reply == null) return
        try {
            splitMessage(reply).forEach { api.sendMessage(message.chat.id, it) }
        } catch (e: RuntimeException) {
            log.warn("Reply not sent: {}", e.message)
        }
    }

    private fun backoff(failures: Int): Duration =
        Duration.ofSeconds(minOf(MAX_BACKOFF_SECONDS, 1L shl minOf(failures, 6)))

    private companion object {
        val log = LoggerFactory.getLogger(TelegramPoller::class.java)
        const val MAX_BACKOFF_SECONDS = 60L
        const val COMMAND_FAILED = "Не удалось выполнить команду: внутренняя ошибка, подробности в логах."
    }
}
