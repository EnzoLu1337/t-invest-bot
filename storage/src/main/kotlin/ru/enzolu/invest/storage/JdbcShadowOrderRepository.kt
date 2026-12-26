package ru.enzolu.invest.storage

import java.sql.Types
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide

@Repository
@Transactional
class JdbcShadowOrderRepository(private val jdbc: JdbcClient) : ShadowOrderRepository {
    override fun insertPlanned(order: ShadowOrder): Boolean = jdbc.sql("""
        insert into shadow_order (
            idempotency_key, recommendation_run_id, issued_date, account_id, instrument_uid, side,
            requested_lots, quantity_units, limit_price, reference_price, created_at, status, bond,
            submitted_limit, submitted_price_type
        ) values (:key, :run, :date, :account, :uid, :side, :lots, :units, :limit, :reference, :created, 'PLANNED', :bond,
            :submitted, :priceType)
        on conflict (idempotency_key) do nothing
    """.trimIndent())
        .param("key", order.idempotencyKey).param("run", order.recommendationRunId)
        .param("date", order.issuedDate).param("account", order.accountId).param("uid", order.instrumentUid.value)
        .param("side", order.side.name).param("lots", order.requestedLots).param("units", order.quantityUnits)
        .param("limit", order.limitPrice).param("reference", order.referencePrice)
        .param("bond", order.bond)
        .param("submitted", order.submittedLimit, Types.NUMERIC)
        .param("priceType", order.submittedPriceType?.name, Types.VARCHAR)
        .param("created", OffsetDateTime.ofInstant(order.createdAt, ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
        .update() == 1

    override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus): Boolean =
        jdbc.sql("""
            update shadow_order set status = :status, broker_order_id = :broker, executed_lots = :executed,
                executed_price = :price, received_at = :received, executed_currency = :currency
            where idempotency_key = :key and requested_lots = :requested and status = 'PLANNED'
        """.trimIndent())
            .param("status", status.name).param("broker", receipt.orderId, Types.VARCHAR)
            .param("executed", receipt.executedLots).param("price", receipt.executedPrice, Types.NUMERIC)
            .param("currency", receipt.executedCurrency, Types.VARCHAR)
            .param("received", OffsetDateTime.ofInstant(receipt.receivedAt, ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("key", idempotencyKey)
            .param("requested", receipt.requestedLots).update() == 1

    @Transactional(readOnly = true)
    override fun find(from: LocalDate, through: LocalDate): List<ShadowOrder> = jdbc.sql("""
        select o.*, (o.bond or coalesce(o.submitted_price_type = 'POINT', false)
            or coalesce(d.trade_terms ->> 'bond' = 'true', false)) as effective_bond
        from shadow_order o
        left join digest_recommendation d on d.run_id = o.recommendation_run_id and d.instrument_uid = o.instrument_uid
        where o.issued_date between :from and :through
        order by o.issued_date, o.id
    """.trimIndent()).param("from", from).param("through", through).query { rs, _ ->
        ShadowOrder(
            idempotencyKey = rs.getString("idempotency_key"),
            recommendationRunId = rs.getLong("recommendation_run_id"),
            issuedDate = rs.getObject("issued_date", LocalDate::class.java),
            accountId = rs.getLong("account_id"),
            instrumentUid = InstrumentUid(rs.getString("instrument_uid")),
            side = TradeSide.valueOf(rs.getString("side")),
            requestedLots = rs.getLong("requested_lots"),
            quantityUnits = rs.getBigDecimal("quantity_units"),
            limitPrice = rs.getBigDecimal("limit_price"),
            referencePrice = rs.getBigDecimal("reference_price"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            status = ShadowOrderStatus.valueOf(rs.getString("status")),
            brokerOrderId = rs.getString("broker_order_id"),
            executedLots = rs.getLong("executed_lots"),
            executedPrice = rs.getBigDecimal("executed_price"),
            receivedAt = rs.getTimestamp("received_at")?.toInstant(),
            bond = rs.getBoolean("effective_bond"),
            submittedLimit = rs.getBigDecimal("submitted_limit"),
            submittedPriceType = rs.getString("submitted_price_type")?.let(SandboxPriceType::valueOf),
            executedCurrency = rs.getString("executed_currency"),
        )
    }.list()
}
