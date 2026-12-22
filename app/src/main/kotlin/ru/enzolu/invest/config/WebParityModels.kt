package ru.enzolu.invest.config

data class WebUnavailableResponse(val state: String = "UNAVAILABLE", val message: String, val items: List<Any> = emptyList())
data class WebAssistantRequest(val question: String = "", val deep: Boolean = false)
data class WebWatchRequest(val code: String = "", val board: String? = null, val assetClass: String? = null)
