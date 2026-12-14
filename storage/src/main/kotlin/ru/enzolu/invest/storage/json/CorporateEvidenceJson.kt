package ru.enzolu.invest.storage.json

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.enzolu.invest.domain.digest.CorporateEvidence

internal object CorporateEvidenceJson {
    fun encode(rows: List<CorporateEvidence>) = JsonArray(rows.map { row ->
        buildJsonObject {
            put("accountRef", row.accountRef)
            put("subject", row.subject.jsonOrNull())
            put("label", row.label)
            put("role", row.role)
            put("date", row.date?.toString().jsonOrNull())
            put("checkId", row.checkId?.let(::JsonPrimitive) ?: JsonNull)
            put("checkedAt", row.checkedAt?.toString().jsonOrNull())
            put("values", buildJsonObject { row.values.forEach { (key, value) -> put(key, value) } })
            put("formula", row.formula.jsonOrNull())
            put("inputs", JsonArray(row.inputs.map(::JsonPrimitive)))
        }
    })

    private fun String?.jsonOrNull() = this?.let(::JsonPrimitive) ?: JsonNull
}
