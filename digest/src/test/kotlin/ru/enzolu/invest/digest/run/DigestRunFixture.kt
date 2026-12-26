package ru.enzolu.invest.digest.run

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

internal class MutableClock(var current: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneId.of("UTC")
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = current
}

internal class DigestRunFixture(parts: List<String> = listOf("digest")) {
    var now: Instant = Instant.parse("2026-12-08T16:15:00Z")
    val date: LocalDate = LocalDate.parse("2026-12-08")
    val clock = MutableClock(now)
    val store = FakeDigestRunStore()
    var input = emptyInput()
    var build: (Instant) -> DigestInput = { buildCalls++; input }
    var buildCalls = 0
    var decide: DecisionPort? = null
    var diagnostics: DigestModelDiagnostics? = null
    var calendar: TradingCalendar = TradingCalendar { MarketSession.Trading(Instant.parse("2026-12-08T16:00:00Z")) }
    var renderWith: ((DigestInput, DigestRole, Commentary) -> List<String>)? = { _, _, _ -> store.nextParts }
    var sender: (String) -> SendOutcome = { SendOutcome.Accepted(1) }
    var destination = "owner-fingerprint"
    val sent = mutableListOf<String>()
    val finalParts = mutableListOf<Boolean>()
    val modelEligibleInput: DigestInput = eligibleInput()
    val invalidDecision = DecisionSet(false, listOf(EvidenceStatement("Неверный [F99]", listOf("F99"))), emptyList(), emptyList())
    val localizedInput: DigestInput = localizedInput()
    val render = DailyDigestRenderer()::render

    init {
        store.nextParts = parts
    }

    fun runner(manualCap: Int = DigestTiming.DEFAULT_MANUAL_CAP,
               research: ((DigestInput) -> DigestInput)? = null): DigestRunner = DigestRunner(
        research = research,
        clock = clock.also { it.current = now },
        manualCap = manualCap,
        store = store,
        calendar = calendar,
        build = build,
        decide = decide,
        render = renderWith ?: render,
        sender = object : DigestSender {
            override val destination: String get() = this@DigestRunFixture.destination
            override fun send(html: String, finalPart: Boolean): SendOutcome {
                finalParts += finalPart
                check(store.parts.any { part -> part.html == html && part.status == PartStatus.IN_FLIGHT }) {
                    "send called before persisted IN_FLIGHT"
                }
                store.events += "send:$html"
                return sender(html)
            }
        },
            diagnostics = diagnostics,
    )

    private fun emptyInput() = DigestInput(
        FactSheet(date, now, emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), null, false),
        null,
        emptyMap(),
    )

    private fun eligibleInput(): DigestInput {
        val fact = Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal("12345.67"), FactUnit.MONEY, ru.enzolu.invest.domain.money.CurrencyCode.RUB), FactSource.TINVEST, date, accountRef = "A1")
        val account = DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"), emptyList(), emptySet())
        val sheet = FactSheet(date, now, listOf(account), emptyList(), listOf(fact), emptySet(), emptyList(), PolicyStatus.DRAFT, true)
        val policy = testPolicy()
        return DigestInput(sheet, policy, emptyMap())
    }

    private fun localizedInput() = eligibleInput()

    private fun testPolicy() = InvestmentPolicy(
        status = PolicyStatus.DRAFT,
        strategic = Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("1000"), 1), emptyMap(), Ratio(BigDecimal(".15")),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        limits = Limits(
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))), LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))),
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))), emptyMap(), LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))),
            Ratio(BigDecimal(".05")), LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
            CreditLimits(requireNotNull(CreditRating.parse("AAA")), emptySet(), Ratio(BigDecimal.ONE), Ratio(BigDecimal.ONE)), Ratio.ZERO),
        tactical = Tactical(emptyMap(), StagedBuying(1, 1), Ratio(BigDecimal(".10")), PreCatalystBuy(false, Confidence.HIGH),
            AveragingDown(false, Ratio.ZERO, 0, 0), emptySet()),
        universe = Universe(false, "all", emptySet(), false, emptySet(), 0, 0, 0, emptySet()),
        rules = emptyList(),
    )
}

internal class FakeDigestRunStore : DigestRunStore {
    private val locks = ConcurrentHashMap<LocalDate, ReentrantLock>()
    private val data = ConcurrentHashMap<LocalDate, FakeDate>()
    var nextParts: List<String> = listOf("digest")
    val claims: MutableList<String> = mutableListOf()
    val events: MutableList<String> = mutableListOf()
    var afterConfirm: ((Int) -> Unit)? = null
    var beforeReadParts: (() -> Unit)? = null

    override fun recoveryDates(): List<LocalDate> {
        events += "recovery-dates"
        return data.keys.sorted()
    }

    override fun reviewReport(runId: Long) = data.values.asSequence().mapNotNull { it.archives[runId] }
        .mapNotNull { archive -> archive.reviewReport?.let {
            ru.enzolu.invest.domain.port.StoredReview(it.report(), archive.facts.facts)
        } }.firstOrNull()

    override fun latestReviewReport() = data.values.asSequence().flatMap { it.runs.asSequence() }
        .filter { it.role == DigestRole.REVIEW && it.status == DigestRunStatus.SENT }
        .maxByOrNull { it.id }?.let { reviewReport(it.id) }

    override fun <T : Any> tryWithDate(date: LocalDate, block: (LockedDigestDate) -> T): T? {
        events += "lock:$date"
        val lock = locks.computeIfAbsent(date) { ReentrantLock() }
        if (!lock.tryLock()) return null
        return try { block(data.computeIfAbsent(date) { FakeDate() }) } finally { lock.unlock() }
    }

