package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.instrument.InstrumentUid

data class Watched(val uid: InstrumentUid, val ticker: String, val board: String, val isin: String?)

interface Watchlist {
    fun entries(): List<Watched>
    fun add(item: Watched): Boolean
    fun remove(uid: InstrumentUid): Boolean
}
