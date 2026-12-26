package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionRequest

fun interface DecisionPort {
    /** Local preflight only. Optional screening must fit without displacing portfolio data. */
    fun canIncludeScreen(request: DecisionRequest): Boolean = true

    fun decide(request: DecisionRequest): Commentary
}
