package ru.enzolu.invest.digest.collect

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.digest.corporate.CalendarExclusion
import ru.enzolu.invest.digest.corporate.CalendarSnapshotCoverage
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.CorporateUniverse
import ru.enzolu.invest.digest.corporate.coverage
import ru.enzolu.invest.digest.run.MutableClock
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.domain.port.CorporateSourceException
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

class CorporateEventsSyncTest {
    private val now = Instant.parse("2026-12-13T16:09:00Z")
    private val day = now.moscowDate()
    private val a = InstrumentUid("a")
    private val b = InstrumentUid("b")
    private val c = InstrumentUid("c")
    private val clock = MutableClock(now)
    private val accounts = InMemoryAccounts()
    private val snapshotData = InMemorySnapshots()
    private val operationData = InMemoryOperations()
    private val instrumentData = InMemoryInstruments()
    private val snapshotReads = mutableListOf<Long>()
    private val operationReads = mutableListOf<Pair<Long, Instant>>()
    private val snapshots = object : PortfolioSnapshotRepository by snapshotData {
        override fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot> {
            snapshotReads += accountId
            return snapshotData.findRange(accountId, from, to)
        }
    }
    private val operations = object : OperationRepository by operationData {
        override fun findSince(accountId: Long, from: Instant): List<Operation> {
            operationReads += accountId to from
            return operationData.findSince(accountId, from)
        }
    }
    private val instruments: InstrumentRepository = instrumentData
    private val broker = object : BrokerPort by FakeBroker(now) {
        override fun accounts() = error("Corporate calendar must not sync the portfolio")
    }
    private val portfolio = PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)
    private val universe = CorporateUniverse(snapshots, operations, instruments)
    private val repository = MemoryChecks()
    private val source = RecordingSource()
    private val sync = collector()
    private val starts get() = source.calls.map { it.key to it.start }

    @Test
    fun `deduplicates real holdings and paces starts without DFA history reads`() {
        val first = account()
        val dfa = account(BrokerAccountType.DFA)
        val second = account()
        listOf(a, b, c).forEach(::share)
        save(first, now.minusSeconds(86400), b to 1)
        save(first, now, a to 1)
        save(second, now, a to 2)
        save(dfa, now, c to 1)

        sync.refreshSummary() shouldBe CorporateRefreshSummary(3, 3, interrupted = false)
        starts.map { it.first }.toSet() shouldBe setOf(CorporateKey(a, CorporateKind.DIVIDEND),
            CorporateKey(a, CorporateKind.REPORT), CorporateKey(b, CorporateKind.DIVIDEND))
        starts.zipWithNext().all { (x,y) -> Duration.between(x.second, y.second) >= Duration.ofSeconds(1) } shouldBe true
        starts.map { it.first } shouldBe listOf(dividend(a), report(a), dividend(b))
        snapshotReads shouldBe listOf(first, second)
        operationReads.map { it.first } shouldBe listOf(first, second)
        universe.load(portfolio.storedAccounts().reversed(), now).map { it.ref } shouldBe listOf("A1", "A3")
    }

    @Test
    fun `collects only explicit common and preferred shares even when unsupported positions have credits`() {
        val first = account()
        val preferred = InstrumentUid("preferred")
        val legacy = InstrumentUid("legacy")
        val adr = InstrumentUid("adr")
        val gdr = InstrumentUid("gdr")
        val reit = InstrumentUid("reit")
        share(a)
        share(preferred, ShareType.PREFERRED)
        share(legacy, null)
        share(adr, ShareType.ADR)
        share(gdr, ShareType.GDR)
        share(reit, ShareType.REIT)
        save(first, now, a to 1, preferred to 1, legacy to 1, adr to 1, gdr to 1, reit to 1)
        operation(first, gdr, now, OperationType.DIVIDEND)

        sync.refresh()

        starts.map { it.first } shouldBe listOf(dividend(a), dividend(preferred), report(a), report(preferred))
        universe.select(portfolio.storedAccounts(), clock.instant(), repository).accounts.single().excluded shouldBe
            listOf(legacy, adr, gdr, reit).associateWith { CalendarExclusion.UNSUPPORTED }
    }

    @Test
    fun `uses eligible predecessors and does not query history for a missing id`() {
        val first = account()
        val second = account()
        val third = account()
        share(a)
        share(b)
        share(c)
        val old = save(first, Instant.parse("2010-10-02T16:10:00Z"), a to 2)
        save(first, now.plusSeconds(3600), c to 1)
        val recent = save(second, now.minusSeconds(86400), b to 1)
        save(second, now.plusSeconds(86400), c to 1)
        save(third, now.plusSeconds(1), c to 1)
        val absent = StoredAccount(Account(null, "transient", AccountKind.REAL, "test", true), null)

        val loaded = universe.load(portfolio.storedAccounts() + absent, now)

        loaded.map { it.ref to it.current?.snapshot } shouldBe listOf(
            "A1" to old, "A2" to recent, "A3" to null, "A4" to null,
        )
        loaded.map { it.snapshotCoverage(now) } shouldBe listOf(
            CalendarSnapshotCoverage.STALE, CalendarSnapshotCoverage.STALE,
            CalendarSnapshotCoverage.MISSING, CalendarSnapshotCoverage.MISSING,
        )
        loaded.flatMap { it.known.keys }.toSet() shouldBe setOf(a, b)
        operationReads.map { it.first } shouldBe listOf(first, second, third)
        sync.refresh()
        starts.map { it.first }.toSet() shouldBe setOf(dividend(a), report(a), dividend(b), report(b))
    }

    @Test
    fun `keeps unknown unsupported and short shares as account coverage gaps only`() {
        val first = account()
        val second = account()
        val unsupported = InstrumentUid("other-board")
        val fund = InstrumentUid("fund")
        share(a)
        share(b)
        instruments.upsert(sberInstrument(now).copy(uid = unsupported, classCode = "OTHER"))
        instruments.upsert(sberInstrument(now).copy(uid = fund, type = InstrumentType.ETF))
        save(first, now.minusSeconds(86400), a to 1)
        save(first, now, a to -1, b to 0, c to 1, unsupported to 1, fund to 1)
        snapshots.save(snapshotData.findLatest(first)!!.copy(operationsSynced = false))
        save(second, now, a to 1)

        val selection = universe.select(portfolio.storedAccounts(), now, repository)

        selection.accounts.size shouldBe 2
        val (one, two) = selection.accounts
        one.excluded shouldBe mapOf(a to CalendarExclusion.SHORT, c to CalendarExclusion.UNRESOLVED,
            unsupported to CalendarExclusion.UNSUPPORTED, fund to CalendarExclusion.UNSUPPORTED)
        one.windows shouldBe emptyMap()
        one.account.snapshotCoverage(now) shouldBe CalendarSnapshotCoverage.PARTIAL
        two.windows.keys shouldBe setOf(dividend(a), report(a))
        selection.windows.keys shouldBe setOf(dividend(a), report(a))
    }

    @Test
    fun `treats the sold cutoff as inclusive and ignores canceled trades and future data`() {
        val first = account()
        val canceled = InstrumentUid("canceled")
        val future = InstrumentUid("future")
        val creditOnly = InstrumentUid("credit-only")
        listOf(a, b, c, canceled, future, creditOnly).forEach(::share)
        save(first, now.minus(Duration.ofDays(91)), c to 1)
        save(first, now.minus(Duration.ofDays(90)), b to 1)
        save(first, now)
        operation(first, a, now.minus(Duration.ofDays(90)), OperationType.SELL)
        operation(first, c, now.minus(Duration.ofDays(91)), OperationType.SELL)
        operation(first, canceled, now, OperationType.BUY, OperationState.CANCELED)
        operation(first, future, now.plusSeconds(1), OperationType.BUY)
        operation(first, creditOnly, now, OperationType.DIVIDEND)

        sync.refresh()

        starts.map { it.first } shouldBe listOf(dividend(a), dividend(b))
        val ledger = universe.load(portfolio.storedAccounts(), now).single()
        ledger.known.keys shouldBe setOf(a, b, c, canceled, creditOnly)
        ledger.operations.any { it.instrumentUid == future } shouldBe false
        operationReads.first().second shouldBe Instant.parse("2025-12-12T21:00:00Z")
    }

    @Test
    fun `extends the older pending window only on the account with relevant evidence`() {
        val priorOwner = account()
        val newerOwner = account()
        val blocked = account()
        val creditOwner = account()
        val record = day.minusDays(365)
        val buy = record.minusDays(3)
        val due = day.minusDays(30)
        val row = DividendRow(record.utcStart(), rub("3"), buy.utcStart(), due.utcStart())
        val expired = row.copy(at = record.plusDays(1).utcStart(), payment = due.minusDays(1).utcStart())
        share(a)
        share(b)
        save(priorOwner, buy.minusDays(2).utcStart(), a to 1)
        save(priorOwner, now)
        save(newerOwner, now, a to 1)
        save(blocked, buy.minusDays(2).utcStart(), a to 1)
        save(blocked, now)
        operation(blocked, null, buy.utcStart(), OperationType.SELL)
        save(creditOwner, now)
        operation(creditOwner, a, due.plusDays(30).utcStart(), OperationType.DIVIDEND)
        repository.seed(CorporateCheck(dividend(a), EventWindow(record, day.plusDays(90)),
            now.minusSeconds(22000), now.minusSeconds(22000), listOf(row, expired)))
        repository.seed(CorporateCheck(dividend(b), EventWindow(record, day.plusDays(90)),
            now.minusSeconds(22000), now.minusSeconds(22000), listOf(row)))
        repository.pending = mapOf(a to record, b to record)

        val selection = universe.select(portfolio.storedAccounts(), now, repository)

        val owners = selection.accounts.associateBy { it.account.ref }
        owners.keys shouldBe setOf("A1", "A2", "A3", "A4")
        owners.getValue("A1").windows.getValue(dividend(a)).from shouldBe record
        owners.getValue("A2").windows.getValue(dividend(a)).from shouldBe day.minusDays(90)
        owners.getValue("A3").windows shouldBe emptyMap()
        owners.getValue("A4").windows.getValue(dividend(a)).from shouldBe record
        owners.getValue("A1").includesDividend(a, row) shouldBe true
        owners.getValue("A1").includesDividend(a, expired) shouldBe false
        owners.getValue("A2").includesDividend(a, row) shouldBe false
        owners.getValue("A4").includesDividend(a, row) shouldBe true
        selection.checks.keys shouldBe setOf(dividend(a))
        operationReads.first().second shouldBe buy.minusDays(2).minusDays(1).utcStart().plusSeconds(21 * 3600)
        sync.refresh()
        source.calls.map { it.key to it.window.from }.toMap() shouldBe mapOf(
            dividend(a) to record, report(a) to day.minusDays(14),
        )
    }

    @Test
    fun `sold rows need past ownership or a matching credit on the same account`() {
        val first = account()
        val second = account()
        val buy = day.minusDays(3)
        val row = DividendRow(buy.plusDays(2).utcStart(), rub("3"), buy.utcStart(), day.utcStart())
        share(a)
        save(first, buy.utcStart(), a to 1)
        save(first, now)
        save(second, buy.minusDays(2).utcStart(), a to 1)
        save(second, now)
        operation(second, a, buy.utcStart(), OperationType.SELL)
        // An observed positive holding in an earlier snapshot does not survive a known intervening zero.
        val laterBuy = day.minusDays(1)
        val neither = row.copy(lastBuy = laterBuy.utcStart(), at = day.utcStart())
        save(first, laterBuy.minusDays(1).utcStart())
        val unknownCash = InstrumentUid("unknown-cash")
        operation(second, unknownCash, now, OperationType.DIVIDEND)

        val selected = universe.select(portfolio.storedAccounts(), now, repository).accounts
        selected.size shouldBe 2
        val (one, two) = selected

        one.includesDividend(a, row) shouldBe true
        one.includesDividend(a, neither) shouldBe false
        one.account.known.keys shouldBe setOf(a)
        two.account.operations.map { it.instrumentUid }.toSet() shouldBe setOf(a, unknownCash)
        val ambiguousDate = row.copy(lastBuy = Instant.parse("2026-12-09T22:00:00Z"))
        one.includesDividend(a, ambiguousDate) shouldBe false
        two.includesDividend(a, row) shouldBe false
        one.includesDividend(a, row.copy(lastBuy = day.plusDays(1).utcStart(), at = day.plusDays(2).utcStart())) shouldBe false
    }

    @Test
    fun `fresh covering checks count once per key and a recently failed check still leaves a gap`() {
        share(a)
        save(account(), now, a to 1)
        save(account(), now, a to 2)
        check(dividend(a), now.minusSeconds(30))
        check(report(a), now.minusSeconds(30))

        sync.refreshSummary() shouldBe CorporateRefreshSummary(2, 2, interrupted = false)
        check(dividend(a), now.minusSeconds(10), CorporateFailure.UNAVAILABLE)
        sync.refreshSummary() shouldBe CorporateRefreshSummary(2, 1, interrupted = false)
        source.calls shouldBe emptyList()
        repository.appended shouldBe emptyList()
    }

    @Test
    fun `an already interrupted worker returns before reading accounts or calling the source`() {
        share(a)
        save(account(), now, a to 1)
        try {
            Thread.currentThread().interrupt()
            val result = sync.refreshSummary()
            Thread.interrupted() shouldBe true
            result shouldBe CorporateRefreshSummary(0, 0, interrupted = true)
            snapshotReads shouldBe emptyList()
            source.calls shouldBe emptyList()
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `refreshes at exact six hour and thirty minute boundaries`() {
        val first = account()
        share(a)
        share(b)
        save(first, now, a to 1, b to 1)
        check(dividend(a), now.minusSeconds(21600).plusMillis(1))
        check(report(a), now.minusSeconds(21600))
        check(dividend(b), now.minusSeconds(1800).plusMillis(1), CorporateFailure.INVALID)
        check(report(b), now.minusSeconds(1800), CorporateFailure.UNAVAILABLE)

        sync.refreshSummary() shouldBe CorporateRefreshSummary(4, 3, interrupted = false)

        starts.map { it.first } shouldBe listOf(report(a), report(b))
    }

    @Test
    fun `a newly rolled window is fetched before a covering success ages six hours`() {
        clock.current = Instant.parse("2026-12-13T21:01:00Z")
        val first = account()
        share(a)
        save(first, now, a to 1)
        check(dividend(a), now)
        check(report(a), now)

        sync.refreshSummary() shouldBe CorporateRefreshSummary(2, 2, interrupted = false)

        source.calls.map { it.window } shouldBe listOf(
            EventWindow(LocalDate.parse("2026-09-15"), LocalDate.parse("2027-03-14")),
            EventWindow(LocalDate.parse("2026-11-30"), LocalDate.parse("2027-03-14")),
        )
    }

    @Test
    fun `limits starts to sixty with unchecked work ahead of older attempts`() {
        val first = account()
        val holdings = (1..31).map { InstrumentUid("uid-%02d".format(it)) }.onEach(::share)
        check(dividend(holdings[0]), now.minusSeconds(24000))
        check(report(holdings[0]), now.minusSeconds(28000))
        save(first, now, *holdings.map { it to 1 }.toTypedArray())

        sync.refreshSummary() shouldBe CorporateRefreshSummary(62, 60, interrupted = false)

        starts.map { it.first } shouldBe holdings.drop(1).map(::dividend) + holdings.drop(1).map(::report)
        starts.last().second shouldBe now.plusSeconds(59)
    }

    @Test
    fun `early wakeups wait only the remainder and do not drop or repeat requests`() {
        val first = account()
        listOf(a, b).forEach(::share)
        save(first, now, a to 1, b to 1)
        source.respond = { clock.current += Duration.ofMillis(70) }
        val waits = mutableListOf<Duration>()

        collector { wait ->
            waits += wait
            clock.current += when (waits.size) {
                1 -> wait.minusMillis(110)
                2 -> wait.minusMillis(5)
                else -> wait
            }
        }.refresh()

        val expected = listOf(dividend(a), dividend(b), report(a), report(b))
        starts shouldBe expected.mapIndexed { index, key -> key to now.plusSeconds(index.toLong()) }
        repository.appended.map { it.key } shouldBe expected
        waits shouldBe listOf(930L, 110L, 5L, 930L, 930L).map(Duration::ofMillis)
    }

    @Test
    fun `a stalled clock cannot cause unbounded waiting or an early request`() {
        val first = account()
        share(a)
        save(first, now, a to 1)
        var waits = 0

        val result = collector { check(++waits <= 10) { "unbounded wait" } }.refreshSummary()
        result shouldBe CorporateRefreshSummary(2, 1, interrupted = false)

        starts shouldBe listOf(dividend(a) to now)
    }

    @Test
    fun `an interruption while waiting out the remainder stops the queue`() {
        val first = account()
        share(a)
        save(first, now, a to 1)
        try {
            collector { wait ->
                if (clock.current == now) clock.current += wait.minusMillis(110)
                else throw InterruptedException()
            }.refreshSummary() shouldBe CorporateRefreshSummary(2, 1, interrupted = true)

            starts shouldBe listOf(dividend(a) to now)
            Thread.interrupted() shouldBe true
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `clips the deadline for a last start and stops at the total budget`() {
        val first = account()
        val holdings = (1..18).map { InstrumentUid("m-$it") }.onEach(::share)
        save(first, now, *holdings.map { it to 1 }.toTypedArray())
        val slowPause: (Duration) -> Unit = { clock.current += Duration.ofSeconds(88) }
        source.respond = { call -> if (call.start == now.plusSeconds(176)) clock.current += call.timeout }

        collector(slowPause).refreshSummary() shouldBe CorporateRefreshSummary(36, 3, interrupted = false)

        starts.map { it.second } shouldBe listOf(now, now.plusSeconds(88), now.plusSeconds(176))
        source.calls.map { it.timeout } shouldBe listOf(5L, 5L, 4L).map(Duration::ofSeconds)
        clock.current shouldBe now.plusSeconds(180)
    }

    @Test
    fun `does not start a call when a pause reaches the stop time`() {
        val first = account()
        share(a)
        save(first, now, a to 1)

        val result = collector { clock.current = now.plusSeconds(180) }.refreshSummary()
        result shouldBe CorporateRefreshSummary(2, 1, interrupted = false)

        starts.map { it.first } shouldBe listOf(dividend(a))
    }

    @Test
    fun `isolates per-key failures and never turns a failed database append into a provider result`() {
        val first = account()
        listOf(a, b, c).forEach(::share)
        save(first, now, a to 1, b to 1, c to 1)
        source.respond = { call ->
            clock.current += Duration.ofMillis(450)
            when (call.key) {
                dividend(a) -> throw CorporateSourceException(CorporateFailure.INVALID)
                dividend(b) -> throw CorporateSourceException(CorporateFailure.UNAVAILABLE)
            }
        }
        repository.onAppend = { if (it.key == dividend(c)) error("test storage failure") }

        sync.refreshSummary() shouldBe CorporateRefreshSummary(6, 3, interrupted = false)

        repository.appended.map { it.key to it.failure } shouldBe listOf(
            dividend(a) to CorporateFailure.INVALID, dividend(b) to CorporateFailure.UNAVAILABLE,
            report(a) to null, report(b) to null, report(c) to null,
        )
        repository.appended.take(2).map { it.rows } shouldBe listOf(null, null)
        repository.appended.last().rows shouldBe emptyList()
        repository.appended.map { Duration.between(it.attemptedAt, it.completedAt) }.toSet() shouldBe setOf(Duration.ofMillis(450))
    }

    @Test
    fun `auth and quota each stop the queue even if their check could not be saved`() {
        val first = account()
        share(a)
        save(first, now, a to 1)
        for (failure in listOf(CorporateFailure.AUTH, CorporateFailure.QUOTA)) {
            source.calls.clear()
            source.respond = { throw CorporateSourceException(failure) }
            repository.onAppend = { it.failure shouldBe failure; error("test storage failure") }

            sync.refreshSummary() shouldBe CorporateRefreshSummary(2, 0, interrupted = false)

            starts.map { it.first } shouldBe listOf(dividend(a))
            repository.appended shouldBe emptyList()
        }
    }

    @Test
    fun `interruptions stop refresh without publishing an invalid response`() {
        val first = account()
        share(a)
        save(first, now, a to 1)
        try {
            val waiting = collector { throw InterruptedException() }.refreshSummary()
            val waitingInterrupted = Thread.interrupted()
            waiting shouldBe CorporateRefreshSummary(2, 1, interrupted = true)
            starts.map { it.first } shouldBe listOf(dividend(a))
            waitingInterrupted shouldBe true
            source.calls.clear()
            source.respond = {
                Thread.currentThread().interrupt()
                throw CorporateSourceException(CorporateFailure.UNAVAILABLE)
            }
            val stopped = sync.refreshSummary()
            val stoppedInterrupted = Thread.interrupted()
            stopped shouldBe CorporateRefreshSummary(2, 1, interrupted = true)
            starts.map { it.first } shouldBe listOf(report(a))
            repository.appended.map { it.key } shouldBe listOf(dividend(a))
            stoppedInterrupted shouldBe true
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `coverage separates unchecked failed stale partial and covered empty observations`() {
        val required = EventWindow(day.minusDays(90), day.plusDays(90))
        val key = dividend(a)
        val fresh = CorporateCheck(key, required, now, now, emptyList())
        val incomplete = fresh.copy(window = EventWindow(required.from, required.through.minusDays(1)))
        val failed = fresh.copy(rows = null, failure = CorporateFailure.QUOTA)
        val stale = fresh.copy(attemptedAt = now.minusSeconds(129600), completedAt = now.minusSeconds(129600))
        val covered = fresh.copy(rows = listOf(DividendRow(day.utcStart(), rub("3"))))

        listOf(emptyList(), listOf(failed), listOf(stale), listOf(incomplete), listOf(fresh), listOf(covered))
            .map { EventHistory.of(it, now).coverage(required) } shouldBe listOf(
            CorporateCoverage.UNCHECKED, CorporateCoverage.FAILED, CorporateCoverage.STALE,
            CorporateCoverage.PARTIAL, CorporateCoverage.EMPTY, CorporateCoverage.FRESH,
        )
    }

    private fun collector(pause: (Duration) -> Unit = { clock.current += it }) =
        CorporateEventsSync(portfolio, universe, source, repository, clock, pause)

    private fun account(type: BrokerAccountType = BrokerAccountType.BROKERAGE): Long = accounts.upsert(
        Account(null, "test-${accounts.findAllActive().size}", AccountKind.REAL, "test", true, type),
    ).id!!

    private fun share(uid: InstrumentUid) = share(uid, ShareType.COMMON)

    private fun share(uid: InstrumentUid, shareType: ShareType?) {
        instruments.upsert(sberInstrument(now).copy(uid = uid, ticker = uid.value, name = uid.value, shareType = shareType))
    }

    private fun save(id: Long, at: Instant, vararg quantities: Pair<InstrumentUid, Int>): PortfolioSnapshot = PortfolioSnapshot(
        id, at.moscowDate(), at, rub(quantities.sumOf { it.second }.toString()), rub("0"), quantities.map { (uid, qty) ->
            Position(uid, BigDecimal.valueOf(qty.toLong()), rub(qty.toString()), rub("1"), rub("1"), null, null)
        }, operationsSynced = true,
    ).also(snapshots::save)

    private fun operation(id: Long, uid: InstrumentUid?, at: Instant, type: OperationType, state: OperationState = OperationState.EXECUTED) {
        operations.saveAll(listOf(Operation("$at-$uid-$type", id, null, at, type, "", state, uid, null, null, rub("1"))))
    }

    private fun check(key: CorporateKey, time: Instant, failure: CorporateFailure? = null) {
        repository.seed(CorporateCheck(key, EventWindow.of(day, key.kind), time, time,
            emptyList<DividendRow>().takeIf { failure == null }, failure))
    }

    private fun dividend(uid: InstrumentUid) = CorporateKey(uid, CorporateKind.DIVIDEND)
    private fun report(uid: InstrumentUid) = CorporateKey(uid, CorporateKind.REPORT)
    private fun LocalDate.utcStart() = atStartOfDay(UTC).toInstant()

    private class MemoryChecks : CorporateEventsRepository {
        val appended = mutableListOf<CorporateCheck>()
        val rows = mutableListOf<CorporateCheck>()
        var pending = emptyMap<InstrumentUid, LocalDate>()
        var onAppend: (CorporateCheck) -> Unit = {}

        fun seed(check: CorporateCheck) {
            rows += check.copy(id = rows.size + 1L)
        }

        override fun append(check: CorporateCheck) {
            onAppend(check)
            appended += check
            seed(check)
        }

        override fun history(keys: Set<CorporateKey>, asOf: Instant) = rows
            .filter { it.key in keys && it.completedAt <= asOf }.groupBy { it.key }

        override fun pending(asOf: Instant) = pending
    }

    private data class Call(val key: CorporateKey, val window: EventWindow, val start: Instant, val timeout: Duration)

    private inner class RecordingSource : CorporateEventsSource {
        val calls = mutableListOf<Call>()
        var respond: (Call) -> Unit = {}

        override fun dividends(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<DividendRow> {
            record(dividend(uid), window, timeout)
            return emptyList()
        }

        override fun reports(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<ReportRow> {
            record(report(uid), window, timeout)
            return emptyList()
        }

        private fun record(key: CorporateKey, window: EventWindow, timeout: Duration) {
            val call = Call(key, window, clock.instant(), timeout)
            calls += call
            respond(call)
        }
    }
}
