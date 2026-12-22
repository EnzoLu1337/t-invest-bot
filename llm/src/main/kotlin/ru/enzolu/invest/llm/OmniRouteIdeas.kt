package ru.enzolu.invest.llm

import java.net.URI
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.model.tool.DefaultStructuredOutputChatOptions
import ru.enzolu.invest.domain.port.IdeaAction
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.IdeaAdvisor
import ru.enzolu.invest.domain.port.IdeaCase
import ru.enzolu.invest.domain.port.IdeaRisk
import ru.enzolu.invest.domain.port.IdeaSupport
import ru.enzolu.invest.domain.port.IdeaThesis

/** One bounded request. No identifiers, personal data, untrusted text or free-form output. */
class OmniRouteIdeas(
    baseUrl: URI, apiKey: String, model: String, reasoningEffort: String = "high", meter: CallMeter? = null,
) : IdeaAdvisor {
    private class Options : DefaultStructuredOutputChatOptions.Builder<Options>()
    private val chat = OmniRouteChatModel(validateBaseUrl(baseUrl), apiKey.also { require(it.isNotBlank()) },
        120_000L, OkHttpClient.Builder(), "ideas_v1", meter = meter, task = LlmTask.IDEAS,
        reasoningEffort = reasoningEffort.takeIf(String::isNotBlank)?.also {
            require(it in setOf("low", "medium", "high")) { "Invalid reasoning effort" }
        })
    private val options = Options().model(model.also { require(it.isNotBlank()) }).outputSchema(schema()).build()

    override fun review(candidates: List<IdeaCase>): List<IdeaThesis>? {
        if (candidates.size !in 1..5) return null
        val input = buildJsonArray {
            candidates.forEachIndexed { index, item ->
                add(buildJsonObject {
                    put("ref", "I${index + 1}")
                    put("kind", item.kind.name)
                    putJsonArray("supports") { item.supports.forEach { add(JsonPrimitive(it.name)) } }
                    putJsonArray("risks") { item.risks.forEach { add(JsonPrimitive(it.name)) } }
                })
            }
        }.toString()
        return try {
            val result = chat.call(Prompt(listOf(SystemMessage(INSTRUCTIONS), UserMessage(input)), options))
            val root = DecisionJson.parseStrict(result.result?.output?.text ?: return null).jsonObject
            require(root.keys == setOf("ideas"))
            val rows = root.getValue("ideas").jsonArray
            require(rows.size == candidates.size)
            rows.map { row ->
                val fields = row.jsonObject
                require(fields.keys == setOf("ref", "action", "support", "risk"))
                fun value(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
                IdeaThesis(value("ref"), IdeaAction.valueOf(value("action")),
                    IdeaSupport.valueOf(value("support")), IdeaRisk.valueOf(value("risk")))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun schema(): String {
        fun choices(values: List<String>) = """{"type":"string","enum":${buildJsonArray {
            values.forEach { add(JsonPrimitive(it)) }
        }}}"""
        return """
            {"type":"object","additionalProperties":false,"required":["ideas"],"properties":{
              "ideas":{"type":"array","items":{"type":"object","additionalProperties":false,
                "required":["ref","action","support","risk"],"properties":{
                  "ref":${choices((1..5).map { "I$it" })},
                  "action":${choices(IdeaAction.entries.map { it.name })},
                  "support":${choices(IdeaSupport.entries.map { it.name })},
                  "risk":${choices(IdeaRisk.entries.map { it.name })}
                }}}}}
        """.trimIndent()
    }

    private companion object {
        const val INSTRUCTIONS = "Prioritize further research only. Return every ref exactly once, strongest first. " +
            "Select one material support and the most important opposing risk from that same ref's lists. " +
            "WATCH when evidence warrants tracking. DEFER when uncertainty outweighs support. " +
            "Price discounts may reflect cyclical earnings. Distinguish annual or quarterly profit growth from TTM. " +
            "Yield premium over the government curve does not remove rate or credit risk. " +
            "Fund fees exclude tracking differences and other expenses. Never infer missing facts."
    }
}
