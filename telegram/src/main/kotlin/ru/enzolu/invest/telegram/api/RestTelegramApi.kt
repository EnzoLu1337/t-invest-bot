package ru.enzolu.invest.telegram.api

import java.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
            putJsonArray("allowed_updates") { add("message") }
        }
        return call("getUpdates", request, ListSerializer(Update.serializer())).result ?: emptyList()
    }

    override fun sendMessage(chatId: Long, html: String) {
        val request = buildJsonObject {
            put("chat_id", chatId)
            put("text", html)
            put("parse_mode", "HTML")
            putJsonObject("link_preview_options") { put("is_disabled", true) }
        }
        var retries = 0
        while (true) {
            val response = call("sendMessage", request, JsonElement.serializer(), throwOnError = false)
            if (response.ok) return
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
            throw TelegramException("Telegram $method failed: ${maskSecret(e.message ?: e.javaClass.simpleName, token)}")
        }
        val response = try {
            JSON.decodeFromString(ApiResponse.serializer(resultSerializer), body ?: "")
        } catch (e: IllegalArgumentException) {
            throw TelegramException("Telegram $method failed: unreadable response (${e.message})")
        }
        if (throwOnError && !response.ok) throw response.failure(method)
        return response
    }

    @Serializable
    private data class ApiResponse<T>(
        val ok: Boolean,
        val result: T? = null,
        @SerialName("error_code") val errorCode: Int? = null,
        val description: String? = null,
        val parameters: ResponseParameters? = null,
    ) {
        fun failure(method: String) = TelegramException("Telegram $method failed: $errorCode $description")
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
