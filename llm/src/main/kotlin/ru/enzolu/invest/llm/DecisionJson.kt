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
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.review.ReviewAction
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper

/** Explicit allow-list projection for request data and model output. */
internal object DecisionJson {
    private val strictMapper = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build()

    private val accountRef = Regex("A[1-9][0-9]{0,8}")
    private val instrumentRef = Regex("(?:I|S|CAND_)[1-9][0-9]{0,8}")
    private val publicCode = Regex("[A-Z0-9_./-]{0,32}")
    private val evidenceMetrics = ru.enzolu.invest.domain.digest.FactMetric.entries.map { it.name }.toSet() + "SCREEN_SCORE"
    private val numericAttributes = setOf("pe", "sectorMedianPe", "turnover20", "drawdown", "dividendYield",
        "screenScore", "issueYield", "curveYield", "durationDays", "fee")
    private val coverageAttributes = setOf("profitStatus", "fcfStatus", "newsCoverage", "scheduleCoverage",
        "trackingCoverage", "priceCoverage")

    private fun publicAttribute(name: String, value: String): Boolean = when (name) {
        "assetClass" -> value in setOf("SHARE", "BOND", "FUND")
        "qualifiedOnly", "fitsHorizon", "liquid", "lowerFee" -> value == "true" || value == "false"
        in numericAttributes -> value.length <= 32 && value.toBigDecimalOrNull()?.scale() in 0..18
        in coverageAttributes -> value in setOf("POSITIVE", "NEGATIVE", "VERIFIED", "PARTIAL", "UNAVAILABLE")
        "screenAsOf", "maturity" -> runCatching { java.time.LocalDate.parse(value) }.isSuccess
        else -> false
    }

    /** Reject malformed local aliases even if a future builder skips normalization. */
    private fun requireLocalReferences(request: DecisionRequest) {
        fun account(ref: String?) = require(ref == null || ref.matches(accountRef))
        fun instrument(ref: String?) = require(ref == null || ref.matches(instrumentRef))
        fun checkFact(fact: Fact) {
            account(fact.accountRef)
            instrument(fact.instrumentRef)
        }
        request.instrumentCodes.forEach { (ref, code) ->
            instrument(ref)
            require(code.matches(publicCode))
        }
        request.facts.forEach(::checkFact)
        request.instrumentTypes.forEach { (ref, type) ->
            require(ref in request.heldInstrumentRefs || ref in request.candidateInstrumentRefs)
            require(type != InstrumentType.CURRENCY)
        }
        request.bondCurveRefs.forEach { (issueId, curveId) ->
            val issue = requireNotNull(request.facts.singleOrNull { it.id == issueId })
            val curve = requireNotNull(request.facts.singleOrNull { it.id == curveId })
            require(issue.metric == FactMetric.BOND_YIELD && issue.instrumentRef in request.heldInstrumentRefs &&
                request.instrumentTypes[issue.instrumentRef] == InstrumentType.BOND)
            require(curve.metric == FactMetric.CURVE_YIELD && curve.date == issue.date &&
                curve.instrumentRef == null && curve.accountRef == null)
        }
        request.screenedCandidates.forEach { row ->
            account(row.accountRef)
            instrument(row.instrumentRef)
            require(request.instrumentCodes[row.instrumentRef] == row.code)
            require(row.evidence.all {
                it.accountRef == row.accountRef && it.instrumentRef == row.instrumentRef &&
                    it.metric in evidenceMetrics
            })
        }
        with(request.context) {
            sandbox.positions.forEach { instrument(it.instrumentRef) }
            sandbox.executions.forEach { instrument(it.instrumentRef) }
            outcomes.forEach { instrument(it.instrumentRef) }
            corporateEvents.forEach { account(it.accountRef); instrument(it.instrumentRef) }
            issuerReports.forEach { instrument(it.instrumentRef); it.facts.forEach(::checkFact) }
            policyBlocks.forEach { account(it.accountRef); instrument(it.instrumentRef) }
        }
    }

