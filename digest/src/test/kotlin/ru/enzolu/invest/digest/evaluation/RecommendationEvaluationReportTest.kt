package ru.enzolu.invest.digest.evaluation

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.policy.TradeSide

class RecommendationEvaluationReportTest {
    private val uid = InstrumentUid("share-1")
    private val issued = Instant.parse("2026-12-01T16:30:00Z")
    private val draft = RecommendationDraft(uid, "SBER", Advice.BUY,
        InvestmentThesis(Stance.POSITIVE, "Рост", "Дешёвая", 2), LocalDate.parse("2026-12-10"),
        listOf("F1"), "Причина", "Риск", "Неопределённость",
        trade = TradeTerms(4, 7, "sandbox", 1, 1, 10, BigDecimal("1000"), BigDecimal("1000"),
            BigDecimal("9000"), BigDecimal("100"), issued, "MCFTR", BigDecimal("200"),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false))

    @Test
    fun `report joins instrument and benchmark bars by date and keeps history cutoff`() {
        val history = object : RecommendationHistory {
            override fun issued(from: LocalDate, through: LocalDate) = listOf(LocalDate.parse("2026-12-01") to draft)
            override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> = emptyList()
        }
        val instrument = Instrument(uid, "figi", "SBER", "TQBR", null, InstrumentType.SHARE, "Sber", null, 1,
            CurrencyCode.RUB, null, emptySet(), null, issued)
        val instruments = object : InstrumentRepository {
            override fun upsert(instrument: Instrument) = Unit
            override fun findByUid(uid: InstrumentUid) = instrument.takeIf { it.uid == uid }
            override fun findByUids(uids: Collection<InstrumentUid>) = listOf(instrument).filter { it.uid in uids }
        }
        val bars = object : MarketBarRepository {
            private val all = listOf(
                DailyBar("SBER", "TQBR", LocalDate.parse("2026-12-02"), BigDecimal("105"), QuoteUnit.CURRENCY, null),
                DailyBar("SBER", "TQBR", LocalDate.parse("2026-12-03"), BigDecimal("110"), QuoteUnit.CURRENCY, null),
                DailyBar("MCFTR", "RTSI", LocalDate.parse("2026-12-02"), BigDecimal("202"), QuoteUnit.POINTS, null),
                DailyBar("MCFTR", "RTSI", LocalDate.parse("2026-12-03"), BigDecimal("204"), QuoteUnit.POINTS, null),
            )
            override fun saveAll(bars: List<DailyBar>) = Unit
            override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate) =
                all.filter { it.secid == secid && it.board == board && it.date in from..to }
            override fun latestDate(secid: String, board: String) = all.filter { it.secid == secid && it.board == board }.maxOfOrNull { it.date }
        }
        val service = RecommendationEvaluationReport(history, instruments, bars,
            Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC))

        val (snapshot, report) = service.report(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-05"))

        snapshot.rows.single().endpointDate shouldBe LocalDate.parse("2026-12-03")
        report.ready shouldBe 1
        report.forecastExcess shouldBe BigDecimal("0.080000000000")
        snapshot.missingInstruments shouldBe 0
        snapshot.missingBars shouldBe 0
    }

    @Test
    fun `report aggregates persisted shadow receipts`() {
        val history = object : RecommendationHistory {
            override fun issued(from: LocalDate, through: LocalDate) = emptyList<Pair<LocalDate, RecommendationDraft>>()
            override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> = emptyList()
        }
        val repository = object : ShadowOrderRepository {
            private val date = LocalDate.parse("2026-12-01")
            private val orders = listOf(
                ShadowOrder("filled", 1, date, 1, uid, TradeSide.BUY, 2, BigDecimal("2"), BigDecimal("100"), BigDecimal("100"),
                    issued, ShadowOrderStatus.FILLED, "broker-filled", 2, BigDecimal("101"), issued),
                ShadowOrder("partial", 1, date, 1, uid, TradeSide.SELL, 2, BigDecimal("2"), BigDecimal("100"), BigDecimal("100"),
                    issued, ShadowOrderStatus.PARTIAL, "broker-partial", 1, BigDecimal("98"), issued),
                ShadowOrder("rejected", 1, date, 1, uid, TradeSide.BUY, 1, BigDecimal("1"), BigDecimal("100"), BigDecimal("100"),
                    issued, ShadowOrderStatus.REJECTED, "broker-rejected", 0, null, issued),
                ShadowOrder("planned", 1, date, 1, uid, TradeSide.BUY, 1, BigDecimal("1"), BigDecimal("100"), BigDecimal("100"), issued),
            )
            override fun insertPlanned(order: ShadowOrder) = false
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = false
            override fun find(from: LocalDate, through: LocalDate) = orders.filter { it.issuedDate in from..through }
        }
        val service = RecommendationEvaluationReport(
            history, object : InstrumentRepository {
                override fun upsert(instrument: Instrument) = Unit
                override fun findByUid(uid: InstrumentUid) = null
                override fun findByUids(uids: Collection<InstrumentUid>) = emptyList<Instrument>()
            }, object : MarketBarRepository {
                override fun saveAll(bars: List<DailyBar>) = Unit
                override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate) = emptyList<DailyBar>()
                override fun latestDate(secid: String, board: String) = null
            }, Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC), repository,
        )

        val (snapshot, _) = service.report(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-01"))

        snapshot.execution.orders shouldBe 4
        snapshot.execution.planned shouldBe 1
        snapshot.execution.receipts shouldBe 3
        snapshot.execution.filled shouldBe 1
        snapshot.execution.partial shouldBe 1
        snapshot.execution.rejected shouldBe 1
        snapshot.execution.unknown shouldBe 0
        snapshot.execution.averageFillRatio shouldBe BigDecimal("0.500000000000")
        snapshot.execution.averageAdverseSlippage shouldBe BigDecimal("0.015000000000")
        service.render(20).contains("Shadow orders · 4, receipts · 3") shouldBe true
    }
}
