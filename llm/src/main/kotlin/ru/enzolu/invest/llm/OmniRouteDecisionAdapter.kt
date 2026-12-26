package ru.enzolu.invest.llm

import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Duration
import okhttp3.OkHttpClient
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.UserMessage
import ru.enzolu.invest.domain.port.LlmTask
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
import ru.enzolu.invest.domain.digest.REVIEW_PROMPT_VERSION
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DecisionResponseCapture

/** One bounded, evidence-only structured commentary request to an explicitly configured OmniRoute route. */
class OmniRouteDecisionAdapter internal constructor(
    baseUrl: URI,
    apiKey: String,
    model: String,
    timeout: Duration = MAX_TIMEOUT,
    builder: OkHttpClient.Builder,
    meter: CallMeter? = null,
) : DecisionPort, DecisionResponseCapture {
    constructor(baseUrl: URI, apiKey: String, model: String, timeout: Duration = MAX_TIMEOUT, meter: CallMeter? = null) :
        this(baseUrl, apiKey, model, timeout, OkHttpClient.Builder(), meter)

    private val endpointBase = validateBaseUrl(baseUrl)
    private val configuredKey = apiKey.takeIf(String::isNotBlank) ?: invalidConfiguration("API key is required")
    private val configuredModel = model.takeIf(String::isNotBlank) ?: invalidConfiguration("Model is required")
    private val durationMillis = timeout.toMillis().takeIf {
        timeout.isPositive && timeout <= MAX_TIMEOUT && it > 0
    } ?: invalidConfiguration("Timeout must be between 1 millisecond and 2 minutes")
    private val promptText = resourceText("/digest/$DIGEST_PROMPT_VERSION.txt")
    // Portfolio review v3 was issued against the v9 base. Keep the evening-only guidance separate.
    private val reviewPrompt = resourceText("/digest/digest-decisions-v9.txt")
        .removePrefix("Ты комментируешь уже рассчитанную сводку портфеля. ") +
        "\n" + resourceText("/digest/$REVIEW_PROMPT_VERSION.txt")
    private val schemaText = resourceText("/digest/$DIGEST_PROMPT_VERSION.schema.json")
    private val chatModel = OmniRouteChatModel(endpointBase, configuredKey, durationMillis, builder, meter = meter)
    @Volatile private var lastResponse: String? = null

    override fun consumeLastResponse(): String? = lastResponse.also { lastResponse = null }

    override fun canIncludeScreen(request: DecisionRequest): Boolean = try {
        DecisionJson.encode(request).toByteArray(StandardCharsets.UTF_8).size <= MAX_REQUEST_BYTES
    } catch (_: IllegalArgumentException) {
        false
    }

    override fun decide(request: DecisionRequest): Commentary {
        lastResponse = null
        val encoded = try {
            DecisionJson.encode(request)
        } catch (_: Exception) {
            return Commentary.Absent(NoCommentary.DATA_OR_POLICY)
        }
        if (encoded.toByteArray(StandardCharsets.UTF_8).size > MAX_REQUEST_BYTES) {
            return Commentary.Absent(NoCommentary.INPUT_TOO_LARGE)
        }

        return try {
            val options = DigestOptionsBuilder().model(configuredModel).outputSchema(schemaText).build()
            val response = chatModel.call(
                Prompt(listOf(SystemMessage(if (request.portfolioReview) reviewPrompt else promptText), UserMessage(encoded)), options),
                if (request.portfolioReview) LlmTask.REVIEW else LlmTask.DIGEST,
            )
            val content = response.result?.output?.text ?: return Commentary.Absent(NoCommentary.INVALID_ENVELOPE)
            lastResponse = content
            val candidate = try {
                DecisionJson.decode(content)
            } catch (_: Exception) {
                return Commentary.Absent(NoCommentary.INVALID_RESPONSE)
            }
            Commentary.Valid(candidate)
        } catch (failure: OmniRouteCallException) {
            lastResponse = failure.diagnostic
            Commentary.Absent(failure.reason)
        } catch (_: Exception) {
            Commentary.Absent(NoCommentary.PROVIDER_FAILED)
        }
    }

    private fun resourceText(path: String): String =
        javaClass.getResource(path)?.openStream()?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            ?: invalidConfiguration("Required prompt resource is unavailable")

    private fun invalidConfiguration(message: String): Nothing = throw IllegalArgumentException(message)

    private class DigestOptionsBuilder : DefaultStructuredOutputChatOptions.Builder<DigestOptionsBuilder>()

    private companion object {
        const val MAX_REQUEST_BYTES = 65_536
        val MAX_TIMEOUT: Duration = Duration.ofMinutes(2)
    }
}

internal fun validateBaseUrl(uri: URI): URI {
    val localLoopback = uri.host == "127.0.0.1" || uri.host == "::1" || uri.host == "[::1]"
    val validScheme = uri.scheme.equals("https", ignoreCase = true) ||
        (uri.scheme.equals("http", ignoreCase = true) && localLoopback)
    val normalizedPath = uri.rawPath?.trimEnd('/')
    if (!uri.isAbsolute || !validScheme || uri.host.isNullOrBlank() || uri.userInfo != null ||
        uri.query != null || uri.fragment != null || normalizedPath != "/v1"
    ) throw IllegalArgumentException("OmniRoute base URL must be an HTTPS /v1 endpoint")
    return uri
}
