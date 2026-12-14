package ru.enzolu.invest.storage.operation

import java.math.BigDecimal
import java.time.Instant
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface OperationJpaRepository : JpaRepository<OperationEntity, Long> {

    fun findAllByAccountIdAndTsGreaterThanEqualOrderByTsAscIdAsc(accountId: Long, from: Instant): List<OperationEntity>

    @Query("select max(o.ts) from OperationEntity o where o.accountId = :accountId")
    fun latestTs(accountId: Long): Instant?

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from OperationEntity o where o.accountId = :accountId and o.ts >= :from")
    fun deleteSince(accountId: Long, from: Instant): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into operation
                (broker_op_id, account_id, parent_broker_op_id, ts, type, raw_type, state, instrument_uid,
                 position_uid, asset_uid, figi, instrument_kind, quantity, price, price_currency, amount, amount_currency)
            values
                (:brokerOpId, :accountId, :parentBrokerOpId, :ts, :type, :rawType, :state, :instrumentUid,
                 :positionUid, :assetUid, :figi, :instrumentKind, :quantity, :price, :priceCurrency, :amount, :amountCurrency)
            on conflict (account_id, broker_op_id) do update set
                state = excluded.state,
                instrument_uid = excluded.instrument_uid,
                position_uid = excluded.position_uid,
                asset_uid = excluded.asset_uid,
                figi = excluded.figi,
                instrument_kind = excluded.instrument_kind,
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
        positionUid: String?,
        assetUid: String?,
        figi: String?,
        instrumentKind: String?,
        quantity: BigDecimal?,
        price: BigDecimal?,
        priceCurrency: String?,
        amount: BigDecimal,
        amountCurrency: String,
    )
}
