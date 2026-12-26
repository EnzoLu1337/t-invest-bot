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
import ru.enzolu.invest.domain.digest.CloseReason
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.PriceLevels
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
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.analytics.evaluation.EvaluationStatus
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator
import ru.enzolu.invest.analytics.portfolio.InstrumentAction
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource

class RecommendationEvaluationReportTest {

    private fun auditSnapshot(horizon: Int = 2, cutoff: Int = 9, bond: Boolean = false, fillDay: Int = 1,
        evidence: ObservationHistory? = null,
        basis: ru.enzolu.invest.domain.digest.BondQuoteBasis? = null,
        accrued: BigDecimal? = BigDecimal.ZERO,
        missingIndexDay: Int? = null,
        sandboxAccount: Long = 7L,
        sale: Boolean = false,
        triggerDay: Int? = null,
        officialTrigger: Boolean = true,
        publicationDelaySeconds: Long = 0,
        conditional: Boolean = false,
        conditionalFirst: Boolean = false,
        sourceExecuted: Boolean = false,
        checkTelegram: ((String) -> Unit)? = null,
        official: Boolean = true,
        lot: Int = 10,
        receipts: (ShadowOrder) -> List<ShadowOrder> = { listOf(it) },
        includeLegacyIssue: Boolean = false,
        benchmark: String = "RGBITR",
        bondUnit: QuoteUnit = QuoteUnit.PERCENT_OF_NOMINAL,
        actions: InstrumentActionsSource = InstrumentActionsSource { InstrumentActions(emptyList()) },
    ): EvaluationSnapshot {
        val date = LocalDate.of(2026, 12, 1)
        val side = InstrumentUid("share-2")
        val first = if (bond) draft.copy(code = "BOND", action = if (sale) Advice.SELL else Advice.BUY,
            trade = draft.trade!!.copy(bond = true, referenceRub = basis?.dirtyRub ?: BigDecimal("1000"),
                benchmark = benchmark, lotSize = 1, bondQuote = basis))
            else draft.copy(thesis = draft.thesis.copy(horizonDays = horizon), action = if (sale) Advice.SELL else Advice.BUY,
                trade = draft.trade!!.copy(requestedLots = 2, lots = 2,
                    levels = if (conditionalFirst) PriceLevels(95.toBigDecimal(), 100.toBigDecimal()) else null))
        val second = first.copy(uid = side, code = "OTHER", trade = if (conditional)
            first.trade!!.copy(levels = PriceLevels(80.toBigDecimal(), 85.toBigDecimal())) else first.trade!!.copy(levels = null))
        val history = object : RecommendationHistory {
            override fun issuedDetailed(from: LocalDate, through: LocalDate) = (if (bond) listOf(first) else listOf(first, second))
                .map {
                    val triggered = it == first && triggerDay != null && cutoff >= triggerDay
                    val confirmed = triggerDay?.takeIf { triggered && officialTrigger }?.let { issued.plusSeconds((it - 1) * 86400L) }
                    IssuedRecommendation(date, 42, it, triggered = triggered,
                        official = official, closeReason = if (sourceExecuted && it == first) CloseReason.EXECUTED else null,
                        officialTriggeredAt = confirmed, officialTriggerPublishedAt = confirmed?.plusSeconds(publicationDelaySeconds))
                }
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
                    if (bond) InstrumentType.BOND else InstrumentType.SHARE, "Synthetic", null, if (bond) 1 else lot, CurrencyCode.RUB,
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
                receipts(ShadowOrder("linked", 42, date, sandboxAccount, uid, if (sale) TradeSide.SELL else TradeSide.BUY,
                    2, BigDecimal("20"), BigDecimal("100"),
                    BigDecimal("100"), issued, ShadowOrderStatus.FILLED, "broker", 2, BigDecimal("100"), issued.plusSeconds((fillDay - 1) * 86400L),
                    submittedPriceType = SandboxPriceType.CURRENCY, submittedLimit = 100.toBigDecimal(), executedCurrency = "RUB"))
        }
        val now = issued.plusSeconds((cutoff - 1) * 86400L)
        val service = RecommendationEvaluationReport(history, instruments, bars, Clock.fixed(now, ZoneOffset.UTC), orders, evidence, actions)
        checkTelegram?.invoke(service.render(cutoff.toLong()))
        return service.snapshot(date, date.withDayOfMonth(cutoff))
    }

