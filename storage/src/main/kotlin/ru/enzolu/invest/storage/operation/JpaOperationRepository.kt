package ru.enzolu.invest.storage.operation

import java.time.Instant
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.OperationRepository

@Repository
@Transactional
class JpaOperationRepository(private val jpa: OperationJpaRepository) : OperationRepository {

    override fun saveAll(operations: List<Operation>) {
        operations.forEach { op ->
            jpa.upsert(
                brokerOpId = op.brokerOpId,
                accountId = op.accountId,
                parentBrokerOpId = op.parentBrokerOpId,
                ts = op.ts,
                type = op.type.name,
                rawType = op.rawType,
                state = op.state.name,
                instrumentUid = op.instrumentUid?.value,
                positionUid = op.positionUid,
                assetUid = op.assetUid,
                figi = op.figi,
                instrumentKind = op.instrumentKind,
                quantity = op.quantity,
                price = op.price?.amount,
                priceCurrency = op.price?.currency?.code,
                amount = op.amount.amount,
                amountCurrency = op.amount.currency.code,
            )
        }
    }

    @Transactional(readOnly = true)
    override fun findSince(accountId: Long, from: Instant): List<Operation> =
        jpa.findAllByAccountIdAndTsGreaterThanEqualOrderByTsAscIdAsc(accountId, from).map { it.toDomain() }

    @Transactional(readOnly = true)
    override fun latestTs(accountId: Long): Instant? = jpa.latestTs(accountId)

    /** Invalid replacement input may surface as InvalidDataAccessApiUsageException via @Repository translation. */
    override fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>) {
        require(operations.all { it.accountId == accountId && it.ts >= from }) {
            "All replacement operations must belong to account $accountId and have ts >= $from"
        }
        jpa.deleteSince(accountId, from)
        saveAll(operations)
    }
}
