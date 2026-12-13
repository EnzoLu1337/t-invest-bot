package ru.enzolu.invest.storage.snapshot

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface PortfolioSnapshotJpaRepository : JpaRepository<PortfolioSnapshotEntity, Long> {

    fun findTopByAccountIdOrderByTradingDateDesc(accountId: Long): PortfolioSnapshotEntity?

    fun findAllByAccountIdAndTradingDateBetweenOrderByTradingDate(
        accountId: Long,
        from: LocalDate,
        to: LocalDate,
    ): List<PortfolioSnapshotEntity>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into portfolio_snapshot
                (account_id, trading_date, taken_at, total_value, total_value_currency, cash, cash_currency, positions,
                 total_value_observed, cash_observed, operations_synced)
            values
                (:accountId, :tradingDate, :takenAt, :totalValue, :totalValueCurrency, :cash, :cashCurrency, cast(:positions as jsonb),
                 :totalValueObserved, :cashObserved, :operationsSynced)
            on conflict (account_id, trading_date) do update set
                taken_at = excluded.taken_at,
                total_value = excluded.total_value,
                total_value_currency = excluded.total_value_currency,
                cash = excluded.cash,
                cash_currency = excluded.cash_currency,
                positions = excluded.positions,
                total_value_observed = excluded.total_value_observed,
                cash_observed = excluded.cash_observed,
                operations_synced = excluded.operations_synced
        """,
    )
    fun upsert(
        accountId: Long,
        tradingDate: LocalDate,
        takenAt: Instant,
        totalValue: BigDecimal,
        totalValueCurrency: String,
        cash: BigDecimal,
        cashCurrency: String,
        positions: String,
        totalValueObserved: Boolean,
        cashObserved: Boolean,
        operationsSynced: Boolean,
    )
}
