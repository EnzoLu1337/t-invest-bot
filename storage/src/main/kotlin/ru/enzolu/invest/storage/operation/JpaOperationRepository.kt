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
        jpa.findAllByAccountIdAndTsGreaterThanEqualOrderByTs(accountId, from).map { it.toDomain() }
}
