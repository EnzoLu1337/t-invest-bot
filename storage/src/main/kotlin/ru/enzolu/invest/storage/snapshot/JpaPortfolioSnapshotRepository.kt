package ru.enzolu.invest.storage.snapshot

import java.time.LocalDate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

@Repository
@Transactional
class JpaPortfolioSnapshotRepository(private val jpa: PortfolioSnapshotJpaRepository) : PortfolioSnapshotRepository {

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
