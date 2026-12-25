package ru.enzolu.invest.config

import java.time.Clock
import ru.enzolu.invest.digest.render.ScreenOutcome
import java.time.Duration
import java.time.Instant
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchStatus
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.time.moscowDate

data class WebIdeasResponse(
    val state: String,
    val candidates: List<WebIdeaItem> = emptyList(),
    val watchlist: List<WebWatchItem> = emptyList(),
    val weeklySelection: ScreenOutcome? = null,
    val warnings: List<String> = emptyList(),
)

data class WebIdeaItem(
    val ticker: String,
    val board: String,
    val category: String,
    val score: Int,
    val status: String,
    val bucket: String,
    val need: String,
    val reason: String?,
    val addedAt: String?,
    val screenedAt: String?,
    val researchedAt: String?,
    val cooldownUntil: String?,
)

data class WebWatchItem(
    val ticker: String,
    val board: String,
    val status: String,
    val origin: String = "USER",
    val isin: String? = null,
)

data class WebWatchMutationResponse(val state: String, val changed: Boolean, val message: String)

class WebIdeasService(
    private val watchlist: Watchlist,
    private val stored: () -> List<StoredAccount>,
    private val broker: BrokerPort,
    private val clock: Clock,
    private val selection: () -> ScreenOutcome? = { null },
) {
    fun read(): WebIdeasResponse = savedIdeas().copy(weeklySelection = selection())

    private fun savedIdeas(): WebIdeasResponse {
        val candidates = runCatching { watchlist.candidates() }.getOrElse {
            return WebIdeasResponse("UNAVAILABLE", warnings = listOf("Кандидаты идей недоступны."))
        }
        val watches = runCatching { watchlist.entries() }.getOrElse {
            return WebIdeasResponse("PARTIAL", candidates = candidates.map(WatchCandidate::toWeb),
                warnings = listOf("Список наблюдения недоступен."))
        }
        val rows = candidates.map(WatchCandidate::toWeb)
        val manual = watches.map { it.toWeb(WatchStatus.WATCHED.name, "USER") }
        return WebIdeasResponse(
            state = if (rows.isEmpty() && manual.isEmpty()) "UNAVAILABLE" else "FRESH",
            candidates = rows,
            watchlist = manual,
            warnings = if (stored().isEmpty()) listOf("Нет сохранённых портфельных снимков для контекстной проверки.") else emptyList(),
        )
    }

    fun add(code: String, board: String?): WebWatchMutationResponse {
        val ticker = code.trim().uppercase()
        val classCode = board?.trim()?.uppercase()?.ifBlank { null }
        val instrument = try {
            broker.watchInstrument(ticker, classCode)
        } catch (_: BrokerException) {
            return WebWatchMutationResponse("UNAVAILABLE", false, "Справочник инструментов недоступен")
        } ?: return WebWatchMutationResponse("INCOMPLETE", false, "Инструмент не найден однозначно")
        if (instrument.qualifiedOnly || instrument.currency.code != "RUB" || instrument.type == InstrumentType.CURRENCY) {
            return WebWatchMutationResponse("DISABLED", false, "Инструмент не подходит для watchlist политики")
        }
        val item = Watched(instrument.uid, instrument.ticker, instrument.classCode, instrument.isin)
        val changed = watchlist.add(item)
        return WebWatchMutationResponse("FRESH", changed, if (changed) "Инструмент добавлен в watchlist" else "Инструмент уже есть в watchlist")
    }

    fun remove(code: String, board: String?): WebWatchMutationResponse {
        val ticker = code.trim().uppercase()
        val classCode = board?.trim()?.uppercase()?.ifBlank { null }
        val matches = watchlist.entries().filter { it.ticker.equals(ticker, true) && (classCode == null || it.board.equals(classCode, true)) }
        if (matches.size > 1) return WebWatchMutationResponse("INCOMPLETE", false, "Уточните board инструмента")
        val item = matches.singleOrNull() ?: return WebWatchMutationResponse("FRESH", false, "Инструмента нет в watchlist")
        val changed = watchlist.remove(item.uid)
        return WebWatchMutationResponse("FRESH", changed, if (changed) "Инструмент убран из watchlist" else "Инструмент уже отсутствует")
    }
}

