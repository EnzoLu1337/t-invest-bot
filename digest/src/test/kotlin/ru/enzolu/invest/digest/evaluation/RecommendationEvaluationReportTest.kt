package ru.enzolu.invest.digest.evaluation

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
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
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.port.IssuedRecommendation
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.analytics.evaluation.EvaluationStatus

class RecommendationEvaluationReportTest {

    private fun auditSnapshot(horizon: Int = 2, cutoff: Int = 9, bond: Boolean = false, fillDay: Int = 1,
        evidence: ObservationHistory? = null,
        basis: ru.enzolu.invest.domain.digest.BondQuoteBasis? = null,
        accrued: BigDecimal? = BigDecimal.ZERO,
        missingIndexDay: Int? = null,
        sandboxAccount: Long = 7L,
        sale: Boolean = false,
        triggerDay: Int? = null,
        includeLegacyIssue: Boolean = false,
        benchmark: String = "RGBITR",
        bondUnit: QuoteUnit = QuoteUnit.PERCENT_OF_NOMINAL,
    ): EvaluationSnapshot {
        val date = LocalDate.of(2026, 12, 1)
        val side = InstrumentUid("share-2")
        val first = if (bond) draft.copy(code = "BOND", action = if (sale) Advice.SELL else Advice.BUY,
            trade = draft.trade!!.copy(bond = true, referenceRub = basis?.dirtyRub ?: BigDecimal("1000"),
                benchmark = benchmark, lotSize = 1, bondQuote = basis))
            else draft.copy(thesis = draft.thesis.copy(horizonDays = horizon))
        val second = first.copy(uid = side, code = "OTHER")
        val history = object : RecommendationHistory {
            override fun issuedDetailed(from: LocalDate, through: LocalDate) = (if (bond) listOf(first) else listOf(first, second))
                .map { IssuedRecommendation(date, 42, it, triggered = it == first && triggerDay != null && cutoff >= triggerDay) }
                .let { current ->
                    if (!includeLegacyIssue) current else current + IssuedRecommendation(
                        date, 41, first.copy(trade = requireNotNull(first.trade).copy(bondQuote = null)),
                    )
                }
            override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> = emptyList()
        }
        val instruments = object : InstrumentRepository {
            override fun upsert(instrument: Instrument) = Unit
            override fun findByUid(uid: InstrumentUid) =
                Instrument(uid, "test", if (uid == side) second.code else first.code, if (bond) "TQOB" else "TQBR", null,
                    if (bond) InstrumentType.BOND else InstrumentType.SHARE, "Synthetic", null, 1, CurrencyCode.RUB,
                    if (bond) Money.of("1000", CurrencyCode.RUB) else null, emptySet(), null, issued)
            override fun findByUids(uids: Collection<InstrumentUid>) = uids.map(::findByUid)
        }
        val bars = object : MarketBarRepository {
            override fun saveAll(bars: List<DailyBar>) = Unit
            override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate) =
                listOf(3, 4, 7).map { date.withDayOfMonth(it) }.filter { it in from..to && (board != "RTSI" || it.dayOfMonth != missingIndexDay) }.map { day ->
                    val close = when(secid) { "SBER" -> 110; "OTHER" -> 90; "BOND" -> 100; else -> 200 }
                    val unit = when(board) { "TQOB" -> bondUnit; "TQBR" -> QuoteUnit.CURRENCY; else -> QuoteUnit.POINTS }
                    DailyBar(secid, board, day, close.toBigDecimal(), unit, null,
                        accruedInterest = if (secid == "BOND") accrued else null)
                }
            override fun latestDate(secid: String, board: String) = date.withDayOfMonth(7)
        }
        val orders = object : ShadowOrderRepository {
            override fun insertPlanned(order: ShadowOrder) = false
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = false
            override fun find(from: LocalDate, through: LocalDate) =
                listOf(ShadowOrder("linked", 42, date, sandboxAccount, uid, TradeSide.BUY, 2, BigDecimal("2"), BigDecimal("100"),
                    BigDecimal("100"), issued, ShadowOrderStatus.FILLED, "broker", 2, BigDecimal("100"), issued.plusSeconds((fillDay - 1) * 86400L),
                    executedCurrency = "RUB"))
        }
        return RecommendationEvaluationReport(history, instruments, bars, Clock.fixed(issued, ZoneOffset.UTC), orders, evidence)
            .snapshot(date, date.withDayOfMonth(cutoff))
    }

    @Test
    fun `one run keeps opposing returns and hits on their own instrument`() {
        val cards = auditSnapshot().recommendations
        cards.map { it.forecastReturn } shouldBe listOf(BigDecimal("0.100000000000"), BigDecimal("-0.100000000000"))
        cards.map { it.hit } shouldBe listOf(true, false)
    }

    @Test
    fun `one run attaches fills only to the matching instrument`() {
        auditSnapshot().recommendations.map { it.sandboxExecutions.size } shouldBe listOf(1, 0)
        // The shadow account is deliberately different from the simulated source account.
        auditSnapshot(sandboxAccount = 99L).recommendations.map { it.sandboxExecutions.size } shouldBe listOf(1, 0)
    }

    @Test
    fun `receipts arriving after the cutoff stay planned until then`() {
        val historical = auditSnapshot(cutoff = 2, fillDay = 3)
        historical.execution.planned shouldBe 1
        historical.recommendations.first().sandboxExecutions.single().executedLots shouldBe 0L
        auditSnapshot(cutoff = 3, fillDay = 3).execution.filled shouldBe 1
    }

    @Test
    fun `weekend endpoint waits until the first common close`() {
        auditSnapshot(horizon = 4, cutoff = 6).rows.first().endpointDate shouldBe null
        auditSnapshot(horizon = 4, cutoff = 7).rows.first().endpointDate shouldBe LocalDate.of(2026, 12, 7)
    }

    @Test
    fun `a historical cutoff cannot see a later close already in storage`() {
        auditSnapshot(cutoff = 2).rows.first().endpointDate shouldBe null
    }

    @Test
    fun `a legacy bond without dated nominal cannot compare RUB to points`() {
        val row = auditSnapshot(bond = true).rows.single()
        row.forecast shouldBe null
        row.status.name shouldBe "INSUFFICIENT_DATA"
    }

    @Test
    fun `an unbound date and ordinal must not supply another runs facts`() {
        val unrelated = ObservationHistory { _, day ->
            val statement = EvidenceStatement("Synthetic", listOf("F1"))
            DigestObservation(requireNotNull(day), "OTHER", WatchEntry("I2", statement, statement, statement),
                listOf(Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal("9876.54"),
                    ru.enzolu.invest.domain.digest.FactUnit.MONEY, CurrencyCode.RUB), FactSource.TINVEST, day)), null)
        }
        auditSnapshot(evidence = unrelated).recommendations.first().supportingFacts shouldBe emptyList()
    }

    @Test
    fun `dated bond basis normalizes clean points and accrued RUB without ranking price against total return`() {
        val date = LocalDate.of(2026, 12, 1)
        val basis = ru.enzolu.invest.domain.digest.BondQuoteBasis(uid, "BOND", "TQOB", date, 100.toBigDecimal(),
            500.toBigDecimal(), 5.toBigDecimal(), nominalValidThrough = date.plusDays(2))
        val atPar = auditSnapshot(bond = true,
            basis = basis.copy(nominalRub = 1000.toBigDecimal(), accruedRub = BigDecimal.ZERO))
        atPar.rows.single().forecast!!.asset.signum() shouldBe 0
        val snapshot = auditSnapshot(bond = true, basis = basis, accrued = 5.toBigDecimal())
        val row = snapshot.rows.single()
        row.status shouldBe EvaluationStatus.READY
        row.forecast!!.asset.signum() shouldBe 0
        row.hit shouldBe null
        snapshot.recommendations.single().forecastExcess shouldBe null
        val aggregate = ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator.report(snapshot.rows)
        aggregate.forecastReturn shouldBe null
        aggregate.hitSamples shouldBe 0
        val fallingSale = auditSnapshot(bond = true, basis = basis, accrued = 4.toBigDecimal(), sale = true)
        fallingSale.rows.single().forecast!!.asset.signum() shouldBe 1
        fallingSale.recommendations.single().forecastExcess shouldBe null
        fallingSale.rows.single().hit shouldBe null
        val rising = auditSnapshot(bond = true, basis = basis, accrued = 6.toBigDecimal())
        rising.rows.single().forecast!!.asset.signum() shouldBe 1
        for (invalid in listOf(
            auditSnapshot(bond = true, basis = basis.copy(nominalValidThrough = date.plusDays(1))),
            auditSnapshot(bond = true, basis = basis.copy(uid = InstrumentUid("other"))),
            auditSnapshot(bond = true, basis = basis, benchmark = "MCFTR"),
            auditSnapshot(bond = true, basis = basis, bondUnit = QuoteUnit.CURRENCY),
            auditSnapshot(bond = true, basis = basis, accrued = null),
        )) invalid.rows.single().status shouldBe EvaluationStatus.INSUFFICIENT_DATA
    }

    @Test
    fun `mixed bond history keeps the legacy issue unpriced and the verified issue flat`() {
        val date = LocalDate.of(2026, 12, 1)
        val basis = ru.enzolu.invest.domain.digest.BondQuoteBasis(uid, "BOND", "TQOB", date, 100.toBigDecimal(),
            1000.toBigDecimal(), BigDecimal.ZERO, nominalValidThrough = date.plusDays(2))
        val snapshot = auditSnapshot(bond = true, basis = basis, includeLegacyIssue = true)
        val rows = snapshot.rows.associateBy { it.runId }
        rows.keys shouldBe setOf(41L, 42L)
        rows.getValue(41L).status shouldBe EvaluationStatus.INSUFFICIENT_DATA
        rows.getValue(41L).forecast shouldBe null
        rows.getValue(42L).status shouldBe EvaluationStatus.READY
        rows.getValue(42L).endpointDate shouldBe date.plusDays(2)
        rows.getValue(42L).forecast!!.asset.signum() shouldBe 0
        val cards = snapshot.recommendations.associateBy { it.runId }
        cards.getValue(41L).sandboxExecutions.size shouldBe 0
        cards.getValue(42L).sandboxExecutions.size shouldBe 1
        val totals = ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator.report(snapshot.rows)
        totals.insufficientData shouldBe 1
        totals.ready shouldBe 1
        totals.hitSamples shouldBe 0
        totals.forecastReturn shouldBe null
    }

    @Test
    fun `withheld benchmark waits for the first common session within cutoff`() {
        val missing = auditSnapshot(horizon = 2, cutoff = 3, missingIndexDay = 3).rows.first()
        missing.status shouldBe EvaluationStatus.INSUFFICIENT_DATA
        auditSnapshot(horizon = 2, cutoff = 4, missingIndexDay = 3).rows.first().endpointDate shouldBe
            LocalDate.of(2026, 12, 4)
    }

    @Test
    fun `trigger totals reflect visible events without inventing a signal price`() {
        for (day in listOf(1, 2, 3)) {
            val report = ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator.report(
                auditSnapshot(cutoff = day, triggerDay = 2).rows,
            )
            report.triggered shouldBe if (day < 2) 0 else 1
            report.signalSamples shouldBe 0
        }
    }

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
        snapshot.recommendations.single().forecastReturn shouldBe BigDecimal("0.100000000000")
        snapshot.recommendations.single().forecastExcess shouldBe BigDecimal("0.080000000000")
        snapshot.recommendations.single().hit shouldBe true
        snapshot.recommendations.single().history.single().version shouldBe 1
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
                    issued, ShadowOrderStatus.FILLED, "broker-filled", 2, BigDecimal("101"), issued, executedCurrency = "RUB"),
                ShadowOrder("partial", 1, date, 1, uid, TradeSide.SELL, 2, BigDecimal("2"), BigDecimal("100"), BigDecimal("100"),
                    issued, ShadowOrderStatus.PARTIAL, "broker-partial", 1, BigDecimal("98"), issued, executedCurrency = "RUB"),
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

    @Test
    fun `report exposes a complete recommendation card linked to sandbox receipt`() {
        val detailed = IssuedRecommendation(LocalDate.parse("2026-12-01"), 42, draft)
        val history = object : RecommendationHistory {
            override fun issued(from: LocalDate, through: LocalDate) = listOf(detailed.date to draft)
            override fun issuedDetailed(from: LocalDate, through: LocalDate) = listOf(detailed)
            override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> = emptyList()
        }
        val fact = Fact(
            "F1", FactMetric.CLOSE_CHANGE,
            FactValue.Decimal(BigDecimal("0.12"), ru.enzolu.invest.domain.digest.FactUnit.PERCENT),
            FactSource.MOEX_ISS, detailed.date,
        )
        val observations = object : ObservationHistory {
            override fun find(number: Int, date: LocalDate?) = error("Unscoped evidence")
            override fun forRecommendation(key: ru.enzolu.invest.domain.port.RecommendationKey): DigestObservation {
                key.runId shouldBe detailed.runId
                key.uid shouldBe uid
                return DigestObservation(
                detailed.date, "SBER",
                ru.enzolu.invest.domain.digest.WatchEntry(
                    "I1", EvidenceStatement("Причина", listOf("F1")),
                    EvidenceStatement("Риск", listOf("F1")), EvidenceStatement("Неопределённость", listOf("F1")),
                ), listOf(fact), null,
                )
            }
        }
        val order = ShadowOrder(
            "linked", 42, detailed.date, 7, uid, TradeSide.BUY, 2, BigDecimal("2"), BigDecimal("100"),
            BigDecimal("100"), issued, ShadowOrderStatus.PARTIAL, "broker", 1, BigDecimal("101"), issued, executedCurrency = "RUB",
        )
        val orders = object : ShadowOrderRepository {
            override fun insertPlanned(order: ShadowOrder) = false
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = false
            override fun find(from: LocalDate, through: LocalDate) = listOf(order)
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
            }, Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC), orders, observations,
        )

        val report = service.snapshot(detailed.date, detailed.date).recommendations.single()

        report.runId shouldBe 42
        report.code shouldBe "SBER"
        report.action shouldBe Advice.BUY
        report.thesis shouldBe "Рост"
        report.valuation shouldBe "Дешёвая"
        report.supportingFacts.single().id shouldBe "F1"
        report.sourceFactIds shouldBe listOf("F1")
        report.horizonDays shouldBe 2
        report.positionLots shouldBe 1L
        report.maxBudgetRub shouldBe BigDecimal("1000")
        report.policyConstraints.contains("maxBudgetRub=1000") shouldBe true
        report.currentStatus shouldBe "SANDBOX_PARTIAL"
        report.sandboxExecutions.single().executedLots shouldBe 1L
        report.sandboxExecutions.single().fillRatio shouldBe BigDecimal("0.500000000000")
        report.sandboxExecutions.single().adverseSlippage shouldBe BigDecimal("0.010000000000")
        service.render(1) shouldContain "Детализация рекомендаций"
        service.render(1) shouldContain "Sandbox · PARTIAL"
        service.render(1) shouldContain "Тезис · Рост"
    }
}