    @Test
    fun `a split on the endpoint Moscow day excludes only its own idea and gross comparison`() {
        var reads = 0
        val source = InstrumentActionsSource {
            reads++
            InstrumentActions(listOf(InstrumentAction(uid, uid, Instant.parse("2026-12-02T21:00:00Z"), 10, 1, "test")))
        }
        val snapshot = auditSnapshot(actions = source)
        reads shouldBe 1
        snapshot.unverifiedUnits shouldBe 1
        snapshot.recommendations.map { it.unverifiedUnits } shouldBe listOf(true, false)
        val row = snapshot.rows.first()
        row.status shouldBe EvaluationStatus.INSUFFICIENT_DATA
        row.forecast shouldBe null
        row.sandboxPriceAdvantageRub shouldBe null
        snapshot.missingBars shouldBe 0
        val summary = RecommendationEvaluator.report(snapshot.rows)
        summary.insufficientData shouldBe 1
        summary.hitSamples shouldBe 1
        summary.benchmarkSamples shouldBe 1
        summary.sandboxPriceSamples shouldBe 0
        auditSnapshot(actions = source, sale = true).rows.first().sandboxPriceAdvantageRub shouldBe null
    }

    @Test
    fun `splits at issue or after the horizon do not suppress a comparable window`() {
        val actions = InstrumentActionsSource {
            InstrumentActions(listOf(
                InstrumentAction(uid, uid, Instant.parse("2026-11-30T21:00:00Z"), 10, 1, "test"),
                InstrumentAction(uid, uid, Instant.parse("2026-12-03T21:00:00Z"), 1, 10, "test"),
            ))
        }
        val row = auditSnapshot(actions = actions).rows.first()
        row.status shouldBe EvaluationStatus.READY
        row.sandboxPriceAdvantageRub shouldBe 200.toBigDecimal()
    }

    @Test
    fun `unknown split evidence cannot become an empty verified history`() {
        for (actions in listOf(InstrumentActionsSource { null }, InstrumentActionsSource { error("input unavailable") })) {
            val snapshot = auditSnapshot(actions = actions, checkTelegram = {
                it shouldContain "Дробление или непроверенная история дроблений · 2"
                it shouldContain "Цены не сравниваются"
            })
            snapshot.unverifiedUnits shouldBe 2
            snapshot.missingBars shouldBe 0
            val report = RecommendationEvaluator.report(snapshot.rows)
            report.insufficientData shouldBe 2
            report.hitSamples shouldBe 0
            report.benchmarkSamples shouldBe 0
            report.sandboxPriceSamples shouldBe 0
            auditSnapshot(actions = actions, cutoff = 2).rows.first().status shouldBe EvaluationStatus.PENDING
        }
    }

    @Test
    fun `one run keeps opposing returns and hits on their own instrument`() {
        val cards = auditSnapshot().recommendations
        cards.map { it.forecastReturn } shouldBe listOf(BigDecimal("0.100000000000"), BigDecimal("-0.100000000000"))
        cards.map { it.hit } shouldBe listOf(true, false)
    }

    @Test
    fun `unconfirmed entry conditions never count as a hit or miss`() {
        val snapshot = auditSnapshot(conditional = true)
        val report = ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator.report(snapshot.rows)
        snapshot.recommendations.last().hit shouldBe null
        report.hitSamples shouldBe 1
        report.byAction.single().hitRate shouldBe BigDecimal("1.000000000000")
        report.noEntry shouldBe 1
        report.priceOnly shouldBe 0
        report.benchmarkSamples shouldBe 1
        report.forecastReturn shouldBe BigDecimal("0.100000000000")
        snapshot.recommendations.last().noEntry shouldBe true
        snapshot.recommendations.last().benchmarkHit shouldBe null
        auditSnapshot(conditional = true, cutoff = 2).rows.last().noEntry shouldBe false
    }

