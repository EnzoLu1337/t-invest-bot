package ru.enzolu.invest.telegram.api

import java.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

/**
 * Bot API client. The [builder] must carry a request factory whose read timeout exceeds the long-poll timeout;
 * tests bind `MockRestServiceServer` to it instead.
 */
class RestTelegramApi(
    builder: RestClient.Builder,
    baseUrl: String,
    private val token: String,
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) : TelegramApi {
    init {
        require(token.isNotBlank()) { "TELEGRAM_BOT_TOKEN is not set" }
    }

    private val client = builder.baseUrl("${baseUrl.trimEnd('/')}/bot$token").build()

    override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
        val request = buildJsonObject {
            if (offset != null) put("offset", offset)
            put("timeout", timeoutSeconds)
            putJsonArray("allowed_updates") { add("message"); add("callback_query") }
        }
        return call("getUpdates", request, ListSerializer(Update.serializer())).result ?: emptyList()
    }

    override fun setMyCommands(chatId: Long, commands: List<BotCommand>) {
        require(chatId > 0)
        booleanCall("setMyCommands", buildJsonObject {
            putJsonObject("scope") { put("type", "chat"); put("chat_id", chatId) }
            put("commands", JSON.encodeToJsonElement(commands))
        })
    }

    override fun setChatMenuButton(chatId: Long, text: String, webAppUrl: String) {
        require(chatId > 0)
        require(text.isNotBlank() && webAppUrl.startsWith("https://"))
        booleanCall("setChatMenuButton", buildJsonObject {
            put("chat_id", chatId)
            putJsonObject("menu_button") {
                put("type", "web_app")
                put("text", text)
                putJsonObject("web_app") { put("url", webAppUrl) }
            }
        })
    }

    override fun answerCallbackQuery(id: String, text: String?) {
        booleanCall("answerCallbackQuery", buildJsonObject {
            put("callback_query_id", id)
            if (text != null) put("text", text)
        })
    }

    private fun booleanCall(method: String, request: JsonObject) {
        val response = call(method, request, Boolean.serializer())
        if (response.result != true) throw response.failure(method)
    }

    @Serializable
    private data class SentMessage(@SerialName("message_id") val id: Long? = null)

    private fun payload(chatId: Long, html: String, markup: Markup?, messageId: Long? = null) = buildJsonObject {
        put("chat_id", chatId)
        if (messageId != null) put("message_id", messageId)
        put("text", html)
        put("parse_mode", "HTML")
        markup?.let { put("reply_markup", it.json()) }
        putJsonObject("link_preview_options") { put("is_disabled", true) }
    }

    override fun editMessage(chatId: Long, messageId: Long, html: String, markup: Markup.Inline?) {
        val request = payload(chatId, html, markup ?: Markup.Inline(emptyList()), messageId)
        call("editMessageText", request, SentMessage.serializer())
    }

    override fun removeButtons(chatId: Long, messageId: Long) {
        val request = buildJsonObject {
            put("chat_id", chatId)
            put("message_id", messageId)
            put("reply_markup", Markup.Inline(emptyList()).json())
        }
        call("editMessageReplyMarkup", request, SentMessage.serializer())
    }

    override fun sendMessage(chatId: Long, html: String, markup: Markup?): Long? {
        val request = payload(chatId, html, markup)
        var retries = 0
        while (true) {
            val response = call("sendMessage", request, SentMessage.serializer(), throwOnError = false)
            if (response.ok) return response.result?.id?.takeIf { it > 0 }
            val retryAfter = response.parameters?.retryAfter
            if (response.errorCode != TOO_MANY_REQUESTS || retryAfter == null || retries == MAX_RETRIES) {
                throw response.failure("sendMessage")
            }
            retries++
            sleeper(Duration.ofSeconds(retryAfter.coerceIn(1, MAX_RETRY_AFTER_SECONDS)))
        }
    }

    private fun <T> call(
        method: String,
        request: JsonObject,
        resultSerializer: KSerializer<T>,
        throwOnError: Boolean = true,
    ): ApiResponse<T> {
        val body = try {
            client.post().uri("/{method}", method)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request.toString())
                .exchange<String?>({ _, response -> response.bodyTo(String::class.java) }, true)
        } catch (e: RestClientException) {
            throw TelegramException("Telegram $method failed: ${e.javaClass.simpleName}")
        }
        val response = try {
            JSON.decodeFromString(ApiResponse.serializer(resultSerializer), body ?: "")
        } catch (e: IllegalArgumentException) {
            throw TelegramException("Telegram $method failed: unreadable response")
        }
        if (throwOnError && !response.ok) throw response.failure(method)
        return response
    }

    @Serializable
    private data class ApiResponse<T>(
        val ok: Boolean,
        val result: T? = null,
        @SerialName("error_code") val errorCode: Int? = null,
        val parameters: ResponseParameters? = null,
    ) {
        fun failure(method: String) = TelegramException("Telegram $method failed: $errorCode")
    }

    @Serializable
    private data class ResponseParameters(@SerialName("retry_after") val retryAfter: Long? = null)

    private companion object {
        const val TOO_MANY_REQUESTS = 429
        const val MAX_RETRIES = 3
        const val MAX_RETRY_AFTER_SECONDS = 60L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
