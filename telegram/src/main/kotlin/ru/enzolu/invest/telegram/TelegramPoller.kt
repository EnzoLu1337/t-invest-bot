package ru.enzolu.invest.telegram

import java.time.Duration
import org.slf4j.LoggerFactory
import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.CallbackQuery
import ru.enzolu.invest.telegram.api.Markup
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.Update
import ru.enzolu.invest.telegram.api.WebAppMenuButton

interface TelegramHandler {
    val commands: List<BotCommand>
    val checking: Boolean get() = false
    fun message(messageId: Long?, text: String, interactive: Boolean = true): Reply?
    fun callback(queryId: String, data: String): (() -> Reply?)?
}

/**
 * Long-polling loop on its own daemon thread. Serves only [allowedChatId]; other chats are ignored (logged by id,
 * never by text). Handles one update at a time, so commands never run concurrently.
 */
class TelegramPoller(
    private val api: TelegramApi,
    private val handler: TelegramHandler,
    private val allowedChatId: Long,
    private val pollTimeoutSeconds: Int = 50,
    private val menuButton: WebAppMenuButton? = null,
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
        if (allowedChatId > 0) {
            try {
                api.setMyCommands(allowedChatId, handler.commands)
                menuButton?.let { api.setChatMenuButton(allowedChatId, it.text, it.url) }
            } catch (e: RuntimeException) {
                log.warn("Telegram menu registration failed: {}", e.javaClass.simpleName)
            }
        }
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

    // Only IDs returned by our own sendMessage are editable. Never trust a callback as an edit target.
    private var promptId: Long? = null

    private fun handle(update: Update) {
        val reply = try {
            val callback = update.callback
            if (callback != null) {
                if (update.message != null) return
                onCallback(callback)
            } else {
                val message = update.message ?: return
                val text = message.text ?: return
                if (message.chat.id != allowedChatId) {
                    log.warn("Ignored message from chat {}", message.chat.id)
                    return
                }
                val interactive = allowedChatId > 0
                if (interactive && (message.chat.type != "private" || message.from?.id != allowedChatId)) return
                handler.message(message.messageId, text, interactive)
            }
        } catch (e: Exception) {
            log.error("Command failed", e)
            Reply(COMMAND_FAILED)
        }
        if (reply?.newCheck == true || (!handler.checking && reply?.checkStep != true)) {
            promptId?.let(::removePromptButtons)
        }
        val previous = promptId
        if (reply == null) return
        try {
            val parts = splitMessage(reply.html)
            if (reply.checkStep && previous != null) {
                if (parts.size == 1) {
                    try {
                        api.editMessage(allowedChatId, previous, reply.html, reply.markup as? Markup.Inline)
                        if (!handler.checking) promptId = null
                        return
                    } catch (e: RuntimeException) {
                        log.warn("Telegram check edit failed: {}", e.javaClass.simpleName)
                    }
                }
                removePromptButtons(previous)
            }
            parts.forEachIndexed { index, html ->
                val id = api.sendMessage(allowedChatId, html, reply.markup.takeIf { index == parts.lastIndex })
                if (reply.checkStep && handler.checking && index == parts.lastIndex) promptId = id
            }
        } catch (e: RuntimeException) {
            log.warn("Telegram reply failed: {}", e.javaClass.simpleName)
        }
    }

    private fun removePromptButtons(id: Long) {
        promptId = null
        try {
            api.removeButtons(allowedChatId, id)
        } catch (e: RuntimeException) {
            log.warn("Telegram check cleanup failed: {}", e.javaClass.simpleName)
        }
    }

    private fun onCallback(query: CallbackQuery): Reply? {
        val source = query.message ?: return null
        if (allowedChatId <= 0 || query.from?.id != allowedChatId || source.chat.id != allowedChatId ||
            source.chat.type != "private" || source.date <= 0 || source.messageId <= 0 || query.id.isBlank() ||
            query.inlineMessageId != null || query.game != null) return null

        val work = query.data?.let { handler.callback(query.id, it) }
        val notice = if (work == null) "Кнопка устарела. Откройте /menu или начните заново: /check" else null
        try {
            api.answerCallbackQuery(query.id, notice)
        } catch (e: RuntimeException) {
            log.warn("Telegram callback acknowledgement failed: {}", e.javaClass.simpleName)
        }
        return work?.invoke()
    }

    private fun backoff(failures: Int): Duration =
        Duration.ofSeconds(minOf(MAX_BACKOFF_SECONDS, 1L shl minOf(failures, 6)))

    private companion object {
        val log = LoggerFactory.getLogger(TelegramPoller::class.java)
        const val MAX_BACKOFF_SECONDS = 60L
        const val COMMAND_FAILED = "Не удалось выполнить команду: внутренняя ошибка, подробности в логах."
    }
}