    @Test
    fun `sandbox hold comparison uses only filled units and an unambiguous RUB receipt before the endpoint`() {
        val snapshot = auditSnapshot(sandboxAccount = 99L, receipts = {
            listOf(it.copy(status = ShadowOrderStatus.PARTIAL, executedLots = 1, executedPrice = 97.toBigDecimal()))
        })
        val total = RecommendationEvaluator.report(snapshot.rows)
        total.sandboxPriceSamples shouldBe 1
        total.sandboxPriceAdvantageRub shouldBe 130.toBigDecimal()
        snapshot.recommendations.map { it.sandboxPriceAdvantageRub } shouldBe listOf(130.toBigDecimal(), null)
        auditSnapshot(sale = true).recommendations.first().sandboxPriceAdvantageRub shouldBe (-200).toBigDecimal()
        auditSnapshot(fillDay = 3).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        auditSnapshot(fillDay = 4).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        auditSnapshot(lot = 1).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        auditSnapshot(receipts = { listOf(it, it.copy(accountId = 2)) }).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        val invalid: List<(ShadowOrder) -> ShadowOrder> = listOf(
            { it.copy(side = TradeSide.SELL) }, { it.copy(executedCurrency = null) }, { it.copy(executedCurrency = "USD") },
            { it.copy(quantityUnits = 2.toBigDecimal()) }, { it.copy(status = ShadowOrderStatus.UNKNOWN) },
            { it.copy(bond = true) }, { it.copy(submittedPriceType = SandboxPriceType.POINT) },
            { it.copy(referencePrice = 99.toBigDecimal()) }, { it.copy(executedPrice = null) },
            { it.copy(receivedAt = issued.minusSeconds(1)) },
        )
        for (transform in invalid) {
            val row = auditSnapshot(receipts = { listOf(transform(it)) }).rows.first()
            row.sandboxPriceAdvantageRub shouldBe null
        }
    }

    @Test
    fun `a review or a malformed sandbox receipt cannot support a comparison against holding`() {
        auditSnapshot(official = false).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        auditSnapshot(fillDay = 2).recommendations.first().sandboxPriceAdvantageRub shouldBe null
        val blankId = auditSnapshot(receipts = { listOf(it.copy(brokerOrderId = " ")) })
        blankId.execution.unknown shouldBe 1
        blankId.execution.averageAdverseSlippage shouldBe null
        blankId.rows.first().sandboxPriceAdvantageRub shouldBe null
        val invalid: List<(ShadowOrder) -> ShadowOrder> = listOf(
            { it.copy(brokerOrderId = null) },
            { it.copy(limitPrice = 101.toBigDecimal()) }, { it.copy(submittedLimit = 102.toBigDecimal()) },
            { it.copy(executedPrice = 101.toBigDecimal()) },
            { it.copy(submittedPriceType = null, submittedLimit = null) },
        )
        for (transform in invalid) {
            val row = auditSnapshot(receipts = { listOf(transform(it)) }).rows.first()
            row.sandboxPriceAdvantageRub shouldBe null
        }
        val sale = auditSnapshot(sale = true, receipts = { listOf(it.copy(executedPrice = 98.toBigDecimal())) })
        sale.rows.first().sandboxPriceAdvantageRub shouldBe null
    }

    @Test
    fun `a later trigger cannot retroactively qualify an earlier sandbox order`() {
        val row = auditSnapshot(horizon = 3, triggerDay = 5, conditionalFirst = true, fillDay = 2,
            receipts = { listOf(it.copy(createdAt = issued.plusSeconds(86400))) }).rows.first()
        row.endpointDate shouldBe LocalDate.of(2026, 12, 4)
        row.triggerReached shouldBe true
        row.sandboxPriceAdvantageRub shouldBe null
        row.noEntry shouldBe true
        row.hit shouldBe null
    }

