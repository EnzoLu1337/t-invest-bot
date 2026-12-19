package ru.enzolu.invest.storage.json

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.price.PriceBasis
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.money.Money

internal object DigestArchiveJson {
    fun observation(json: String, number: Int, day: LocalDate, previous: LocalDate?): DigestObservation? {
        val root = Json.parseToJsonElement(json).jsonObject
        if (root.text("schemaVersion") !in setOf("1", "2")) return null
        val watch = root["commentary"]?.jsonObject?.get("decision")?.jsonObject?.get("watch")
            ?.jsonArray?.getOrNull(number - 1)?.jsonObject ?: return null
        val sheet = root.getValue("factSheet").jsonObject
        val ref = watch.text("instrumentRef")
        val code = sheet.getValue("instruments").jsonArray.singleOrNull { it.jsonObject.text("ref") == ref }
            ?.jsonObject?.text("code") ?: return null
        fun statement(key: String) = watch.getValue(key).jsonObject.let {
            EvidenceStatement(it.text("text"), it.ids("evidence"))
        }
        val entry = WatchEntry(ref, statement("reason"), statement("counterArgument"), statement("uncertainty"))
        return evidence(sheet, day, code, entry, previous)
    }

    fun trade(
        json: String,
        day: LocalDate,
        draft: RecommendationDraft,
        previous: RecommendationDraft? = null,
        reviewKind: ReviewKind? = null,
        reviewReason: EvidenceStatement? = null,
    ): DigestObservation? {
        val root = Json.parseToJsonElement(json).jsonObject
        val sheet = root.getValue("factSheet").jsonObject
        fun statement(text: String) = EvidenceStatement(text, draft.evidence)
        val entry = WatchEntry("", statement(draft.reason), statement(draft.counterArgument), statement(draft.uncertainty))
        return evidence(sheet, day, draft.code, entry, null)?.copy(
            recommendation = draft,
            previousRecommendation = previous,
            reviewKind = reviewKind,
            reviewReason = reviewReason,
        )
    }

