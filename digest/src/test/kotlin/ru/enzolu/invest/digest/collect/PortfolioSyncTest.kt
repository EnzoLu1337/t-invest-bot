package ru.enzolu.invest.digest.collect

import io.kotest.matchers.collections.shouldBeEmpty
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class PortfolioSyncTest {

    private val now = Instant.parse("2026-10-29T16:05:00Z")
    private val broker = FakeBroker(now)
    private val accounts = InMemoryAccounts()
    private val instruments = InMemoryInstruments()
    private val snapshots = InMemorySnapshots()
    private val operations = InMemoryOperations()
    private val sync = PortfolioSync(broker, accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `dividends refresh a previous Moscow day once and reuse the stored result`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        val yesterday = now.minusSeconds(86400)
        snapshots.save(broker.portfolio(account).copy(takenAt = yesterday,
            tradingDate = java.time.LocalDate.parse("2026-10-28"), operationsSynced = true))

        val result = sync.dividendAccounts()
        result.refreshFailed shouldBe false
        result.stored.single().sync?.snapshot?.takenAt shouldBe now
        sync.dividendAccounts().stored.single().sync?.snapshot?.operationsSynced shouldBe true
        broker.operationRequests.size shouldBe 1
    }

    @Test
    fun `dividends reuse recent snapshots but refresh operations and account inventory after fifteen minutes`() {
        val existing = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        accounts.upsert(Account(null, "returning", AccountKind.REAL, "Second", false))
        broker.accounts += BrokerAccount("returning", "Second", null)
        instruments.upsert(sberInstrument(now))
        val previous = now.minusSeconds(900)
        snapshots.save(broker.portfolio(existing).copy(takenAt = previous, operationsSynced = true))
        val beforeExpiry = PortfolioSync(broker, accounts, instruments, snapshots, operations,
            Clock.fixed(now.minusSeconds(1), ZoneOffset.UTC))
        beforeExpiry.dividendAccounts().stored.single().sync?.snapshot?.takenAt shouldBe previous

        val result = sync.dividendAccounts()
        result.stored.map { it.account.brokerAccountId }.toSet() shouldBe setOf("2000123456", "returning")
        result.stored.map { it.sync?.snapshot?.takenAt } shouldBe listOf(now, now)
        operations.findSince(existing.id!!, Instant.EPOCH).single().brokerOpId shouldBe "op-1"
    }

    @Test
    fun `dividends repair a recent fully flagged snapshot with a mismatched total`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        instruments.upsert(sberInstrument(now))
        snapshots.save(broker.portfolio(account).copy(totalValue = rub("500"), operationsSynced = true))

        val result = sync.dividendAccounts()
        result.refreshFailed shouldBe false
        result.stored.single().sync?.snapshot?.totalValue shouldBe rub("100000")
        result.stored.single().sync?.consistency?.ok shouldBe true
    }

    @Test
    fun `dividends retry unresolved holdings and back off if the catalogue stays unavailable`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        snapshots.save(broker.portfolio(account).copy(takenAt = now.minusSeconds(30), operationsSynced = true))
        broker.failInstruments = true

        repeat(2) {
            val result = sync.dividendAccounts()
            result.stored.single().sync?.snapshot?.takenAt shouldBe now
            result.stored.single().sync?.consistency?.ok shouldBe false
            result.refreshFailed shouldBe true
        }
        broker.operationRequests.size shouldBe 1
    }

    @Test
    fun `failed dividend refresh reuses saved data and backs off without retrying on each tap`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        val yesterday = now.minusSeconds(86400)
        snapshots.save(broker.portfolio(account).copy(takenAt = yesterday,
            tradingDate = java.time.LocalDate.parse("2026-10-28"), operationsSynced = true))
        var calls = 0
        val offline = object : BrokerPort by broker {
            override fun accounts(): List<BrokerAccount> {
                calls++
                throw BrokerException("private error")
            }
        }
        val reader = PortfolioSync(offline, accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC))
        repeat(2) {
            val result = reader.dividendAccounts()
            result.refreshFailed shouldBe true
            result.stored.single().sync?.snapshot?.takenAt shouldBe yesterday
        }
        calls shouldBe 1
    }

    @Test
    fun `dividends retry missing operation coverage without mistaking partial data for fresh`() {
        broker.failOperations = true
        val partial = sync.dividendAccounts()
        partial.refreshFailed shouldBe true
        partial.stored.single().sync?.snapshot?.operationsSynced shouldBe false
        broker.failOperations = false
        sync.syncAll()
        sync.dividendAccounts().refreshFailed shouldBe false
        broker.operationRequests.size shouldBe 2
    }

    @Test
    fun `operation range reaches the snapshot even after slow account discovery`() {
        val earlier = Clock.fixed(now.minusSeconds(30), ZoneOffset.UTC)
        val boundary = object : BrokerPort by broker {
            override fun operations(account: Account, from: Instant, to: Instant) =
                broker.operations(account, from, to).single().let {
                    listOf(it.copy(ts = now), it.copy(ts = now.plusNanos(1), brokerOpId = "later"))
                        .filter { op -> op.ts >= from && op.ts < to }
                }
        }
        val result = PortfolioSync(boundary, accounts, instruments, snapshots, operations, earlier).syncAll().single()
        operations.findSince(1, Instant.EPOCH).map { it.ts } shouldBe listOf(now)
        result.snapshot.operationsSynced shouldBe true
    }

    @Test
    fun `first sync stores account, snapshot, operations and instruments`() {
        val result = sync.syncAll().single()

        result.account shouldBe Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true)
        snapshots.findLatest(1) shouldBe result.snapshot
        operations.findSince(1, Instant.EPOCH).map { it.brokerOpId } shouldBe listOf("op-1")
        result.snapshot.operationsSynced shouldBe true
        result.savedOperations shouldBe 1
        broker.operationRequests.single() shouldBe (Instant.parse("2024-01-10T00:00:00Z") to now.plusNanos(1))
        instruments.findByUid(SBER) shouldBe sberInstrument(now)
        result.instruments shouldBe mapOf(SBER to sberInstrument(now))
        result.consistency.ok shouldBe true
    }

    @Test
    fun `an account without opening date syncs operations from the history start`() {
        broker.accounts = listOf(BrokerAccount("2000123456", "Брокерский счёт", null))

        sync.syncAll()

        broker.operationRequests.single().first shouldBe PortfolioSync.HISTORY_START
    }

    @Test
    fun `next sync requests operations from a week before the newest stored one`() {
        sync.syncAll()
        sync.syncAll()

        broker.operationRequests[1] shouldBe (OP_TS.minus(Duration.ofDays(7)) to now.plusNanos(1))
        operations.findSince(1, Instant.EPOCH).size shouldBe 1
    }

    @Test
    fun `operations window is replaced, not merged`() {
        sync.syncAll()
        broker.operationId = "op-1b"

        sync.syncAll()

        operations.findSince(1, Instant.EPOCH).map { it.brokerOpId } shouldBe listOf("op-1b")
    }

    @Test
    fun `snapshot is stored even when operations cannot be fetched`() {
        broker.failOperations = true

        shouldThrow<BrokerException> { sync.syncAll() }

        snapshots.findLatest(1) shouldBe broker.portfolio(accounts.findByBrokerAccountId("2000123456")!!).copy(operationsSynced = false)
    }

    @Test
    fun `old executed sales repair missing catalogue entries outside the replacement window`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        val old = InstrumentUid("sold")
        val sale = broker.operations(account, Instant.EPOCH, now).single().copy(brokerOpId = "old",
            ts = now.minus(Duration.ofDays(90)), instrumentUid = old, type = OperationType.SELL,
            rawType = "OPERATION_TYPE_SELL", amount = rub("100"))
        operations.saveAll(listOf(sale, sale.copy(brokerOpId = "duplicate"),
            sale.copy(brokerOpId = "cancelled", instrumentUid = InstrumentUid("void"), state = OperationState.CANCELED)))
        broker.catalogue += old to sberInstrument(now).copy(uid = old, ticker = "OLD")
        instruments.upsert(sberInstrument(now))
        operations.saveAll(broker.operations(account, Instant.EPOCH, now))

        sync.syncAll().single().instruments.keys shouldBe setOf(SBER)
        instruments.findByUid(old) shouldBe broker.catalogue[old]
        sync.syncAll()
        broker.instrumentRequests shouldBe listOf(old)
        operations.findSince(1, Instant.EPOCH).first() shouldBe sale
    }

    @Test
    fun `missing historical entries rotate past failures and reject a different UID`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Broker", true))
        val recent = broker.operations(account, Instant.EPOCH, now).single()
        val ids = (1..4).map { InstrumentUid("old-$it") }
        operations.saveAll(listOf(recent) + ids.map {
            recent.copy(brokerOpId = it.value, instrumentUid = it, ts = now.minus(Duration.ofDays(30)))
        })
        instruments.upsert(sberInstrument(now))
        broker.catalogue += ids[1] to sberInstrument(now).copy(uid = InstrumentUid("unexpected"))
        broker.catalogue += ids.last() to sberInstrument(now).copy(uid = ids.last())
        val flaky = object : BrokerPort by broker {
            override fun instrument(uid: InstrumentUid) = broker.instrument(uid).also {
                if (uid == ids.first()) throw BrokerException("unavailable")
            }
        }
        val collector = PortfolioSync(flaky, accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC))
        collector.syncAll().single().consistency.ok shouldBe true
        broker.instrumentRequests shouldBe ids.take(3)
        instruments.findByUid(InstrumentUid("unexpected")) shouldBe null
        broker.instrumentRequests.clear()
        collector.syncAll()
        broker.instrumentRequests.first() shouldBe ids.last()
        instruments.findByUid(ids.last()) shouldBe broker.catalogue[ids.last()]
    }

    @Test
    fun `current catalogue response with a different UID is ignored`() {
        val unexpected = InstrumentUid("unexpected-current")
        broker.catalogue = mapOf(SBER to sberInstrument(now).copy(uid = unexpected))

        val result = sync.syncAll().single()

        result.instruments shouldBe emptyMap()
        instruments.findByUid(SBER) shouldBe null
        instruments.findByUid(unexpected) shouldBe null
        result.consistency.problems shouldContain UnresolvedInstrument(SBER)
    }

    @Test
    fun `non broker catalogue failures keep the snapshot and mark the position unresolved`() {
        val malformed = object : BrokerPort by broker {
            override fun instrument(uid: InstrumentUid): ru.enzolu.invest.domain.instrument.Instrument? {
                throw IllegalArgumentException("malformed broker payload")
            }
        }
        val collector = PortfolioSync(malformed, accounts, instruments, snapshots, operations,
            Clock.fixed(now, ZoneOffset.UTC))

        val result = collector.syncAll().single()

        snapshots.findLatest(1) shouldBe result.snapshot
        result.instruments shouldBe emptyMap()
        result.consistency.problems shouldContain UnresolvedInstrument(SBER)
    }

    @Test
    fun `fresh instruments are not fetched again`() {
        sync.syncAll()
        broker.instrumentRequests.clear()

        sync.syncAll()

        broker.instrumentRequests shouldBe emptyList()
    }

    @Test
    fun `stale instruments are refreshed`() {
        instruments.upsert(sberInstrument(now.minus(Duration.ofDays(8)), name = "Старое имя"))

        sync.syncAll()

        instruments.findByUid(SBER)!!.name shouldBe "Сбербанк"
    }

    @Test
    fun `a stale instrument is kept when the refresh fails`() {
        val stale = sberInstrument(now.minus(Duration.ofDays(8)), name = "Старое имя")
        instruments.upsert(stale)
        broker.failInstruments = true

        val result = sync.syncAll().single()

        result.instruments shouldBe mapOf(SBER to stale)
        result.consistency.ok shouldBe true
    }

    @Test
    fun `snapshot is stored even when instruments cannot be fetched`() {
        broker.failInstruments = true

        val result = sync.syncAll().single()

        snapshots.findLatest(1) shouldBe result.snapshot
        result.consistency.problems shouldContain UnresolvedInstrument(SBER)
    }

    @Test
    fun `real accounts missing at the broker are deactivated`() {
        accounts.upsert(Account(null, "2000999999", AccountKind.REAL, "Закрытый", true))

        sync.syncAll()

        accounts.findByBrokerAccountId("2000999999")!!.active shouldBe false
    }

    @Test
    fun `broker failures propagate`() {
        val failing = PortfolioSync(
            object : BrokerPort by broker {
                override fun accounts(): List<BrokerAccount> = throw BrokerException("T-Invest UNAVAILABLE")
            },
            accounts, instruments, snapshots, operations, Clock.fixed(now, ZoneOffset.UTC),
        )

        shouldThrow<BrokerException> { failing.syncAll() }
    }

    @Test
    fun `latestStored returns stored snapshots with resolved instruments`() {
        val synced = sync.syncAll().single()

        val stored = sync.latestStored().single()

        stored shouldBe synced.copy(savedOperations = 0)
    }

    @Test
    fun `storedAccounts keeps active accounts without snapshots`() {
        val account = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Брокерский счёт", true))

        sync.storedAccounts() shouldBe listOf(StoredAccount(account, null))
        sync.latestStored() shouldBe emptyList<AccountSync>()
    }

    @Test
    fun `DFA account type is stored and consistency check is skipped`() {
        broker.accounts = listOf(BrokerAccount(
            "2000123456", "ЦФА", Instant.parse("2024-01-10T00:00:00Z"), BrokerAccountType.DFA,
        ))
        broker.failInstruments = true

        val result = sync.syncAll().single()

        result.account.brokerType shouldBe BrokerAccountType.DFA
        result.consistency.problems.shouldBeEmpty()
        result.consistency.totalChecked shouldBe false
    }

    @Test
    fun `stale catalogue refresh keeps the new profile metadata`() {
        instruments.upsert(sberInstrument(now.minus(Duration.ofDays(8))))
        val refreshed = sberInstrument(now).copy(qualifiedOnly = true, fundFocus = "fixed_income")
        broker.catalogue = mapOf(SBER to refreshed)

        sync.syncAll().single().instruments.getValue(SBER) shouldBe refreshed
        instruments.findByUid(SBER) shouldBe refreshed
    }
}
