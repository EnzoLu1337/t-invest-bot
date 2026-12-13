package ru.enzolu.invest.storage.snapshot

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.storage.json.PositionJson
import ru.enzolu.invest.storage.json.storageJson
import ru.enzolu.invest.storage.json.toDomain
import ru.enzolu.invest.storage.json.toJson

@Entity
@Table(name = "portfolio_snapshot")
class PortfolioSnapshotEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "account_id", nullable = false) var accountId: Long,
    @Column(name = "trading_date", nullable = false) var tradingDate: LocalDate,
    @Column(name = "taken_at", nullable = false) var takenAt: Instant,
    @Column(name = "total_value", nullable = false, precision = 24, scale = 9) var totalValue: BigDecimal,
    @Column(name = "total_value_currency", nullable = false) var totalValueCurrency: String,
    @Column(nullable = false, precision = 24, scale = 9) var cash: BigDecimal,
    @Column(name = "cash_currency", nullable = false) var cashCurrency: String,
    @Column(name = "total_value_observed", nullable = false) var totalValueObserved: Boolean,
    @Column(name = "cash_observed", nullable = false) var cashObserved: Boolean,
    @Column(name = "operations_synced", nullable = false) var operationsSynced: Boolean,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    var positions: String,
) {
    fun toDomain() = PortfolioSnapshot(
        accountId = accountId,
        tradingDate = tradingDate,
        takenAt = takenAt,
        totalValue = Money(totalValue, CurrencyCode(totalValueCurrency)),
        cash = Money(cash, CurrencyCode(cashCurrency)),
        positions = storageJson.decodeFromString(positionsSerializer, positions).map { it.toDomain() },
        totalValueObserved = totalValueObserved,
        cashObserved = cashObserved,
        operationsSynced = operationsSynced,
    )

    companion object {
        private val positionsSerializer = ListSerializer(PositionJson.serializer())

        fun encodePositions(snapshot: PortfolioSnapshot): String =
            storageJson.encodeToString(positionsSerializer, snapshot.positions.map { it.toJson() })
    }
}