    fun encode(request: DecisionRequest): String = buildJsonObject {
        requireLocalReferences(request)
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
        if (request.heldInstrumentRefs.isNotEmpty()) {
            putJsonArray("heldInstrumentRefs") { request.heldInstrumentRefs.sorted().forEach { add(JsonPrimitive(it)) } }
        }
        if (request.candidateInstrumentRefs.isNotEmpty()) {
            putJsonArray("candidateInstrumentRefs") { request.candidateInstrumentRefs.sorted().forEach { add(JsonPrimitive(it)) } }
        }
        if (request.instrumentTypes.isNotEmpty()) {
            putJsonObject("instrumentTypes") {
                request.instrumentTypes.toSortedMap().forEach { (ref, type) -> put(ref, type.name) }
            }
        }
        if (request.bondCurveRefs.isNotEmpty()) {
            putJsonObject("bondCurveRefs") {
                request.bondCurveRefs.toSortedMap().forEach { (issue, curve) -> put(issue, curve) }
            }
        }
        if (request.screenedCandidates.isNotEmpty()) {
            putJsonArray("screenedCandidates") {
                request.screenedCandidates.forEach { candidate ->
                    add(buildJsonObject {
                        put("instrumentRef", candidate.instrumentRef)
                        put("code", candidate.code)
                        put("accountRef", candidate.accountRef)
                        put("held", candidate.held)
                        put("coverage", candidate.coverage.name)
                        if (candidate.attributes.isNotEmpty()) {
                            putJsonObject("attributes") { candidate.attributes.toSortedMap().forEach { (key, value) ->
                                if (publicAttribute(key, value)) put(key, value)
                            } }
                        }
                        putJsonArray("evidence") {
                            candidate.evidence.forEach { evidence ->
                                add(buildJsonObject {
                                    put("id", evidence.id)
                                    put("source", evidence.source.name)
                                    put("date", evidence.date.toString())
                                    evidence.accountRef?.let { put("accountRef", it) }
                                    evidence.instrumentRef?.let { put("instrumentRef", it) }
                                    put("metric", evidence.metric)
                                    evidence.value?.let { put("value", decimal(it)) }
                                    put("coverage", evidence.coverage.name)
                                })
                            }
                        }
                    })
                }
            }
        }
        putJsonObject("context") {
            val context = request.context
            putJsonObject("sandbox") {
                put("state", context.sandbox.state.name)
                context.sandbox.ageDays?.let { put("ageDays", it) }
                context.sandbox.total?.let { putJsonObject("total") { moneyJson(it).forEach { (key, value) -> put(key, value) } } }
                context.sandbox.cash?.let { putJsonObject("cash") { moneyJson(it).forEach { (key, value) -> put(key, value) } } }
                putJsonArray("positions") {
                    context.sandbox.positions.forEach { position ->
                        add(buildJsonObject {
                            put("instrumentRef", position.instrumentRef)
                            put("quantity", decimal(position.quantity))
                            position.marketValue?.let { putJsonObject("marketValue") { moneyJson(it).forEach { (key, value) -> put(key, value) } } }
                            position.averagePrice?.let { putJsonObject("averagePrice") { moneyJson(it).forEach { (key, value) -> put(key, value) } } }
                            put("costBasisComplete", position.costBasisComplete)
                        })
                    }
                }
                putJsonArray("executions") {
                    context.sandbox.executions.forEach { execution ->
                        add(buildJsonObject {
                            put("recommendationRunId", execution.recommendationRunId)
                            put("instrumentRef", execution.instrumentRef)
                            put("side", execution.side.name)
                            put("requestedLots", execution.requestedLots)
                            put("executedLots", execution.executedLots)
                            put("status", execution.status.name)
                            execution.fillRatio?.let { put("fillRatio", decimal(it)) }
                            execution.adverseSlippage?.let { put("adverseSlippage", decimal(it)) }
                            put("ageDays", execution.ageDays)
                        })
                    }
                }
            }
            putJsonArray("outcomes") {
                context.outcomes.forEach { outcome ->
                    add(buildJsonObject {
                        put("instrumentRef", outcome.instrumentRef)
                        put("action", outcome.action.name)
                        put("status", outcome.status)
                        put("version", outcome.version)
                        put("horizonDays", outcome.horizonDays)
                        outcome.confidence?.let { put("confidence", it.name) }
                        put("validUntil", outcome.validUntil.toString())
                        put("triggered", outcome.triggered)
                        put("closed", outcome.closed)
                        outcome.executedQuantity?.let { put("executedQuantity", decimal(it)) }
                        outcome.averagePriceRub?.let { put("averagePriceRub", decimal(it)) }
                        outcome.closeReason?.let { put("closeReason", it.name) }
                    })
                }
            }
            context.riskProfile?.let { put("riskProfile", it.name) }
            context.horizonYears?.let { put("horizonYears", it) }
            context.monthlyContributionRub?.let { put("monthlyContributionRub", decimal(it)) }
            context.contributionDay?.let { put("contributionDay", it) }
            context.liquidity?.let { liquidity ->
                putJsonObject("liquidity") {
                    put("sharesMinAvgDailyValueRub", decimal(liquidity.sharesMinAvgDailyValueRub))
                    put("bondsMinAvgDailyValueRub", decimal(liquidity.bondsMinAvgDailyValueRub))
                }
            }
            putJsonArray("corporateEvents") {
                context.corporateEvents.forEach { event ->
                    add(buildJsonObject {
                        put("accountRef", event.accountRef)
                        event.instrumentRef?.let { put("instrumentRef", it) }
                        put("role", event.role)
                        event.date?.let { put("date", it.toString()) }
                        putJsonObject("values") { event.values.toSortedMap().forEach { (key, value) -> put(key, value) } }
                    })
                }
            }
            putJsonArray("issuerReports") {
                context.issuerReports.forEach { report ->
                    add(buildJsonObject {
                        put("instrumentRef", report.instrumentRef)
                        putJsonArray("facts") { report.facts.forEach { add(factJson(it, false)) } }
                    })
                }
            }
            putJsonArray("policyBlocks") {
                context.policyBlocks.forEach { block ->
                    add(buildJsonObject {
                        block.accountRef?.let { put("accountRef", it) }
                        block.instrumentRef?.let { put("instrumentRef", it) }
                        put("code", block.code)
                    })
                }
            }
        }
    }.toString()

