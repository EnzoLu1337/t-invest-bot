package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.digest.render.WatchCommand
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

class FundamentalsMonitorTest {
    private val now = Instant.parse("2026-12-13T21:00:00Z")
    private val uid = InstrumentUid("private-id")
    private val watched = mutableListOf(Watched(uid, "A&B", "TQBR", null))
    private val rows = mutableListOf<FundamentalSample>()
    private val history = object : FundamentalsHistory {
        override fun append(sample: FundamentalSample) = rows.add(sample)
        override fun recent(uids: Set<InstrumentUid>, at: Instant) =
            rows.filter { it.uid in uids && it.checkedAt <= at }.sortedByDescending { it.checkedAt }.groupBy { it.uid }
    }
    private val watch = WatchCommand(object : Watchlist {
        override fun entries() = watched.toList()
        override fun add(item: Watched) = error("no writes")
        override fun remove(uid: InstrumentUid) = error("no writes")
    }) { _, _ -> error("no lookup") }

    private fun figures(revenue: String, profit: String, currency: CurrencyCode = CurrencyCode.RUB) =
        AssetFigures("asset", mapOf(Ttm.REVENUE to Money.of(revenue, currency),
            Ttm.PROFIT to Money.of(profit, currency)), "6.4".toBigDecimal())
    private var calls = 0
    private var fail = false
    private fun command(at: Instant = now): ResearchCommand {
        val clock = Clock.fixed(at, ZoneOffset.UTC)
        val source = FundamentalsSource {
            calls++
            if (fail) error("private-error")
            mapOf(uid to figures("120", "-10"))
        }
        return ResearchCommand({ emptyList() }, watch, clock = clock,
            fundamentals = FundamentalsMonitor(source, history, clock)) { error("no public requests") }
    }

    @Test
    fun `first sample stays local and missing assets back off even on partial success`() {
        watched.add(Watched(InstrumentUid("absent"), "MISS", "TQBR", null))
        val cmd = command()
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 0
        val html = cmd.fundamentals()
        html shouldContain "A&amp;B"
        html shouldContain "Первая проверка"
        html shouldContain "1 из 2"
        html shouldContain "P/E 6,40"
        html shouldContain "MISS"
        html shouldNotContain "private-id"
        cmd.fundamentals() shouldBe html
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 1
        rows.size shouldBe 1
    }

    @Test
    fun `compare ttm at inclusive threshold and show sign change only from stored data in events`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("100", "1")))
        val cmd = command()
        cmd.events() shouldNotContain "A&amp;B"
        val html = cmd.fundamentals()
        html shouldContain "Выручка +20,0 %"
        html shouldContain "Прибыль стала отрицательной"
        html shouldContain "13.12.2026"
        cmd.events() shouldContain "A&amp;B"
        cmd.events() shouldContain "/news fundamentals"
        watched.clear()
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 1
    }

    @Test
    fun `changed identity currency missing metric or small movement cannot trigger`() {
        for (prior in listOf(figures("1", "3").copy(assetUid = "old"), figures("1", "3", CurrencyCode.USD),
            figures("101", "-9").copy(pe = "55".toBigDecimal()),
            AssetFigures("asset", mapOf(Ttm.FCF to Money.of("20", CurrencyCode.RUB)), null))) {
            rows.clear()
            rows.add(FundamentalSample(uid, now.minusSeconds(1), prior))
            val cmd = command()
            cmd.fundamentals()
            cmd.events() shouldNotContain "A&amp;B"
        }
    }

    @Test
    fun `failed broker response is sanitized and does not use stale data`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("100", "3")))
        fail = true
        val cmd = command()
        cmd.fundamentals() shouldContain "0 из 1"
        cmd.fundamentals() shouldNotContain "private-error"
        calls shouldBe 1
        rows.size shouldBe 1
    }

    @Test
    fun `held shares deduplicate across accounts and watches without including funds zero positions or other boards`() {
        val rub = Money.of("1", CurrencyCode.RUB)
        val share = Instrument(uid, "f", "ABC", "TQBR", null, InstrumentType.SHARE, "ABC", null,
            1, CurrencyCode.RUB, null, emptySet(), null, now)
        val shares = listOf(share, share.copy(uid = InstrumentUid("held")),
            share.copy(uid = InstrumentUid("fund"), type = InstrumentType.ETF),
            share.copy(uid = InstrumentUid("other"), classCode = "OTHER"),
            share.copy(uid = InstrumentUid("zero")))
        fun account(id: Long) = AccountSync(Account(id, "synthetic", AccountKind.REAL, "", true),
            PortfolioSnapshot(id, now.atZone(ZoneOffset.UTC).toLocalDate(), now, rub, rub, shares.map {
                Position(it.uid, (if (it.uid.value == "zero") 0 else 1).toBigDecimal(), rub, null, null, null, null)
            }), ConsistencyReport(emptyList(), true), shares.associateBy { it.uid }, 0)
        val requests = mutableListOf<Set<InstrumentUid>>()
        val monitor = FundamentalsMonitor({ ids ->
            requests.add(ids)
            ids.associateWith { figures("1", "-1") }
        }, history, Clock.fixed(now, ZoneOffset.UTC))
        val accounts = listOf(account(1), account(2))
        monitor.refresh(accounts, watched) shouldBe 0
        monitor.refresh(accounts, watched) shouldBe 0
        requests.single() shouldBe setOf(uid, InstrumentUid("held"))
    }

    @Test
    fun `shrinking loss uses absolute base and incomplete comparisons show how many metrics were checked`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("120", "-12.5")))
        val html = command().fundamentals()
        html shouldContain "Прибыль +20,0 %"
        html shouldContain "Сопоставлено 2 из 4"
    }
}
