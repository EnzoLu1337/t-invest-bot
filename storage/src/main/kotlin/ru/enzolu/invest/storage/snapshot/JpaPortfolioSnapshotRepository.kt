package ru.enzolu.invest.storage.snapshot

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.springframework.jdbc.core.simple.JdbcClient
import ru.enzolu.invest.domain.port.SnapshotFlags
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** Liquibase 5.0.4 Scope uses epoch millis modulo 10^10 (~116 days). The zone-less execution
 * time identifies the cycle, not the instant. Reject IDs outside a day of that wall clock. */
internal fun deploymentStart(executed: LocalDateTime, id: String?): Instant? {
    if (id == null || id.length != 10 || !id.all { it in '0'..'9' }) return null
    val wall = executed.toInstant(ZoneOffset.UTC).toEpochMilli()
    val cycle = 10_000_000_000L
    val offset = Math.floorMod(id.toLong() - wall + cycle / 2, cycle) - cycle / 2
    return if (offset in -86_400_000L..86_400_000L) Instant.ofEpochMilli(wall + offset) else null
}

@Repository
@Transactional
class JpaPortfolioSnapshotRepository(
    private val jpa: PortfolioSnapshotJpaRepository,
    private val jdbc: JdbcClient,
) : PortfolioSnapshotRepository {

    @Transactional(readOnly = true)
    override fun snapshotFlags(): SnapshotFlags {
        val presence = "019-portfolio-snapshot-presence"
        val operations = "022-snapshot-operations-synced"
        val rows = jdbc.sql("""
            select id, dateexecuted, deployment_id from databasechangelog
            where author = 'invest' and exectype = 'EXECUTED' and id in (:presence, :operations)
        """.trimIndent()).param("presence", presence).param("operations", operations).query { rs, _ ->
            rs.getString("id") to deploymentStart(rs.getObject("dateexecuted", LocalDateTime::class.java), rs.getString("deployment_id"))
        }.list().groupBy({ it.first }, { it.second })
        fun cutoff(id: String) = rows[id]?.singleOrNull() ?: Instant.MIN
        return SnapshotFlags(cutoff(presence), cutoff(operations))
    }

    override fun save(snapshot: PortfolioSnapshot) {
        jpa.upsert(
            accountId = snapshot.accountId,
            tradingDate = snapshot.tradingDate,
            takenAt = snapshot.takenAt,
            totalValue = snapshot.totalValue.amount,
            totalValueCurrency = snapshot.totalValue.currency.code,
            cash = snapshot.cash.amount,
            cashCurrency = snapshot.cash.currency.code,
            positions = PortfolioSnapshotEntity.encodePositions(snapshot),
            totalValueObserved = snapshot.totalValueObserved,
            cashObserved = snapshot.cashObserved,
            operationsSynced = snapshot.operationsSynced,
        )
    }

    @Transactional(readOnly = true)
    override fun findLatest(accountId: Long): PortfolioSnapshot? =
        jpa.findTopByAccountIdOrderByTradingDateDesc(accountId)?.toDomain()

    @Transactional(readOnly = true)
    override fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot> =
        jpa.findAllByAccountIdAndTradingDateBetweenOrderByTradingDate(accountId, from, to).map { it.toDomain() }
}
