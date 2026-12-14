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