    fun withHeldDate(date: LocalDate, block: () -> Unit) = locks.computeIfAbsent(date) { ReentrantLock() }.withLock(block)
    val runs get() = data.values.flatMap { it.runs }
    val parts get() = data.values.flatMap { it.parts.values.flatten() }
    val archives get() = data.values.mapNotNull { it.archive }

    fun seedRunning(date: LocalDate, started: Instant) {
        data.computeIfAbsent(date) { FakeDate() }.apply {
            runs += DigestRun(1, date, DigestRunKind.MANUAL, DigestRole.PREVIEW, DigestRunStatus.RUNNING, started, null, "owner-fingerprint", null)
        }
    }

    fun seedRendered(date: LocalDate, started: Instant, html: List<String>, role: DigestRole = DigestRole.PREVIEW) {
        data.computeIfAbsent(date) { FakeDate() }.apply {
            val id = (runs.size + 1).toLong()
            runs += DigestRun(id, date, DigestRunKind.MANUAL, role, DigestRunStatus.RENDERED, started, null, "owner-fingerprint", null)
            parts[id] = html.mapIndexed { index, value -> DigestPart(index, value, PartStatus.PENDING, null, null) }.toMutableList()
        }
    }

    fun forcePartStatus(status: PartStatus) {
        data.values.single().parts[1] = data.values.single().parts.getValue(1).map { it.copy(status = status) }.toMutableList()
    }

    fun clearForTest() {
        data.clear()
    }

    private inner class FakeDate : LockedDigestDate {
        val runs = mutableListOf<DigestRun>()
        val parts = mutableMapOf<Long, MutableList<DigestPart>>()
        var archive: DigestArchive? = null
        val archives = mutableMapOf<Long, DigestArchive>()
        override fun runs(): List<DigestRun> = runs.toList()
        override fun parts(runId: Long): List<DigestPart> {
            beforeReadParts?.invoke()
            return parts[runId]?.toList().orEmpty()
        }
        override fun researchReplay(): ResearchReplay? = runs.asSequence()
            .filter { it.role == DigestRole.PREVIEW && it.status == DigestRunStatus.SENT }
            .maxByOrNull { it.id }?.let { archives[it.id]?.researchReplay }
        override fun claimManualRequest(key: String): Boolean = synchronized(claims) {
            if (key in claims) false else { claims += key; true }
        }
        override fun start(kind: DigestRunKind, role: DigestRole, now: Instant, destination: String): DigestRun {
            events += "start:$kind:$role"
            val run = DigestRun((runs.size + 1).toLong(), runs.firstOrNull()?.date ?: LocalDate.parse("2026-12-08"), kind, role, DigestRunStatus.RUNNING, now, null, destination, null)
            runs += run
            return run
        }
        override fun rendered(runId: Long, archive: DigestArchive, parts: List<String>) {
            events += "rendered:$runId"
            this.archive = archive
            this.archives[runId] = archive
            this.parts[runId] = parts.mapIndexed { index, value -> DigestPart(index, value, PartStatus.PENDING, null, null) }.toMutableList()
            update(runId) { it.copy(status = DigestRunStatus.RENDERED) }
        }
        override fun publishReview(runId: Long, archive: DigestArchive, finishedAt: Instant) {
            this.archive = archive
            this.archives[runId] = archive
            update(runId) { it.copy(status = DigestRunStatus.SENT) }
        }
        override fun failBeforeRender(runId: Long, now: Instant) = update(runId) { it.copy(status = DigestRunStatus.FAILED) }
        override fun beginPart(runId: Long, ordinal: Int, now: Instant) {
            events += "begin:$ordinal"
            update(runId) { it.copy(firstAttemptAt = it.firstAttemptAt ?: now) }
            part(runId, ordinal) { it.copy(status = PartStatus.IN_FLIGHT) }
        }
        override fun confirmPart(runId: Long, ordinal: Int, messageId: Long, now: Instant) {
            part(runId, ordinal) { it.copy(status = PartStatus.SENT, messageId = messageId) }
            if (parts[runId].orEmpty().all { it.status == PartStatus.SENT }) update(runId) { it.copy(status = DigestRunStatus.SENT) }
            afterConfirm?.invoke(ordinal)
        }
        override fun deferPart(runId: Long, ordinal: Int, notBefore: Instant) = part(runId, ordinal) { it.copy(status = PartStatus.PENDING, notBefore = notBefore) }
        override fun unknownPart(runId: Long, ordinal: Int, now: Instant) {
            part(runId, ordinal) { it.copy(status = PartStatus.UNKNOWN) }
            update(runId) { it.copy(status = DigestRunStatus.DELIVERY_UNKNOWN) }
        }
        override fun failDelivery(runId: Long, ordinal: Int, reason: DeliveryFailure, now: Instant) {
            part(runId, ordinal) { it.copy(status = PartStatus.FAILED) }
            update(runId) { it.copy(status = DigestRunStatus.DELIVERY_FAILED, failure = reason) }
        }
        private fun update(id: Long, transform: (DigestRun) -> DigestRun) {
            val index = runs.indexOfFirst { it.id == id }
            check(index >= 0)
            runs[index] = transform(runs[index])
        }
        private fun part(id: Long, ordinal: Int, transform: (DigestPart) -> DigestPart) {
            val list = parts[id] ?: error("no parts")
            val index = list.indexOfFirst { it.ordinal == ordinal }
            check(index >= 0)
            list[index] = transform(list[index])
        }
    }
}
