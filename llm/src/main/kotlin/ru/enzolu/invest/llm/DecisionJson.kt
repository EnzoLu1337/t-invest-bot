package ru.enzolu.invest.llm

import java.math.BigDecimal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.WatchEntry
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper

/** Explicit allow-list projection for request data and model output. */
internal object DecisionJson {
    private val strictMapper = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build()

    fun encode(request: DecisionRequest): String = buildJsonObject {
        putJsonObject("policy") {
            put("status", request.policy.status.name)
            putJsonObject("allocation") {
                request.policy.allocation.entries.sortedBy { it.key.name }.forEach { (asset, band) ->
                    putJsonObject(asset.name) {
                        put("target", decimal(band.target.value))
                        put("band", decimal(band.band.value))
                    }
                }
            }
            put("maxDrawdownAlert", decimal(request.policy.maxDrawdownAlert.value))
        }
        putJsonArray("facts") {
            request.facts.forEach { fact -> add(factJson(fact, fact.id in request.rechecked)) }
        }
        putJsonObject("instrumentCodes") {
            request.instrumentCodes.toSortedMap().forEach { (ref, code) -> put(ref, code) }
        }
    }.toString()

    fun decode(text: String): DecisionSet {
        val root = parseStrict(text).objectWithKeys(setOf("noMaterialChange", "headline", "changes", "watch", "trades"))
        val noMaterialChange = root.getValue("noMaterialChange").booleanValue()
        val headline = root.getValue("headline").arrayValue().map(::statement)
        val changes = root.getValue("changes").arrayValue().map(::statement)
        val watch = root.getValue("watch").arrayValue().map { element ->
            val item = element.objectWithKeys(setOf("instrumentRef", "reason", "counterArgument", "uncertainty"))
            WatchEntry(
                item.getValue("instrumentRef").stringValue(),
                statement(item.getValue("reason")),
                statement(item.getValue("counterArgument")),
                statement(item.getValue("uncertainty")),
            )
        }
        val trades = root.getValue("trades").arrayValue()
        if (trades.size > 3) invalid()
        return DecisionSet(noMaterialChange, headline, changes, watch, trades.map(::trade))
    }

    private fun trade(value: JsonElement): ru.enzolu.invest.domain.digest.TradeIdea {
        val fields = value.objectWithKeys(setOf("accountRef", "instrumentRef", "side", "lots", "maxBudgetRub",
            "priceMin", "priceMax", "below", "above", "onEvent", "invalidateOn", "review",
            "confidence", "validUntil", "horizonDays", "business", "valuation", "reason", "counterArgument", "uncertainty"))
        fun text(key: String) = fields.getValue(key).stringValue()
        fun integer(key: String) = (fields.getValue(key) as? JsonPrimitive)?.takeUnless { it.isString }
            ?.content?.toIntOrNull() ?: invalid()
        val budget = text("maxBudgetRub").takeIf { it.matches(Regex("[0-9]{1,15}([.][0-9]{1,9})?")) } ?: invalid()
        fun amount(key: String) = fields.getValue(key).takeUnless { it == kotlinx.serialization.json.JsonNull }
            ?.stringValue()?.let { if (it.matches(Regex("[0-9]{1,15}([.][0-9]{1,9})?"))) it.toBigDecimal() else invalid() }
        fun signal(key: String) = fields.getValue(key).takeUnless { it == kotlinx.serialization.json.JsonNull }
            ?.stringValue()?.let(ru.enzolu.invest.domain.digest.DividendSignal::valueOf)
        val levels = listOf("priceMin", "priceMax", "below", "above").map(::amount)
        return ru.enzolu.invest.domain.digest.TradeIdea(
            text("accountRef"), text("instrumentRef"), enumValueOf(text("side")), integer("lots"),
            budget.toBigDecimal(), enumValueOf(text("confidence")), java.time.LocalDate.parse(text("validUntil")),
            integer("horizonDays"), statement(fields.getValue("business")),
            fields.getValue("valuation").takeUnless { it == kotlinx.serialization.json.JsonNull }?.let(::statement),
            statement(fields.getValue("reason")), statement(fields.getValue("counterArgument")),
            statement(fields.getValue("uncertainty")),
            if (levels.all { it == null }) null else ru.enzolu.invest.domain.digest.PriceLevels(
                levels[0], levels[1], levels[2], levels[3]),
            signal("onEvent"), signal("invalidateOn"),
            fields.getValue("review").takeUnless { it == kotlinx.serialization.json.JsonNull }
                ?.stringValue()?.let(ru.enzolu.invest.domain.digest.ReviewKind::valueOf),
        )
    }

    fun parseStrict(text: String): JsonElement {
        val tree = strictMapper.readTree(text) ?: invalid()
        return Json.parseToJsonElement(tree.toString())
    }

    private fun factJson(fact: Fact, rechecked: Boolean): JsonObject = buildJsonObject {
        put("id", fact.id)
        put("metric", fact.metric.name)
        if (rechecked) put("rechecked", true)
        when (val value = fact.value) {
            is FactValue.Decimal -> {
                put("value", decimal(value.amount))
                put("unit", value.unit.name)
                value.currency?.let { put("currency", it.code) }
            }
            is FactValue.Day -> {
                put("value", value.date.toString())
                put("unit", "DATE")
            }
        }
        put("date", fact.date.toString())
        put("source", fact.source.name)
        fact.observedAt?.let { put("observedAt", it.toString()) }
        fact.priceBasis?.let { put("priceBasis", it.name) }
        fact.accountRef?.let { put("accountRef", it) }
        fact.instrumentRef?.let { put("instrumentRef", it) }
        fact.dimension?.let { put("dimension", it) }
    }

    private fun statement(value: JsonElement): EvidenceStatement {
        val item = value.objectWithKeys(setOf("text", "evidence"))
        return EvidenceStatement(
            item.getValue("text").stringValue(),
            item.getValue("evidence").arrayValue().map { it.stringValue() },
        )
    }

    private fun JsonElement.objectWithKeys(required: Set<String>): JsonObject {
        val objectValue = this as? JsonObject ?: invalid()
        if (objectValue.keys != required) invalid()
        return objectValue
    }

    private fun JsonElement.arrayValue(): JsonArray = this as? JsonArray ?: invalid()

    private fun JsonElement.stringValue(): String {
        val primitive = this as? JsonPrimitive ?: invalid()
        if (!primitive.isString) invalid()
        return primitive.content
    }

    private fun JsonElement.booleanValue(): Boolean {
        val primitive = this as? JsonPrimitive ?: invalid()
        if (primitive.isString || primitive.content !in setOf("true", "false")) invalid()
        return primitive.content.toBooleanStrict()
    }

    private fun decimal(value: BigDecimal): String = value.toPlainString()

    private fun invalid(): Nothing = throw InvalidDecisionJsonException()
}

internal class InvalidDecisionJsonException : RuntimeException("Invalid structured decision")
