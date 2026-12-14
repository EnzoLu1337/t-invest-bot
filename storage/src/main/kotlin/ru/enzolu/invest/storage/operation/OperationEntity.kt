package ru.enzolu.invest.storage.operation

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.normalizeQuantity

@Entity
@Table(name = "operation")
class OperationEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "broker_op_id", nullable = false) var brokerOpId: String,
    @Column(name = "account_id", nullable = false) var accountId: Long,
    @Column(name = "parent_broker_op_id") var parentBrokerOpId: String?,
    @Column(nullable = false) var ts: Instant,
    @Column(nullable = false) var type: String,
    @Column(name = "raw_type", nullable = false) var rawType: String,
    @Column(nullable = false) var state: String,
    @Column(name = "instrument_uid") var instrumentUid: String?,
    @Column(name = "position_uid") var positionUid: String?,
    @Column(name = "asset_uid") var assetUid: String?,
    @Column var figi: String?,
    @Column(name = "instrument_kind") var instrumentKind: String?,
    @Column(precision = 24, scale = 9) var quantity: BigDecimal?,
    @Column(precision = 24, scale = 9) var price: BigDecimal?,
    @Column(name = "price_currency") var priceCurrency: String?,
    @Column(nullable = false, precision = 24, scale = 9) var amount: BigDecimal,
    @Column(name = "amount_currency", nullable = false) var amountCurrency: String,
) {
    fun toDomain() = Operation(
        brokerOpId = brokerOpId,
        accountId = accountId,
        parentBrokerOpId = parentBrokerOpId,
        ts = ts,
        type = OperationType.valueOf(type),
        rawType = rawType,
        state = OperationState.valueOf(state),
        instrumentUid = instrumentUid?.let(::InstrumentUid),
        positionUid = positionUid,
        assetUid = assetUid,
        figi = figi,
        instrumentKind = instrumentKind,
        quantity = quantity?.normalizeQuantity(),
        price = price?.let { Money(it, CurrencyCode(priceCurrency!!)) },
        amount = Money(amount, CurrencyCode(amountCurrency)),
    )
}