    private fun evidence(sheet: JsonObject, day: LocalDate, code: String, entry: WatchEntry, previous: LocalDate?): DigestObservation? {
        val facts = sheet.getValue("facts").jsonArray.associate { it.jsonObject.text("id") to it.jsonObject }
        val pending = ArrayDeque(entry.reason.evidence + entry.counterArgument.evidence + entry.uncertainty.evidence)
        val evidence = linkedMapOf<String, Fact>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (id in evidence) continue
            val fact = readFact(facts[id] ?: return null)
            evidence[id] = fact
            pending.addAll(fact.inputs)
        }
        return DigestObservation(day, code, entry, evidence.values.toList(), previous)
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.optional(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.ids(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun readFact(row: JsonObject): Fact {
        val raw = row.getValue("value").jsonObject
        val value = when (raw.text("type")) {
            "date" -> FactValue.Day(LocalDate.parse(raw.text("date")))
            "decimal" -> FactValue.Decimal(raw.text("amount").toBigDecimal(),
                FactUnit.valueOf(raw.text("unit")), raw.optional("currency")?.let(::CurrencyCode))
            else -> error("Unsupported fact value")
        }
        return Fact(row.text("id"), FactMetric.valueOf(row.text("metric")), value,
            FactSource.valueOf(row.text("source")), LocalDate.parse(row.text("date")),
            row.optional("observedAt")?.let(Instant::parse), row.optional("fetchedAt")?.let(Instant::parse),
            row.optional("priceBasis")?.let(PriceBasis::valueOf), row.optional("accountRef"),
            row.optional("instrumentRef"), row.optional("dimension"), row.optional("formula"), row.ids("inputs"))
    }

    fun encode(archive: DigestArchive): String = Json.encodeToString(
        JsonObject(
            mapOf(
                "schemaVersion" to JsonPrimitive(if (archive.facts.corporate == null) 1 else 2),
                "factSheet" to factSheet(archive),
                "promptVersion" to archive.promptVersion.jsonOrNull(),
                "commentary" to commentary(archive.commentary),
            ),
        ),
    )

    private fun factSheet(archive: DigestArchive): JsonObject {
        val sheet = archive.facts
        return buildJsonObject {
            put("date", sheet.date.toString())
            put("capturedAt", sheet.capturedAt.toString())
            put("accounts", JsonArray(sheet.accounts.map { account ->
                buildJsonObject {
                    put("ref", account.ref)
                    put("type", account.type.name)
                    put("snapshotDate", account.snapshotDate.jsonOrNull())
                    put("takenAt", account.takenAt.jsonOrNull())
                    put("factIds", strings(account.factIds))
                    put("holdings", JsonArray(account.holdings.map(::holding)))
                    put("issues", strings(account.issues.map { it.name }.sorted()))
                }
            }))
            put("instruments", JsonArray(sheet.instruments.map { instrument ->
                buildJsonObject {
                    put("ref", instrument.ref)
                    put("code", instrument.code)
                    put("label", instrument.label)
                }
            }))
            put("facts", JsonArray(sheet.facts.map(::fact)))
            put("issues", strings(sheet.issues.map { it.name }.sorted()))
            put("marketGaps", JsonArray(sheet.marketGaps.map { gap ->
                buildJsonObject {
                    put("metric", gap.metric.name)
                    put("dimension", gap.dimension.jsonOrNull())
                    put("issue", gap.issue.name)
                }
            }))
            put("policyStatus", sheet.policyStatus?.name.jsonOrNull())
            put("commentaryAllowed", sheet.commentaryAllowed)
            sheet.corporate?.let { put("corporate", CorporateEvidenceJson.encode(it)) }
        }
    }

    private fun holding(value: DigestHolding): JsonObject = buildJsonObject {
        put("instrumentRef", value.instrumentRef.jsonOrNull())
        put("label", value.label)
        put("factIds", strings(value.factIds))
        value.displayValue?.let { put("displayValue", money(it)) }
        value.displayAccrued?.let { put("displayAccrued", money(it)) }
    }

    private fun money(value: Money) = buildJsonObject {
        put("amount", value.amount.toPlainString())
        put("currency", value.currency.code)
    }

    private fun fact(value: Fact): JsonObject = buildJsonObject {
        put("id", value.id)
        put("metric", value.metric.name)
        put("value", when (val typed = value.value) {
            is FactValue.Decimal -> buildJsonObject {
                put("type", "decimal")
                put("amount", typed.amount.toPlainString())
                put("unit", typed.unit.name)
                put("currency", typed.currency?.code.jsonOrNull())
            }
            is FactValue.Day -> buildJsonObject {
                put("type", "date")
                put("date", typed.date.toString())
            }
        })
        put("source", value.source.name)
        put("date", value.date.toString())
        put("observedAt", value.observedAt.jsonOrNull())
        put("fetchedAt", value.fetchedAt.jsonOrNull())
        put("priceBasis", value.priceBasis?.name.jsonOrNull())
        put("accountRef", value.accountRef.jsonOrNull())
        put("instrumentRef", value.instrumentRef.jsonOrNull())
        put("dimension", value.dimension.jsonOrNull())
        put("formula", value.formula.jsonOrNull())
        put("inputs", strings(value.inputs))
    }

    private fun commentary(value: Commentary): JsonObject = when (value) {
        is Commentary.Absent -> buildJsonObject { put("reason", value.reason.name) }
        is Commentary.Valid -> buildJsonObject {
            put("decision", buildJsonObject {
                put("noMaterialChange", value.value.noMaterialChange)
                put("headline", JsonArray(value.value.headline.map(::statement)))
                put("changes", JsonArray(value.value.changes.map(::statement)))
                put("watch", JsonArray(value.value.watch.map(::watchEntry)))
            })
        }
    }

    private fun statement(value: EvidenceStatement): JsonObject = buildJsonObject {
        put("text", value.text)
        put("evidence", strings(value.evidence))
    }

    private fun watchEntry(value: WatchEntry): JsonObject = buildJsonObject {
        put("instrumentRef", value.instrumentRef)
        put("reason", statement(value.reason))
        put("counterArgument", statement(value.counterArgument))
        put("uncertainty", statement(value.uncertainty))
    }

    private fun strings(values: List<String>): JsonArray = buildJsonArray {
        values.forEach { add(JsonPrimitive(it)) }
    }

    private fun String?.jsonOrNull(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
    private fun java.time.Instant?.jsonOrNull(): JsonElement = this?.toString().jsonOrNull()
    private fun java.time.LocalDate?.jsonOrNull(): JsonElement = this?.toString().jsonOrNull()
}
