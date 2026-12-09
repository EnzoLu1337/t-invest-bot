package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionRequest

fun interface DecisionPort {
    fun decide(request: DecisionRequest): Commentary
}
