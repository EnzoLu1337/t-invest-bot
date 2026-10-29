package ru.enzolu.invest.storage.operation

import java.math.BigDecimal
import java.time.Instant
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface OperationJpaRepository : JpaRepository<OperationEntity, Long> {

    fun findAllByAccountIdAndTsGreaterThanEqualOrderByTs(accountId: Long, from: Instant): List<OperationEntity>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into operation
                (broker_op_id, account_id, parent_broker_op_id, ts, type, raw_type, state, instrument_uid,
                 quantity, price, price_currency, amount, amount_currency)
            values
                (:brokerOpId, :accountId, :parentBrokerOpId, :ts, :type, :rawType, :state, :instrumentUid,
                 :quantity, :price, :priceCurrency, :amount, :amountCurrency)
            on conflict (broker_op_id) do update set
                state = excluded.state,
                quantity = excluded.quantity,
                price = excluded.price,
                price_currency = excluded.price_currency,
                amount = excluded.amount,
                amount_currency = excluded.amount_currency
        """,
    )
    fun upsert(
        brokerOpId: String,
        accountId: Long,
        parentBrokerOpId: String?,
        ts: Instant,
        type: String,
        rawType: String,
        state: String,
        instrumentUid: String?,
        quantity: BigDecimal?,
        price: BigDecimal?,
        priceCurrency: String?,
        amount: BigDecimal,
        amountCurrency: String,
    )
}
