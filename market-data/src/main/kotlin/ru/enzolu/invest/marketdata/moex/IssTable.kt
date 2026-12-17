package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.enzolu.invest.domain.market.canonical

/** One MOEX ISS data block (`columns` + `data` rows) with cells addressed by column name. */
internal class IssTable(private val columns: List<String>, val rows: List<JsonArray>) {

    fun hasColumns(expected: List<String>) = columns == expected

    fun string(row: JsonArray, column: String): String? = cell(row, column)?.content

    /** Exact decimal from the JSON literal, never through `Double`. */
    fun decimal(row: JsonArray, column: String): BigDecimal? = cell(row, column)?.let { BigDecimal(it.content).canonical() }

    /** ISS writes unknown dates as `0000-00-00`; they read as null. */
    fun date(row: JsonArray, column: String): LocalDate? =
        string(row, column)?.takeUnless { it == "0000-00-00" }?.let(LocalDate::parse)

    fun int(row: JsonArray, column: String): Int? = cell(row, column)?.let { BigDecimal(it.content).intValueExact() }

    private fun cell(row: JsonArray, column: String): JsonPrimitive? {
        val index = columns.indexOf(column)
        require(index >= 0) { "ISS block has no column $column" }
        val element = row[index]
        return if (element is JsonNull) null else element.jsonPrimitive
    }

    companion object {
        /** Blocks of an ISS JSON response requested with `iss.meta=off`, by block name. */
        fun parse(body: String): Map<String, IssTable> =
            Json.parseToJsonElement(body).jsonObject.mapValues { (_, block) ->
                val table = block.jsonObject
                IssTable(
                    columns = table.getValue("columns").jsonArray.map { it.jsonPrimitive.content },
                    rows = table.getValue("data").jsonArray.map { it.jsonArray },
                )
            }
    }
}
