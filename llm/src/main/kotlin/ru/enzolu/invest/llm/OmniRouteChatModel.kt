package ru.enzolu.invest.llm

import ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.port.LlmTask

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.MessageType
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions
import org.springframework.ai.model.tool.StructuredOutputChatOptions
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Private one-attempt OpenAI-compatible transport for structured model requests. */
internal class OmniRouteChatModel(
    private val baseUrl: URI,
    private val apiKey: String,
    private val timeoutMillis: Long,
    builder: OkHttpClient.Builder,
    private val schemaName: String = DIGEST_PROMPT_VERSION.replace('-', '_'),
    private val reasoningEffort: String? = "high",
    private val meter: CallMeter? = null,
    private val task: LlmTask = LlmTask.DIGEST,
) : ChatModel {
    private val endpoint = "${baseUrl.toString().trimEnd('/')}/chat/completions"
    // A canceled DNS lookup may still occupy a dispatcher worker. Bound outstanding calls as well as caller wait.
    private val slots = Semaphore(5)
    private val client = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        // Non-streaming completions can be silent until the entire answer is ready.
        .readTimeout(timeoutMillis, MILLISECONDS)
        .callTimeout(timeoutMillis, MILLISECONDS)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val attempt = request.tag(Attempt::class.java) ?: throw IOException()
            if (!attempt.used.compareAndSet(false, true)) throw IOException()
            // DNS may have finished after the caller stopped waiting.
            if (chain.call().isCanceled() || attempt.remainingNanos() <= 0L) throw IOException()
            val response = chain.proceed(request)
            // A 503 cannot be retried here. Remove the header before OkHttp parses it for follow-ups.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }
        .build()

    override fun call(prompt: Prompt): ChatResponse = call(prompt, task)

    internal fun call(prompt: Prompt, task: LlmTask): ChatResponse {
        try {
            val options = prompt.options as? StructuredOutputChatOptions ?: throw OmniRouteCallException()
            val schemaText = options.outputSchema ?: throw OmniRouteCallException()
            val schema = DecisionJson.parseStrict(schemaText).jsonObject
            val messages = prompt.instructions.map { message ->
                val role = when (message.messageType) {
                    MessageType.SYSTEM -> "system"
                    MessageType.USER -> "user"
                    else -> throw OmniRouteCallException()
                }
                role to message.text
            }
            if (messages.size != 2 || messages.map { it.first } != listOf("system", "user")) {
                throw OmniRouteCallException()
            }
            val model = options.model ?: throw OmniRouteCallException()
            val requestBody = buildJsonObject {
                put("model", model)
                reasoningEffort?.let { put("reasoning_effort", it) }
                put("stream", false)
                putJsonArray("messages") {
                    messages.forEach { (role, content) ->
                        add(buildJsonObject {
                            put("role", role)
                            put("content", content)
                        })
                    }
                }
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", schemaName)
                        put("strict", true)
                        put("schema", schema)
                    }
                }
            }
            val attempt = Attempt(System.nanoTime() + MILLISECONDS.toNanos(timeoutMillis))
            val request = Request.Builder()
                .url(endpoint)
                .tag(Attempt::class.java, attempt)
                .header("Authorization", "Bearer $apiKey")
                .header("X-OmniRoute-No-Cache", "true")
                .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val content = meter.track(task, model) { measurement ->
                callWithinDeadline(client.newCall(request), attempt, measurement)
            }
            return ChatResponse(listOf(Generation(AssistantMessage(content))))
        } catch (e: OmniRouteCallException) {
            throw e
        } catch (_: Exception) {
            throw OmniRouteCallException()
        }
    }

    private fun callWithinDeadline(call: Call, attempt: Attempt, measurement: Measurement): String {
        if (Thread.currentThread().isInterrupted || !slots.tryAcquire()) throw OmniRouteCallException()
        val result = CompletableFuture<String>()
        try {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    slots.release()
                    result.completeExceptionally(attempt.transportFailure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        result.complete(response.use { readContent(it, measurement) })
                    } catch (failure: OmniRouteCallException) {
                        result.completeExceptionally(failure)
                    } catch (failure: IOException) {
                        result.completeExceptionally(attempt.transportFailure(failure))
                    } catch (_: Exception) {
                        result.completeExceptionally(OmniRouteCallException())
                    } finally {
                        slots.release()
                    }
                }
            })
        } catch (e: RuntimeException) {
            slots.release()
            throw e
        }
        return try {
            val content = result.get(attempt.remainingNanos(), NANOSECONDS)
            if (attempt.remainingNanos() <= 0L) throw TimeoutException()
            content
        } catch (failure: ExecutionException) {
            throw (failure.cause as? OmniRouteCallException ?: OmniRouteCallException())
        } catch (_: TimeoutException) {
            call.cancel()
            throw OmniRouteCallException(NoCommentary.TIMEOUT)
        } catch (_: InterruptedException) {
            call.cancel()
            Thread.currentThread().interrupt()
            throw OmniRouteCallException()
        }
    }

    private fun readContent(response: Response, measurement: Measurement): String {
        measurement.headers(response)
        when (response.code) {
            in 200..299 -> Unit
            429 -> throw OmniRouteCallException(NoCommentary.RATE_LIMITED, "HTTP status 429")
            in 500..599 -> throw OmniRouteCallException(NoCommentary.SERVER_ERROR, "HTTP status ${response.code}")
            else -> throw OmniRouteCallException(NoCommentary.HTTP_ERROR, "HTTP status ${response.code}")
        }
        val body = response.body.byteStream().readNBytes(MAX_RESPONSE_BYTES + 1)
        if (body.size > MAX_RESPONSE_BYTES) throw OmniRouteCallException(NoCommentary.RESPONSE_TOO_LARGE)
        return decodeEnvelope(decodeUtf8(body) ?: invalidEnvelope(), measurement)
    }

    private fun invalidEnvelope(): Nothing = throw OmniRouteCallException(NoCommentary.INVALID_ENVELOPE)

    private fun decodeEnvelope(text: String, measurement: Measurement): String {
        // Jackson parser failures are not network failures, even when reading an HTTP response.
        val root = try {
            readStrict(text)
        } catch (_: Exception) {
            invalidEnvelope()
        } ?: invalidEnvelope()
        measurement.tokens(root.get("usage"))
        val choices = root.get("choices")?.takeIf(JsonNode::isArray) ?: invalidEnvelope()
        if (choices.size() != 1) invalidEnvelope()
        val choice = choices.get(0)
        if (choice.get("finish_reason")?.textOrNull() != "stop") invalidEnvelope()
        val message = choice.get("message")?.takeIf(JsonNode::isObject) ?: invalidEnvelope()
        if (message.get("role")?.textOrNull() != "assistant") invalidEnvelope()
        if (message.get("refusal") != null && !message.get("refusal").isNull) invalidEnvelope()
        if (message.get("tool_calls") != null) invalidEnvelope()
        return message.get("content")?.textOrNull() ?: invalidEnvelope()
    }

    private fun readStrict(text: String): JsonNode? = mapper.readTree(text)

    private fun JsonNode.textOrNull(): String? = takeIf { it.isString }?.asString()

    private fun decodeUtf8(bytes: ByteArray): String? = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private class Attempt(private val deadlineNanos: Long) {
        val used = AtomicBoolean()
        fun remainingNanos(): Long = deadlineNanos - System.nanoTime()

        fun transportFailure(error: IOException) = OmniRouteCallException(
            if (error is SocketTimeoutException || remainingNanos() <= 0L) NoCommentary.TIMEOUT else NoCommentary.NETWORK_ERROR,
        )
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 65_536
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val mapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()
    }
}

internal class OmniRouteCallException(
    val reason: NoCommentary = NoCommentary.PROVIDER_FAILED,
    val diagnostic: String? = null,
) :
    RuntimeException("OmniRoute request failed")