data class WebPositionLookupResponse(
    val state: String,
    val code: String,
    val board: String? = null,
    val name: String? = null,
    val assetClass: String? = null,
    val sector: String? = null,
    val issuer: String? = null,
    val lot: Int? = null,
    val currency: String? = null,
    val holdings: List<WebHolding> = emptyList(),
    val message: String? = null,
)

data class WebHolding(
    val account: String,
    val snapshotAt: String,
    val quantity: String,
    val marketValue: WebMoney,
    val currentPrice: WebMoney?,
    val averagePrice: WebMoney?,
    val accruedInterest: WebMoney?,
    val expectedYield: WebMoney?,
    val stale: Boolean,
    val consistency: String,
)

class WebPositionService(
    private val stored: () -> List<StoredAccount>,
    private val clock: Clock,
) {
    fun read(code: String, board: String?): WebPositionLookupResponse {
        val ticker = code.trim().uppercase()
        val classCode = board?.trim()?.uppercase()?.ifBlank { null }
        val matches = stored().flatMap { account ->
            val sync = account.sync ?: return@flatMap emptyList()
            sync.snapshot.positions.mapNotNull { position ->
                val instrument = sync.instruments[position.instrumentUid] ?: return@mapNotNull null
                if (!instrument.ticker.equals(ticker, true) || classCode != null && instrument.classCode != classCode) return@mapNotNull null
                Triple(account, instrument, position)
            }
        }
        if (matches.isEmpty()) return WebPositionLookupResponse("UNAVAILABLE", ticker, classCode, message = "Позиция не найдена в сохранённом снимке")
        val instruments = matches.map { it.second }.distinctBy { it.uid }
        if (instruments.size > 1) return WebPositionLookupResponse("AMBIGUOUS", ticker, message = "Уточните board инструмента")
        val instrument = instruments.single()
        return WebPositionLookupResponse(
            state = if (matches.any { it.first.sync!!.snapshot.takenAt < clock.instant().minus(FRESHNESS) }) "STALE" else "FRESH",
            code = instrument.ticker,
            board = instrument.classCode,
            name = instrument.name,
            assetClass = instrument.type.name,
            sector = instrument.sector,
            issuer = instrument.emitterId,
            lot = instrument.lot,
            currency = instrument.currency.code,
            holdings = matches.map { (account, _, position) ->
                val sync = account.sync!!
                WebHolding(
                    account = account.account.name,
                    snapshotAt = sync.snapshot.takenAt.toString(),
                    quantity = position.quantity.toPlainString(),
                    marketValue = position.marketValue.toWebMoney(),
                    currentPrice = position.currentPrice?.toWebMoney(),
                    averagePrice = position.averagePrice?.toWebMoney(),
                    accruedInterest = position.accruedInterest?.toWebMoney(),
                    expectedYield = position.expectedYield?.toWebMoney(),
                    stale = sync.snapshot.takenAt < clock.instant().minus(FRESHNESS),
                    consistency = if (sync.consistency.ok && sync.consistency.totalChecked) "OK" else "INCOMPLETE",
                )
            },
        )
    }

    private companion object {
        val FRESHNESS: Duration = Duration.ofHours(36)
    }
}

private fun WatchCandidate.toWeb() = WebIdeaItem(
    ticker = ticker, board = board, category = bucket.substringBefore('.'), score = score, status = status.name,
    bucket = bucket, need = need, reason = reason, addedAt = addedAt?.toString(), screenedAt = lastScreenedAt?.toString(),
    researchedAt = lastResearchedAt?.toString(), cooldownUntil = cooldownUntil?.toString(),
)

private fun Watched.toWeb(status: String, origin: String) = WebWatchItem(ticker, board, status, origin, isin)

private fun ru.enzolu.invest.domain.money.Money.toWebMoney() = WebMoney(amount.toPlainString(), currency.code)
