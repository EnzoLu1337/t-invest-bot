package ru.enzolu.invest.telegram.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Implementations never put the bot token or raw responses into exception messages. */
interface TelegramApi {
    fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update>
    fun sendMessage(chatId: Long, html: String, markup: Markup? = null): Long?
    fun editMessage(chatId: Long, messageId: Long, html: String, markup: Markup.Inline?)
    fun removeButtons(chatId: Long, messageId: Long)
    fun setMyCommands(chatId: Long, commands: List<BotCommand>)
    fun setChatMenuButton(chatId: Long, text: String, webAppUrl: String) {}
    fun answerCallbackQuery(id: String, text: String? = null)
}

class TelegramException(message: String) : RuntimeException(message)

@Serializable
data class BotCommand(val command: String, val description: String)

data class WebAppMenuButton(val text: String, val url: String)

@Serializable
data class Update(
    @SerialName("update_id") val updateId: Long,
    val message: Message? = null,
    @SerialName("callback_query") val callback: CallbackQuery? = null,
)

@Serializable
data class CallbackQuery(
    val id: String = "",
    val from: User? = null,
    val message: Message? = null,
    val data: String? = null,
    @SerialName("inline_message_id") val inlineMessageId: String? = null,
    @SerialName("game_short_name") val game: String? = null,
)

@Serializable
data class User(val id: Long)

@Serializable
data class Message(
    @SerialName("message_id") val messageId: Long,
    val chat: Chat,
    val text: String? = null,
    val date: Long = 0,
    val from: User? = null,
)

@Serializable
data class Chat(val id: Long, val type: String? = null)