    @Test
    fun `a review or an unpublished trigger cannot qualify even an otherwise valid receipt`() {
        val placed = issued.plusSeconds(2 * 86400)
        val receipt: (ShadowOrder) -> List<ShadowOrder> = { listOf(it.copy(createdAt = placed, receivedAt = placed.plusSeconds(30))) }
        val reviewOnly = auditSnapshot(horizon = 3, triggerDay = 3, conditionalFirst = true, fillDay = 3,
            officialTrigger = false, receipts = receipt)
        val sentAfterOrder = auditSnapshot(horizon = 3, triggerDay = 3, conditionalFirst = true, fillDay = 3,
            publicationDelaySeconds = 1, receipts = receipt)
        for (snapshot in listOf(reviewOnly, sentAfterOrder)) {
            val row = snapshot.rows.first()
            row.triggerReached shouldBe true
            row.hit shouldBe null
            row.signal shouldBe null
            row.sandboxPriceAdvantageRub shouldBe null
            row.noEntry shouldBe true
        }
    }

    @Test
    fun `an executed source trade stays visible when the sandbox lacks evidence`() {
        val snapshot = auditSnapshot(conditionalFirst = true, triggerDay = 2, sourceExecuted = true,
            receipts = { emptyList() }, checkTelegram = { message ->
                message shouldContain "Недостаточно данных об исполнении в песочнице · 1"
                message shouldContain "На исходном счёте сделка исполнена."
                message shouldContain "В песочнице не подтверждены цена и дата исполнения до горизонта оценки."
                message.contains("Без подтверждённого входа") shouldBe false
            })
        snapshot.recommendations.first().currentStatus shouldBe "EXECUTED"
        snapshot.rows.first().noEntry shouldBe true
    }

    @Test
    fun `conditional scoring requires the actual entry day and its index close even when a trigger exists`() {
        val unpriced = auditSnapshot(conditionalFirst = true, triggerDay = 2, receipts = { emptyList() })
        unpriced.rows.first().triggerReached shouldBe true
        unpriced.rows.first().noEntry shouldBe true
        unpriced.rows.first().hit shouldBe null
        val confirmed = auditSnapshot(horizon = 3, conditionalFirst = true, triggerDay = 3, fillDay = 3, receipts = {
            listOf(it.copy(createdAt = issued.plusSeconds(2 * 86400), executedPrice = 99.toBigDecimal()))
        })
        confirmed.rows.first().noEntry shouldBe false
        confirmed.rows.first().benchmarkHit shouldBe true
        confirmed.rows.first().signal?.asset shouldBe BigDecimal("0.111111111111")
        confirmed.recommendations.first().forecastReturn shouldBe BigDecimal("0.111111111111")
        val missingIndex = auditSnapshot(horizon = 3, conditionalFirst = true, triggerDay = 3, fillDay = 3,
            missingIndexDay = 3, receipts = { listOf(it.copy(createdAt = issued.plusSeconds(2 * 86400))) })
        missingIndex.rows.first().benchmarkHit shouldBe null
        missingIndex.rows.first().sandboxPriceAdvantageRub shouldBe 200.toBigDecimal()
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
        val snapshot = auditSnapshot(bond = true, basis = basis, accrued = 5.toBigDecimal(),
            actions = InstrumentActionsSource { null })
        snapshot.unverifiedUnits shouldBe 0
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
            Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC),
            instrumentActions = InstrumentActionsSource { InstrumentActions(emptyList()) })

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
        service.render(20) shouldContain "Угадано направление цены"
        service.render(20) shouldContain "Лучше индекса по направлению"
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
        val (snapshot, summary) = service.report(detailed.date, detailed.date.plusDays(4))
        snapshot.missingInstruments shouldBe 1
        summary.total shouldBe 1
        summary.insufficientData shouldBe 1
        summary.hitSamples shouldBe 0
        service.render(1) shouldContain "Детализация рекомендаций"
        service.render(1) shouldContain "Sandbox · PARTIAL"
        service.render(1) shouldContain "Тезис · Рост"
    }
}
