package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.config.WebIdeasService
import ru.enzolu.invest.config.WebPositionService
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchOrigin
import ru.enzolu.invest.domain.port.WatchStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class WebIdeasPositionTest {
    private val now = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val uid = InstrumentUid("uid-sber")
    private val instrument = Instrument(uid, "figi", "SBER", "TQBR", "RU000", InstrumentType.SHARE,
        "Сбербанк", "financial", 10, CurrencyCode.RUB, null, emptySet(), "issuer", now)

    @org.junit.jupiter.api.Test
    fun `ideas source exposes candidates and manual watches without identifiers`() {
        val watch = FakeWatchlist(
            entries = listOf(Watched(uid, "SBER", "TQBR", "RU000")),
            candidates = listOf(WatchCandidate(uid, "SBER", "TQBR", "RU000", WatchOrigin.SCREEN,
                "shares", "cash need", 22, status = WatchStatus.CANDIDATE, reason = "Проверить отчёт")),
        )
        val service = WebIdeasService(watch, { emptyList() }, FakeBroker(instrument), clock)

        val response = service.read()

        response.state shouldBe "FRESH"
        response.candidates.single().ticker shouldBe "SBER"
        response.candidates.single().reason shouldBe "Проверить отчёт"
        response.watchlist.single().board shouldBe "TQBR"
    }

    @org.junit.jupiter.api.Test
    fun `position resolves exact board and marks old snapshots stale`() {
        val snapshot = PortfolioSnapshot(1, now.atZone(ZoneOffset.UTC).toLocalDate(), now.minusSeconds(3 * 86400),
            rub("1000"), rub("100"), listOf(Position(uid, BigDecimal.TEN, rub("900"), rub("90"), rub("80"), null, null)))
        val account = Account(1, "broker-1", AccountKind.REAL, "Broker", true, BrokerAccountType.BROKERAGE)
        val stored = listOf(StoredAccount(account, AccountSync(account, snapshot, ConsistencyReport(emptyList(), true), mapOf(uid to instrument), 0)))
        val service = WebPositionService({ stored }, clock)

        val response = service.read("SBER", "TQBR")

        response.state shouldBe "STALE"
        response.name shouldBe "Сбербанк"
        response.holdings.single().quantity shouldBe "10"
        response.holdings.single().account shouldBe "Broker"
    }

    @org.junit.jupiter.api.Test
    fun `position rejects ambiguous ticker until board is provided`() {
        val secondUid = InstrumentUid("uid-sber-spb")
        val second = instrument.copy(uid = secondUid, classCode = "TQSPB")
        val snapshot = PortfolioSnapshot(1, now.atZone(ZoneOffset.UTC).toLocalDate(), now,
            rub("1000"), rub("100"), listOf(Position(uid, BigDecimal.ONE, rub("900"), null, null, null, null),
                Position(secondUid, BigDecimal.ONE, rub("900"), null, null, null, null)))
        val account = Account(1, "broker-1", AccountKind.REAL, "Broker", true)
        val stored = listOf(StoredAccount(account, AccountSync(account, snapshot, ConsistencyReport(emptyList(), true),
            mapOf(uid to instrument, secondUid to second), 0)))
        val response = WebPositionService({ stored }, clock).read("SBER", null)

        response.state shouldBe "AMBIGUOUS"
        response.message shouldBe "Уточните board инструмента"
    }

    private fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
}

private class FakeBroker(private val instrument: Instrument) : BrokerPort {
    override fun accounts() = emptyList<ru.enzolu.invest.domain.port.BrokerAccount>()
    override fun portfolio(account: Account) = error("unused")
    override fun operations(account: Account, from: Instant, to: Instant) = emptyList<ru.enzolu.invest.domain.operation.Operation>()
    override fun instrument(uid: InstrumentUid) = instrument.takeIf { it.uid == uid }
    override fun findInstrument(ticker: String) = instrument.takeIf { it.ticker.equals(ticker, true) }
    override fun watchInstrument(ticker: String, board: String?) = instrument.takeIf {
        it.ticker.equals(ticker, true) && (board == null || it.classCode.equals(board, true))
    }
    override fun lastPrice(uid: InstrumentUid) = null
}

private class FakeWatchlist(
    private var entries: List<Watched>,
    private val candidates: List<WatchCandidate>,
) : Watchlist {
    override fun entries() = entries
    override fun add(item: Watched): Boolean {
        if (entries.any { it.uid == item.uid }) return false
        entries = entries + item
        return true
    }
    override fun remove(uid: InstrumentUid): Boolean {
        val before = entries.size
        entries = entries.filterNot { it.uid == uid }
        return before != entries.size
    }
    override fun candidates() = candidates
}
