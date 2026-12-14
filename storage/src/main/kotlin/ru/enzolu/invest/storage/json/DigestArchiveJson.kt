package ru.enzolu.invest.storage.json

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
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.money.Money

internal object DigestArchiveJson {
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
