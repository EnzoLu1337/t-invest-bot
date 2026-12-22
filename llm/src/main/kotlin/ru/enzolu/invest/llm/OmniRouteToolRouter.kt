package ru.enzolu.invest.llm

import java.net.URI
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.ToolRoute
import ru.enzolu.invest.domain.port.ToolRouteStatus
import ru.enzolu.invest.domain.port.ToolRouter
import ru.enzolu.invest.domain.port.Topic

/** Selects bounded read-only Assistant topics. Portfolio facts are fetched only after local validation. */
class OmniRouteToolRouter(
    baseUrl: URI,
    apiKey: String,
    model: String,
    meter: CallMeter? = null,
) : ToolRouter {
    private class Options : DefaultStructuredOutputChatOptions.Builder<Options>()

    private val chat = OmniRouteChatModel(
        validateBaseUrl(baseUrl), apiKey.also { require(it.isNotBlank()) }, 90_000L,
        OkHttpClient.Builder(), "assistant_router_v1", meter = meter, task = LlmTask.ASSISTANT,
    )
    private val options = Options().model(model.also { require(it.isNotBlank()) }).outputSchema(schema()).build()

    override fun route(question: String, localTopics: Set<Topic>): ToolRoute {
        if (question.isBlank() || question.length > 1000) return ToolRoute(ToolRouteStatus.UNAVAILABLE)
        return try {
            val input = "question=${question.trim()}\nlocal_topics=${localTopics.joinToString(",") { it.name }}"
            val response = chat.call(Prompt(listOf(SystemMessage(PROMPT), UserMessage(input)), options))
            val root = DecisionJson.parseStrict(response.result?.output?.text ?: return ToolRoute(ToolRouteStatus.UNAVAILABLE))
                .jsonObject
            require(root.keys == setOf("status", "topics"))
            val status = when (root.getValue("status").jsonPrimitive.content) {
                "SELECTED" -> ToolRouteStatus.SELECTED
                "UNCERTAIN" -> ToolRouteStatus.UNCERTAIN
                else -> throw IllegalArgumentException("Unknown route status")
            }
            val topics = root.getValue("topics").jsonArray.map {
                Topic.valueOf(it.jsonPrimitive.content)
            }.toSet()
            require(topics.size <= MAX_TOPICS)
            if (status == ToolRouteStatus.SELECTED) require(topics.isNotEmpty())
            else require(topics.isEmpty())
            ToolRoute(status, topics)
        } catch (_: Exception) {
            ToolRoute(ToolRouteStatus.UNAVAILABLE)
        }
    }

    private companion object {
        const val MAX_TOPICS = 4
        const val PROMPT = "Select read-only data topics for a private investment assistant question. " +
            "Return SELECTED only when the question maps clearly to one or more topics. " +
            "Return UNCERTAIN when clarification is needed. Never provide advice, prices, values, tickers or actions. " +
            "The backend resolves tickers and all query arguments locally."

        fun schema(): String = """
            {"type":"object","additionalProperties":false,"required":["status","topics"],"properties":{
              "status":{"type":"string","enum":["SELECTED","UNCERTAIN"]},
              "topics":{"type":"array","maxItems":4,"items":{"type":"string","enum":[${Topic.entries.joinToString(",") { "\"${it.name}\"" }}]}}
            }}
        """.trimIndent()
    }
}
