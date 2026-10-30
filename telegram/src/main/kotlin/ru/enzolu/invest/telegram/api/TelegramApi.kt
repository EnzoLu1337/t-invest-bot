package ru.enzolu.invest.telegram.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The two Bot API methods the bot uses. Implementations never put the bot token into exception messages. */
interface TelegramApi {
    /** Long-polls for new messages; returns an empty list when [timeoutSeconds] elapse without updates. */
    fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update>

    /** Sends one message in HTML parse mode; [html] must fit Telegram's 4096-character limit. */
    fun sendMessage(chatId: Long, html: String)
}

class TelegramException(message: String) : RuntimeException(message)

/** Only `message` updates are requested; other update kinds arrive with [message] = null. */
@Serializable
data class Update(@SerialName("update_id") val updateId: Long, val message: Message? = null)

@Serializable
data class Message(@SerialName("message_id") val messageId: Long, val chat: Chat, val text: String? = null)

@Serializable
data class Chat(val id: Long)
