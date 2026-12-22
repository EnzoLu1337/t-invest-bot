package ru.enzolu.invest.domain.port

/** Supplies one in-memory provider response for an explicit owner diagnostic. */
interface DecisionResponseCapture {
    fun consumeLastResponse(): String?
}
