package ru.enzolu.invest.telegram.api

import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import ru.enzolu.invest.domain.digest.SendOutcome
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** One-attempt digest delivery; ordinary Telegram replies continue through [RestTelegramApi]. */
class StrictTelegramDelivery internal constructor(
    baseUrl: String,
    token: String,
    private val chatId: Long,
    private val timeout: Duration,
    builder: OkHttpClient.Builder,
    private val buttons: Markup.Inline? = null,
) : ru.enzolu.invest.domain.port.DigestSender {
    constructor(
        baseUrl: String, token: String, chatId: Long, timeout: Duration = Duration.ofSeconds(15),
        buttons: Markup.Inline? = null,
    ) : this(baseUrl, token, chatId, timeout, OkHttpClient.Builder(), buttons)

    private val endpoint = "${baseUrl.trimEnd('/')}/bot$token/sendMessage"
    override val destination: String = sha256Hex("telegram-v1\n${baseUrl.trimEnd('/')}\n$token\n$chatId")
    // A canceled DNS lookup may still occupy a dispatcher worker. Bound outstanding calls as well as caller wait.
    private val slots = Semaphore(5)
    private val client = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(timeout)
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

    init {
        require(token.isNotBlank()) { "TELEGRAM_BOT_TOKEN is not set" }
        require(timeout.isPositive) { "timeout must be positive" }
        val uri = URI(baseUrl)
        val local = uri.host.equals("localhost", ignoreCase = true) || uri.host == "127.0.0.1" ||
            uri.host == "::1" || uri.host == "[::1]"
        val secure = uri.scheme.equals("https", ignoreCase = true)
        val localHttp = uri.scheme.equals("http", ignoreCase = true) && local
        require(uri.isAbsolute && !uri.isOpaque && !uri.host.isNullOrBlank() && (secure || localHttp)) {
            "Telegram endpoint must use HTTPS"
        }
    }

    override fun send(html: String, finalPart: Boolean): SendOutcome = try {
        val payload = buildJsonObject {
            put("chat_id", chatId)
            put("text", html)
            put("parse_mode", "HTML")
            if (finalPart && buttons != null) put("reply_markup", buttons.json())
            putJsonObject("link_preview_options") { put("is_disabled", true) }
        }
        val attempt = Attempt(System.nanoTime() + timeout.toNanos())
        val request = Request.Builder()
            .url(endpoint)
            .tag(Attempt::class.java, attempt)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        sendWithinDeadline(client.newCall(request), attempt)
    } catch (_: Exception) {
        SendOutcome.Unknown
    }

    private fun sendWithinDeadline(call: Call, attempt: Attempt): SendOutcome {
        if (Thread.currentThread().isInterrupted || !slots.tryAcquire()) return SendOutcome.Unknown
        val result = CompletableFuture<SendOutcome>()
        try {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    slots.release()
                    result.complete(SendOutcome.Unknown)
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = try {
                        response.use(::readOutcome)
                    } catch (_: Exception) {
                        SendOutcome.Unknown
                    } finally {
                        slots.release()
                    }
                    result.complete(outcome)
                }
            })
        } catch (e: RuntimeException) {
            slots.release()
            throw e
        }
        return try {
            val outcome = result.get(attempt.remainingNanos(), NANOSECONDS)
            if (attempt.remainingNanos() <= 0L) throw TimeoutException()
            outcome
        } catch (_: TimeoutException) {
            call.cancel()
            SendOutcome.Unknown
        } catch (_: InterruptedException) {
            call.cancel()
            Thread.currentThread().interrupt()
            SendOutcome.Unknown
        }
    }

    private fun readOutcome(response: Response): SendOutcome {
        val body = response.body.byteStream().readNBytes(MAX_RESPONSE_BYTES + 1)
        if (body.size > MAX_RESPONSE_BYTES) return SendOutcome.Unknown
        val text = decodeUtf8(body) ?: return SendOutcome.Unknown
        return classify(response.code, text)
    }

    private fun classify(status: Int, body: String): SendOutcome {
        val json = JSON.readTree(body)?.takeIf(JsonNode::isObject) ?: return SendOutcome.Unknown
        val ok = json.get("ok")?.takeIf(JsonNode::isBoolean)?.asBoolean() ?: return SendOutcome.Unknown
        if (ok) {
            if (status !in 200..299 || json.has("error_code") || json.has("parameters")) return SendOutcome.Unknown
            val id = json.get("result")?.get("message_id")?.positiveInteger() ?: return SendOutcome.Unknown
            return SendOutcome.Accepted(id)
        }
        if (json.has("result") || json.get("error_code")?.positiveInteger() != status.toLong()) return SendOutcome.Unknown
        if (status == TOO_MANY_REQUESTS) {
            val retryAfter = json.get("parameters")?.get("retry_after")?.positiveInteger() ?: return SendOutcome.Unknown
            return SendOutcome.RetryAfter(retryAfter)
        }
        return if (status in PERMANENT_ERRORS) SendOutcome.Rejected else SendOutcome.Unknown
    }

    private fun JsonNode.positiveInteger(): Long? =
        takeIf { isIntegralNumber && canConvertToLong() }?.asLong()?.takeIf { it > 0 }

    private fun decodeUtf8(bytes: ByteArray): String? = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private class Attempt(private val deadlineNanos: Long) {
        val used = AtomicBoolean()
        fun remainingNanos(): Long = deadlineNanos - System.nanoTime()
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 65_536
        const val TOO_MANY_REQUESTS = 429
        val PERMANENT_ERRORS = setOf(400, 401, 403, 404)
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()

        fun sha256Hex(value: String): String = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)),
        )
    }
}