    fun decode(text: String): DecisionSet {
        val root = parseStrict(text).objectWithKeys(
            setOf("noMaterialChange", "headline", "changes", "watch", "trades"), setOf("review"),
        )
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
        val review = root["review"]?.arrayValue()?.map { element ->
            val item = element.objectWithKeys(setOf(
                "action", "accountRef", "instrumentRef", "replacementInstrumentRef",
                "reason", "counterArgument", "uncertainty",
            ))
            ReviewDecision(
                action = enumValueOf<ReviewAction>(item.getValue("action").stringValue()),
                accountRef = item.getValue("accountRef").stringValue(),
                instrumentRef = item.getValue("instrumentRef").stringValue(),
                replacementInstrumentRef = item.getValue("replacementInstrumentRef")
                    .takeUnless { it == kotlinx.serialization.json.JsonNull }?.stringValue(),
                reason = statement(item.getValue("reason")),
                counterArgument = statement(item.getValue("counterArgument")),
                uncertainty = statement(item.getValue("uncertainty")),
            )
        }.orEmpty()
        return DecisionSet(noMaterialChange, headline, changes, watch, trades.map(::trade), review)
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

    private fun moneyJson(value: ru.enzolu.invest.domain.digest.ContextMoney): JsonObject = buildJsonObject {
        put("amount", decimal(value.amount))
        put("currency", value.currency.code)
    }

    private fun statement(value: JsonElement): EvidenceStatement {
        val item = value.objectWithKeys(setOf("text", "evidence"))
        return EvidenceStatement(
            item.getValue("text").stringValue(),
            item.getValue("evidence").arrayValue().map { it.stringValue() },
        )
    }

    private fun JsonElement.objectWithKeys(required: Set<String>, optional: Set<String> = emptySet()): JsonObject {
        val objectValue = this as? JsonObject ?: invalid()
        if (!objectValue.keys.containsAll(required) || objectValue.keys.any { it !in required && it !in optional }) invalid()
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
