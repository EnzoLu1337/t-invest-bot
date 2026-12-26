package ru.enzolu.invest.storage

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.exception.CommandExecutionException
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.InvalidDataAccessApiUsageException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.time.moscowDate

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class CorporateEventsRepositoryTest @Autowired constructor(
    private val repo: CorporateEventsRepository,
    private val jdbc: JdbcClient,
    private val transactions: PlatformTransactionManager,
    private val postgres: PostgreSQLContainer,
) {
    private val t = Instant.parse("2026-08-10T12:00:00Z")
    private val key = CorporateKey(InstrumentUid("a"), CorporateKind.DIVIDEND)
    private val window = EventWindow.of(t.moscowDate(), key.kind)

    @Test
    fun `completed checks stay visible in history and failure does not retract a pending dividend`() {
        val row = DividendRow(t, Money.of("11.09", CurrencyCode.RUB), payment = t.plusSeconds(86400))
        val first = CorporateCheck(key, window, t, t, listOf(row))
        repo.append(first)
        repo.append(first.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1)))
        repo.append(first.copy(attemptedAt = t.plusSeconds(2), completedAt = t.plusSeconds(2), rows = null, failure = CorporateFailure.INVALID))
        val firstHistory = repo.history(setOf(key), t)
        firstHistory.keys shouldBe setOf(key)
        firstHistory.getValue(key).single().rows shouldBe listOf(row)
        repo.history(setOf(key), t.plusSeconds(2)).getValue(key).map { it.rows } shouldBe listOf(listOf(row), listOf(row), null)
        repo.pending(t.plusSeconds(2))[key.uid] shouldBe row.day
        val batches = batchIds(key)
        batches.size shouldBe 2
        batches.distinct().size shouldBe 1
    }

    @Test
    fun `normalized batches deduplicate rows but keep every revision and distinguish no rows from failure`() {
        val firstRow = DividendRow(t, Money.of("11.090000000", CurrencyCode.RUB))
        val otherRow = DividendRow(t.plusSeconds(86400), amount = null)
        val first = CorporateCheck(key, window, t, t, listOf(otherRow, firstRow, firstRow))
        repo.append(first)
        val repeated = first.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1), rows = listOf(firstRow, otherRow))
        repo.append(repeated)
        val changed = firstRow.copy(amount = Money.of("11.12", CurrencyCode.RUB))
        repo.append(repeated.copy(attemptedAt = t.plusSeconds(2), completedAt = t.plusSeconds(2), rows = listOf(changed, otherRow)))
        repo.append(repeated.copy(attemptedAt = t.plusSeconds(3), completedAt = t.plusSeconds(3)))
        repo.append(repeated.copy(attemptedAt = t.plusSeconds(4), completedAt = t.plusSeconds(4), rows = emptyList()))
        repo.append(repeated.copy(attemptedAt = t.plusSeconds(5), completedAt = t.plusSeconds(5), rows = null, failure = CorporateFailure.QUOTA))

        repo.history(setOf(key), t).getValue(key).single().rows shouldBe listOf(firstRow, otherRow)
        val history = repo.history(setOf(key), t.plusSeconds(5)).getValue(key)
        history.map { it.rows } shouldBe listOf(listOf(firstRow, otherRow), listOf(firstRow, otherRow),
            listOf(changed, otherRow), listOf(firstRow, otherRow), emptyList(), null)
        history.map { it.failure } shouldBe listOf(null, null, null, null, null, CorporateFailure.QUOTA)
        val batches = batchIds(key)
        batches.size shouldBe 5
        batches[0] shouldBe batches[1]
        batches.distinct().size shouldBe 4
        jdbc.sql("""
            select rows_json -> 0 -> 'amount' -> 'amount' = '"11.09"'::jsonb
               and rows_json -> 0 -> 'amount' ->> 'currency' = 'RUB'
               and rows_json -> 0 -> 'payment' = 'null'::jsonb
            from corporate_batch where id = :id
        """.trimIndent()).param("id", batches.first()).query(Boolean::class.java).single() shouldBe true
    }

    @Test
    fun `as of uses completion time and sequence breaks ties without rounding source dates`() {
        val completion = t.plusSeconds(1)
        val source = Instant.parse("2026-08-10T21:59:59.999999999Z")
        val row = DividendRow(source, Money.of("0.000000001", CurrencyCode.RUB),
            lastBuy = source.minusSeconds(86400), payment = source.plusSeconds(86400),
            declared = source.minusSeconds(172800), type = "Regular Cash", close = Money.of("29.020000001", CurrencyCode.USD),
            createdAt = source.minusNanos(3))
        val first = CorporateCheck(key, window, t.plusNanos(1999), completion.plusNanos(999), listOf(row))
        val laterRow = row.copy(createdAt = source.plusNanos(1))
        repo.append(first)
        repo.append(first.copy(attemptedAt = t.plusNanos(999), rows = listOf(laterRow)))

        repo.history(setOf(key), completion.minusNanos(1)) shouldBe emptyMap()
        val history = repo.history(setOf(key), completion).getValue(key)
        history.map { it.attemptedAt } shouldBe listOf(t.plusNanos(1000), t)
        history.map { it.completedAt } shouldBe listOf(completion, completion)
        history.map { it.rows } shouldBe listOf(listOf(row), listOf(laterRow))
        history.all { it.key == key && it.window == window && it.id > 0 } shouldBe true
        (history[0].id < history[1].id) shouldBe true
        batchIds(key).distinct().size shouldBe 2
    }

    @Test
    fun `history returns only the exact requested UID and kind pairs including typed reports`() {
        val reportKey = key.copy(kind = CorporateKind.REPORT)
        val secondKey = key.copy(uid = InstrumentUid("b"))
        val reportWindow = EventWindow.of(t.moscowDate(), reportKey.kind)
        val publication = t.plusNanos(123)
        val report = ReportRow(publication, 2026, 2, "QUARTER", createdAt = publication.minusNanos(111))
        val alternate = report.copy(at = publication.plusSeconds(86400), createdAt = null)
        repo.append(CorporateCheck(reportKey, reportWindow, t, t, listOf(alternate, report)))
        repo.append(CorporateCheck(secondKey, window, t, t, emptyList()))
        repo.append(CorporateCheck(key, window, t, t, emptyList()))
        repo.append(CorporateCheck(secondKey.copy(kind = CorporateKind.REPORT), reportWindow, t, t, emptyList()))

        val history = repo.history(setOf(reportKey, secondKey), t)
        history.keys shouldBe setOf(reportKey, secondKey)
        history.getValue(reportKey).single().rows shouldBe listOf(report, alternate)
        history.getValue(secondKey).single().rows shouldBe emptyList()
        repo.history(emptySet(), t) shouldBe emptyMap()
    }

    @Test
    fun `pending uses inclusive Moscow cutoffs and only the newest visible successful dividend batch`() {
        val cutoff = Instant.parse("2026-08-10T21:01:00Z") // August 11 in Moscow.
        val olderWindow = EventWindow(LocalDate.parse("2025-08-01"), window.through)
        val payment = Instant.parse("2026-07-12T00:00:00Z") // Exactly 30 calendar days earlier.
        val firstPending = DividendRow(Instant.parse("2025-08-11T00:00:00Z"), null, payment = payment)
        val observations = listOf(
            firstPending.copy(at = firstPending.at.minusSeconds(86400)),
            firstPending.copy(at = firstPending.at.plusSeconds(86400), payment = payment.minusSeconds(1)),
            firstPending.copy(at = firstPending.at.plusSeconds(172800), type = "Cancelled"),
            firstPending.copy(at = firstPending.at.plusSeconds(259200), payment = null),
            firstPending.copy(at = firstPending.at.plusSeconds(345600)),
            firstPending,
        )
        val first = CorporateCheck(key, olderWindow, cutoff.minusSeconds(3), cutoff.minusSeconds(3), observations)
        repo.append(first)
        repo.append(first.copy(key = key.copy(uid = InstrumentUid("not-pending")), rows = observations.subList(0, 4)))
        repo.append(first.copy(attemptedAt = cutoff.minusSeconds(2), completedAt = cutoff.minusSeconds(2),
            rows = null, failure = CorporateFailure.UNAVAILABLE))
        repo.append(first.copy(attemptedAt = cutoff.minusSeconds(1), completedAt = cutoff.plusSeconds(1), rows = emptyList()))

        repo.pending(cutoff) shouldBe mapOf(key.uid to LocalDate.parse("2025-08-11"))
        repo.pending(cutoff.plusSeconds(1)) shouldBe emptyMap()
    }

    @Test
    fun `replay checks normalized timestamps and canonical rows without allocating another batch`() {
        val row = DividendRow(t, null)
        val check = CorporateCheck(key, window, t.plusNanos(10), t.plusNanos(20), listOf(row))
        repo.append(check)
        repo.append(check.copy(attemptedAt = t.plusNanos(100), rows = listOf(row, row), completedAt = t.plusNanos(900), id = 123))
        repo.history(setOf(key), t).getValue(key).size shouldBe 1
        batchIds(key).size shouldBe 1
    }

    @Test
    fun `different payload or check metadata cannot replay the same attempted timestamp`() {
        val row = DividendRow(t, null)
        val check = CorporateCheck(key, window, t, t, listOf(row))
        val before = batchCount()
        repo.append(check)
        for (conflict in listOf(
            check.copy(rows = emptyList()),
            check.copy(window = window.copy(through = window.through.plusDays(1))),
            check.copy(completedAt = t.plusSeconds(1)),
            check.copy(rows = null, failure = CorporateFailure.INVALID),
        )) {
            val rejected = shouldThrow<InvalidDataAccessApiUsageException> { repo.append(conflict) }
            (rejected.cause is IllegalArgumentException) shouldBe true
        }
        batchCount() shouldBe before + 1
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `concurrent duplicate appends on separate committed connections share one check and batch`() {
        val concurrentKey = key.copy(uid = InstrumentUid("synthetic-concurrent"))
        val check = CorporateCheck(concurrentKey, window, t, t, emptyList())
        val barrier = CyclicBarrier(2)
        val before = batchCount()
        try {
            Executors.newFixedThreadPool(2).use { executor ->
                val results = List(2) {
                    executor.submit(Callable {
                        TransactionTemplate(transactions).execute {
                            val pid = jdbc.sql("select pg_backend_pid()").query(Int::class.java).single()
                            barrier.await(10, SECONDS)
                            repo.append(check)
                            pid
                        }
                    })
                }
                results.map { it.get(20, SECONDS) }.distinct().size shouldBe 2
            }
            repo.history(setOf(concurrentKey), t).getValue(concurrentKey).size shouldBe 1
            batchCount() shouldBe before + 1
        } finally {
            TransactionTemplate(transactions).executeWithoutResult {
                val batches = batchIds(concurrentKey)
                jdbc.sql("delete from corporate_check where uid = :uid").param("uid", concurrentKey.uid.value).update()
                if (batches.isNotEmpty()) jdbc.sql("delete from corporate_batch where id in (:ids)").param("ids", batches).update()
            }
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `a rejected check insert rolls back its newly inserted batch`() {
        val rejectedKey = key.copy(uid = InstrumentUid("synthetic-rejected"))
        val before = batchCount()
        jdbc.sql("alter table corporate_check add constraint synthetic_reject check (uid <> 'synthetic-rejected')").update()
        try {
            shouldThrow<DataIntegrityViolationException> {
                repo.append(CorporateCheck(rejectedKey, window, t, t, listOf(DividendRow(t, null))))
            }
            repo.history(setOf(rejectedKey), t) shouldBe emptyMap()
            batchCount() shouldBe before
        } finally {
            jdbc.sql("alter table corporate_check drop constraint synthetic_reject").update()
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `Liquibase rolls back and reapplies operation evidence and corporate metadata in order`() {
        val schema = "corporate_migration_test"
        postgres.createConnection("").use { connection ->
            connection.createStatement().use { it.executeUpdate("create schema $schema") }
        }
        try {
            postgres.createConnection("").use { connection ->
                connection.schema = schema
                val schemaJdbc = JdbcClient.create(SingleConnectionDataSource(connection, true))
                val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
                database.defaultSchemaName = schema
                database.liquibaseSchemaName = schema
                Liquibase("db/changelog/db.changelog-master.yaml", ClassLoaderResourceAccessor(), database).use { liquibase ->
                    liquibase.update(Contexts(), LabelExpression())
                    migrationState(schemaJdbc, schema) shouldBe listOf(true, true, true, true)
                    fun evidenceColumns() = schemaJdbc.sql("""
                        select count(*) from information_schema.columns where table_schema = :schema
                        and table_name = 'operation' and column_name in ('asset_uid', 'position_uid', 'figi', 'instrument_kind')
                    """.trimIndent()).param("schema", schema).query(Long::class.java).single()
                    fun watchTable() = schemaJdbc.sql("select to_regclass('watchlist') is not null")
                        .query(Boolean::class.java).single()
                    fun observations() = schemaJdbc.sql("select to_regclass('financial_observation') is not null")
                        .query(Boolean::class.java).single()
                    fun screens() = schemaJdbc.sql("select to_regclass('share_screen') is not null")
                        .query(Boolean::class.java).single()
                    fun bonds() = schemaJdbc.sql("select to_regclass('bond_screen') is not null")
                        .query(Boolean::class.java).single()
                    fun funds() = schemaJdbc.sql("select to_regclass('fund_screen') is not null")
                        .query(Boolean::class.java).single()
                    fun reviews() = schemaJdbc.sql("select to_regclass('candidate_review') is not null")
                        .query(Boolean::class.java).single()
                    // Liquibase 5 sorts by DATEEXECUTED before ORDEREXECUTED. Give this disposable
                    // schema one timestamp so rollback follows actual application order even on VM clock jumps.
                    schemaJdbc.sql("update $schema.databasechangelog set dateexecuted = timestamp '2026-01-01 00:00:00'")
                        .update()
                    connection.commit()
                    fun feeds() = schemaJdbc.sql("select to_regclass('candidate_feed') is not null")
                        .query(Boolean::class.java).single()
                    fun excerpts() = schemaJdbc.sql("select to_regclass('candidate_excerpt') is not null")
                        .query(Boolean::class.java).single()
                    fun headlineReviews() = schemaJdbc.sql("select to_regclass('digest_headline_review') is not null")
                        .query(Boolean::class.java).single()
                    fun calendar() = schemaJdbc.sql("select to_regclass('macro_calendar_event') is not null")
                        .query(Boolean::class.java).single()
                    fun digestObservations() = schemaJdbc.sql("select to_regclass('digest_observation') is not null")
                        .query(Boolean::class.java).single()
                    fun recommendations() = schemaJdbc.sql("select to_regclass('digest_recommendation') is not null")
                        .query(Boolean::class.java).single()
                    fun reviewsTable() = schemaJdbc.sql("select to_regclass('digest_trade_review') is not null")
                        .query(Boolean::class.java).single()
                    fun dialogues() = schemaJdbc.sql("select to_regclass('assistant_dialogue') is not null")
                        .query(Boolean::class.java).single()
                    fun candidateLifecycle() = schemaJdbc.sql("select to_regclass('candidate_lifecycle') is not null")
                        .query(Boolean::class.java).single()
                    fun candidateLifecycleFingerprint() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'candidate_lifecycle' and column_name = 'fingerprint'")
                        .query(Int::class.java).single()
                    fun dividendYield() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'fundamentals' and column_name = 'dividend_yield'")
                        .query(Int::class.java).single()
                    fun consensusColumn() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'fundamentals' and column_name = 'consensus'")
                        .query(Int::class.java).single()
                    fun marketBreadth() = schemaJdbc.sql("select to_regclass('market_breadth') is not null")
                        .query(Boolean::class.java).single()
                    fun marketCommodity() = schemaJdbc.sql("select to_regclass('market_commodity_future') is not null")
                        .query(Boolean::class.java).single()
                    fun thesis() = schemaJdbc.sql("select to_regclass('thesis') is not null")
                        .query(Boolean::class.java).single()
                    fun watchlistCandidateState() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'watchlist' and column_name = 'status'")
                        .query(Int::class.java).single()
                    fun shadowOrders() = schemaJdbc.sql("select to_regclass('shadow_order') is not null")
                        .query(Boolean::class.java).single()
                    fun shadowOrderBond() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'shadow_order' and column_name = 'bond'")
                        .query(Int::class.java).single()
                    fun reviewKindConstraint() = schemaJdbc.sql("""
                        select count(*) from pg_constraint c
                        join pg_class t on t.oid = c.conrelid
                        join pg_namespace n on n.oid = t.relnamespace
                        where n.nspname = current_schema() and t.relname = 'digest_run'
                        and exists (select 1 from pg_attribute a where a.attrelid = t.oid and a.attnum = any(c.conkey) and a.attname = 'kind')
                        and position('''REVIEW''' in pg_get_constraintdef(c.oid)) > 0
                    """.trimIndent()).query(Int::class.java).single()
                    fun reviewRoleConstraint() = schemaJdbc.sql("""
                        select count(*) from pg_constraint c
                        join pg_class t on t.oid = c.conrelid
                        join pg_namespace n on n.oid = t.relnamespace
                        where n.nspname = current_schema() and t.relname = 'digest_run'
                        and exists (select 1 from pg_attribute a where a.attrelid = t.oid and a.attnum = any(c.conkey) and a.attname = 'role')
                        and position('''REVIEW''' in pg_get_constraintdef(c.oid)) > 0
                    """.trimIndent()).query(Int::class.java).single()
                    fun acceptsReviewCalls() = schemaJdbc.sql("""
                        select count(*) from pg_constraint where conrelid = 'llm_call'::regclass
                            and conname = 'llm_call_task_check' and position('''REVIEW''' in pg_get_constraintdef(oid)) > 0
                    """.trimIndent()).query(Int::class.java).single()
                    acceptsReviewCalls() shouldBe 1
                    liquibase.rollback(1, Contexts(), LabelExpression()) // 064
                    acceptsReviewCalls() shouldBe 0
                    fun checkStage() = schemaJdbc.sql("""
                        select count(*) from information_schema.columns where table_schema = :schema
                        and table_name = 'issue_rating_check' and column_name = 'check_stage'
                    """.trimIndent()).param("schema", schema).query(Long::class.java).single()
                    checkStage() shouldBe 1L
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    checkStage() shouldBe 0L
                    fun quoteColumns() = schemaJdbc.sql("""
                        select count(*) from information_schema.columns where table_schema = current_schema()
                        and ((table_name = 'shadow_order' and column_name in
                            ('submitted_limit', 'submitted_price_type', 'executed_currency'))
                            or (table_name = 'instrument' and column_name = 'bond_tick_points'))
                    """.trimIndent()).query(Int::class.java).single()
                    quoteColumns() shouldBe 4
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    quoteColumns() shouldBe 3
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    quoteColumns() shouldBe 0
                    dialogues() shouldBe true
                    candidateLifecycle() shouldBe true
                    candidateLifecycleFingerprint() shouldBe 1
                    dividendYield() shouldBe 1
                    consensusColumn() shouldBe 1
                    reviewKindConstraint() shouldBe 1
                    reviewRoleConstraint() shouldBe 1
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    schemaJdbc.sql("select count(*) from databasechangelog where id = '061-trade-close-nullability'")
                        .query(Int::class.java).single() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reviewRoleConstraint() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reviewKindConstraint() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    shadowOrders() shouldBe true
                    shadowOrderBond() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    shadowOrders() shouldBe false
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    thesis() shouldBe false
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    watchlistCandidateState() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    consensusColumn() shouldBe 0
                    marketCommodity() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    marketCommodity() shouldBe false
                    marketBreadth() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    marketBreadth() shouldBe false
                    dividendYield() shouldBe 1
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    dividendYield() shouldBe 0
                    candidateLifecycle() shouldBe true
                    candidateLifecycleFingerprint() shouldBe 1
                    dialogues() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    candidateLifecycle() shouldBe true
                    candidateLifecycleFingerprint() shouldBe 0
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    candidateLifecycle() shouldBe false
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    dialogues() shouldBe false
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reviewsTable() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reviewsTable() shouldBe false
                    fun triggers() = schemaJdbc.sql("select to_regclass('digest_trade_trigger') is not null")
                        .query(Boolean::class.java).single()
                    triggers() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    triggers() shouldBe false
                    fun reasons() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'digest_trade_close' and column_name = 'reason'")
                        .query(Int::class.java).single()
                    reasons() shouldBe 1
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reasons() shouldBe 0
                    fun sessionColumns() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'market_bar' and column_name in ('main_low','main_high')")
                        .query(Int::class.java).single()
                    sessionColumns() shouldBe 2
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    sessionColumns() shouldBe 0
                    fun settlements() = schemaJdbc.sql("select to_regclass('digest_trade_close') is not null")
                        .query(Boolean::class.java).single()
                    settlements() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    settlements() shouldBe false
                    fun tradeTerms() = schemaJdbc.sql("select count(*) from information_schema.columns " +
                        "where table_schema = current_schema() and table_name = 'digest_recommendation' and column_name = 'trade_terms'")
                        .query(Int::class.java).single()
                    tradeTerms() shouldBe 1
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    tradeTerms() shouldBe 0
                    recommendations() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    recommendations() shouldBe false
                    digestObservations() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    digestObservations() shouldBe false
                    calendar() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    calendar() shouldBe false
                    headlineReviews() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    headlineReviews() shouldBe false
                    fun calls() = schemaJdbc.sql("select to_regclass('llm_call') is not null")
                        .query(Boolean::class.java).single()
                    calls() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    calls() shouldBe false
                    excerpts() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    excerpts() shouldBe false
                    feeds() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    feeds() shouldBe false
                    reviews() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    reviews() shouldBe false
                    funds() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    funds() shouldBe false
                    bonds() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    bonds() shouldBe false
                    screens() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    screens() shouldBe false
                    fun fundamentals() = schemaJdbc.sql("select to_regclass('fundamentals') is not null")
                        .query(Boolean::class.java).single()
                    fundamentals() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    fundamentals() shouldBe false
                    observations() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    observations() shouldBe false
                    watchTable() shouldBe true
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    watchTable() shouldBe false
                    evidenceColumns() shouldBe 4L
                    liquibase.rollback(1, Contexts(), LabelExpression())
                    evidenceColumns() shouldBe 0L
                    migrationState(schemaJdbc, schema) shouldBe listOf(true, true, true, true)
                    liquibase.rollback(3, Contexts(), LabelExpression())
                    migrationState(schemaJdbc, schema) shouldBe listOf(false, false, false, true)
                    schemaJdbc.sql("""
                        with owner as (insert into account (broker_account_id, kind, name)
                            values ('synthetic', 'REAL', 'Legacy') returning id)
                        insert into operation (account_id, broker_op_id, ts, type, raw_type, state, amount, amount_currency)
                        select id, 'legacy', now(), 'BUY', 'BUY', 'EXECUTED', -1, 'RUB' from owner
                    """.trimIndent()).update() shouldBe 1
                    schemaJdbc.sql("""
                        insert into instrument (uid, figi, ticker, class_code, type, name, lot, currency, updated_at)
                        values ('migration-legacy', 'legacy-figi', 'LEGACY', 'TQBR', 'SHARE', 'Legacy', 1, 'RUB', now())
                    """.trimIndent()).update() shouldBe 1
                    connection.commit()
                    // Stop just before 061. Exercise both rollback boundaries before applying any newer changes.
                    val applied = schemaJdbc.sql("select count(*) from databasechangelog").query(Int::class.java).single()
                    liquibase.update(60 - applied, Contexts(), LabelExpression())
                    verifyTradeCloseMigration(liquibase, schemaJdbc, connection)
                    schemaJdbc.sql("""
                        insert into issue_rating_check (isin, checked_at, observations) values ('RU0000000011', now(), null)
                    """.trimIndent()).update() shouldBe 1
                    connection.commit()
                    liquibase.update(Contexts(), LabelExpression())
                    checkStage() shouldBe 1L
                    schemaJdbc.sql("select check_stage is null from issue_rating_check where isin = 'RU0000000011'")
                        .query(Boolean::class.java).single() shouldBe true
                    quoteColumns() shouldBe 4
                    acceptsReviewCalls() shouldBe 1
                    migrationState(schemaJdbc, schema) shouldBe listOf(true, true, true, true)
                    evidenceColumns() shouldBe 4L
                    calendar() shouldBe true
                    excerpts() shouldBe true
                    feeds() shouldBe true
                    reviews() shouldBe true
                    funds() shouldBe true
                    bonds() shouldBe true
                    screens() shouldBe true
                    fundamentals() shouldBe true
                    observations() shouldBe true
                    schemaJdbc.sql("""
                        select position_uid is null and asset_uid is null and figi is null and instrument_kind is null
                        from operation where broker_op_id = 'legacy'
                    """.trimIndent()).query(Boolean::class.java).single() shouldBe true
                    schemaJdbc.sql("select share_type is null from instrument where uid = 'migration-legacy'")
                        .query(Boolean::class.java).single() shouldBe true
                }
            }
        } finally {
            postgres.createConnection("").use { connection ->
                connection.createStatement().use { it.executeUpdate("drop schema $schema cascade") }
            }
        }
    }

    private fun verifyTradeCloseMigration(liquibase: Liquibase, jdbc: JdbcClient, connection: Connection) {
        val runs = jdbc.sql("""
            insert into digest_run (run_date, kind, role, status, started_at, finished_at, destination, archive)
            select day, 'MANUAL', 'OFFICIAL', 'SENT', now(), now(), repeat('a', 64), '{}'::jsonb
            from (values (date '2026-12-01'), (date '2026-12-02')) days(day)
            returning id
        """.trimIndent()).query { rs, _ -> rs.getLong(1) }.list().sorted()
        jdbc.sql("""
            insert into digest_recommendation (run_id, instrument_uid, code, action, stance, business_view,
                horizon_days, valid_until, evidence, reason, counter_argument, uncertainty, blocks, trade_terms)
            select :id, uid, 'TEST', 'BUY', 'POSITIVE', 'View', 5, date '2026-12-02', '["F1"]'::jsonb,
                'Reason', 'Risk', 'Unknown', '[]'::jsonb, '{}'::jsonb
            from (values ('filled'), ('expired'), ('invalidated')) identities(uid)
        """.trimIndent()).param("id", runs.first()).update() shouldBe 3
        fun close(uid: String, reason: String, quantity: Int?, average: Int?) = jdbc.sql("""
            insert into digest_trade_close (run_id, issued_run_id, instrument_uid, closed_at, quantity, average_rub, reason)
            values (:run, :issued, :uid, now(), :quantity, :average, :reason)
        """.trimIndent()).param("run", runs.last()).param("issued", runs.first()).param("uid", uid)
            .param("quantity", quantity, java.sql.Types.NUMERIC).param("average", average, java.sql.Types.NUMERIC)
            .param("reason", reason).update()
        fun reasons() = jdbc.sql("select reason from digest_trade_close order by reason").query(String::class.java).list()
        fun rejected(reason: String, quantity: Int?, average: Int?) {
            val savepoint = connection.setSavepoint()
            val error = shouldThrow<DataIntegrityViolationException> { close("expired", reason, quantity, average) }
            connection.rollback(savepoint)
            (error.mostSpecificCause as SQLException).sqlState shouldBe "23514"
        }

        close("filled", "EXECUTED", 1, null) shouldBe 1
        rejected("EXPIRED", null, null)
        connection.commit()
        liquibase.update(1, Contexts(), LabelExpression())
        liquibase.rollback(1, Contexts(), LabelExpression())
        reasons() shouldBe listOf("EXECUTED")
        rejected("INVALIDATED", null, null)
        liquibase.update(1, Contexts(), LabelExpression())
        rejected("EXECUTED", 1, 0)
        rejected("EXECUTED", 1, -1)
        rejected("EXECUTED", 0, null)
        rejected("EXECUTED", null, 2)
        rejected("INVALIDATED", 1, null)
        close("expired", "EXPIRED", null, null) shouldBe 1
        close("invalidated", "INVALIDATED", null, null) shouldBe 1
        connection.commit()
        val failure = shouldThrow<CommandExecutionException> { liquibase.rollback(1, Contexts(), LabelExpression()) }
        generateSequence<Throwable>(failure) { it.cause }.filterIsInstance<SQLException>().first().sqlState shouldBe "23514"
        reasons() shouldBe listOf("EXECUTED", "EXPIRED", "INVALIDATED")
        jdbc.sql("select count(*) from databasechangelog where id = '061-trade-close-nullability'")
            .query(Int::class.java).single() shouldBe 1
    }

    private fun migrationState(jdbc: JdbcClient, schema: String): List<Boolean> = jdbc.sql("""
        select to_regclass(:batch) is not null, to_regclass(:check) is not null,
            exists (select 1 from information_schema.columns
                where table_schema = :schema and table_name = 'instrument' and column_name = 'share_type'),
            exists (select 1 from information_schema.columns
                where table_schema = :schema and table_name = 'portfolio_snapshot' and column_name = 'operations_synced')
    """.trimIndent()).param("batch", "$schema.corporate_batch").param("check", "$schema.corporate_check").param("schema", schema)
        .query { rs, _ -> listOf(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4)) }.single()

    private fun batchIds(key: CorporateKey): List<Long> = jdbc.sql("""
        select batch_id from corporate_check where uid = :uid and kind = :kind and batch_id is not null order by id
    """.trimIndent()).param("uid", key.uid.value).param("kind", key.kind.name).query { rs, _ -> rs.getLong(1) }.list()

    private fun batchCount(): Long = jdbc.sql("select count(*) from corporate_batch").query(Long::class.java).single()
}
