package ru.enzolu.invest.telegram.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
data class Button(val text: String, @SerialName("callback_data") val data: String) {
    init { require(data.toByteArray().size in 1..64) }
}

sealed interface Markup {
    fun json(): JsonObject

    data class Keyboard(val rows: List<List<String>>) : Markup {
        override fun json() = buildJsonObject {
            put("keyboard", Json.encodeToJsonElement(rows.map { row -> row.map { mapOf("text" to it) } }))
            put("resize_keyboard", true)
            put("is_persistent", true)
        }
    }

    data class Inline(val rows: List<List<Button>>) : Markup {
        override fun json() = buildJsonObject { put("inline_keyboard", Json.encodeToJsonElement(rows)) }
    }

    data object Remove : Markup {
        override fun json() = buildJsonObject { put("remove_keyboard", true) }
    }
}
