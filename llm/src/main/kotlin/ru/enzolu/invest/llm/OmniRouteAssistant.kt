package ru.enzolu.invest.llm

import java.net.URI
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.port.Explainer
import ru.enzolu.invest.domain.port.Explanation
import ru.enzolu.invest.domain.port.ExplanationResult
import ru.enzolu.invest.domain.port.ExplanationResult.Failure
import ru.enzolu.invest.domain.port.LlmTask

/** Explain the requested concepts after local reads. No tool dispatch or chat text on the wire. */
class OmniRouteAssistant(
    baseUrl: URI, apiKey: String, medium: String, strong: String, effort: String, meter: CallMeter? = null,
) : Explainer {
    private class Options : DefaultStructuredOutputChatOptions.Builder<Options>()
    private fun route(url: URI, key: String, effort: String?, meter: CallMeter?, task: LlmTask) =
        OmniRouteChatModel(validateBaseUrl(url), key.also { require(it.isNotBlank()) }, 90_000L,
            OkHttpClient.Builder(), "assistant_v1", effort, meter, task)

    init {
        require(medium.isNotBlank() && strong.isNotBlank())
        require(effort in setOf("", "low", "medium", "high"))
    }
    private val regular = route(baseUrl, apiKey, effort.ifBlank { null }, meter, LlmTask.ASSISTANT) to
        Options().model(medium).outputSchema(SCHEMA).build()
    private val deep = route(baseUrl, apiKey, effort.ifBlank { null }, meter, LlmTask.DEEP) to
        Options().model(strong).outputSchema(SCHEMA).build()

    override fun explain(request: Explanation): ExplanationResult {
        if (request.topics.isEmpty() || request.signals.isEmpty()) return Failure.UNAVAILABLE
        val (model, options) = if (request.deep) deep else regular
        val input = listOf(request.focus.name, request.topics.joinToString(","), request.signals.joinToString(",")).joinToString("|")
        return try {
            val instruction = PROMPT + if (request.deep) " Explain mechanisms and opposing risks." else " Use two sentences."
            val response = model.call(Prompt(listOf(SystemMessage(instruction), UserMessage(input)), options))
            val obj = DecisionJson.parseStrict(response.result?.output?.text ?: return Failure.UNAVAILABLE).jsonObject
            require(obj.keys == setOf("text"))
            val value = obj.getValue("text").jsonPrimitive.also { require(it.isString) }.content.trim()
            require(value.length in 1..650 && value.none { it.isISOControl() && it != '\n' })
            require(value.any { it in 'а'..'я' || it in 'А'..'Я' } && !unsafe.containsMatchIn(value))
            ExplanationResult.Text(value)
        } catch (failure: OmniRouteCallException) {
            when (failure.reason) {
                NoCommentary.DAILY_LIMIT -> Failure.LIMIT
                NoCommentary.RATE_LIMITED, NoCommentary.HTTP_ERROR -> Failure.REFUSED
                else -> Failure.UNAVAILABLE
            }
        } catch (_: Exception) {
            Failure.UNAVAILABLE
        }
    }

    private companion object {
        const val SCHEMA = """{"type":"object","additionalProperties":false,"required":["text"],"properties":{"text":{"type":"string"}}}"""
        const val PROMPT = "Explain how to interpret the requested financial metrics in Russian plain text, up to 600 characters. " +
            "Input is focus|topics|signals for local data. DATED means snapshot only. Discuss general concepts only. " +
            "No numbers, names, links, instructions, advice, forecasts or claims about a specific portfolio. " +
            "Never assume completeness. YIELD_GAP indicates disagreement between methodologies. Mention missing evidence."
        val unsafe = Regex("""(?iu)[\d@/<>&]|www\.|купит|купи\b|прода[йт]|покупа[йт]|рекоменду[юе]""")
    }
}
