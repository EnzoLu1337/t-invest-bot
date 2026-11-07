package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.render.MarketRenderer

/**
 * `/market`: the overview of stored market data; no network calls (the daily collection keeps the data fresh).
 * A failure of the stored read propagates (the poller answers with its generic error).
 */
class MarketCommand(
    private val snapshot: () -> MarketSnapshot,
    private val renderer: MarketRenderer,
) {
    fun run(): String = renderer.render(snapshot())
}
