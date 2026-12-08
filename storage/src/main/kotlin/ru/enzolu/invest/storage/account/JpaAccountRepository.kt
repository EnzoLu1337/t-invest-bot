package ru.enzolu.invest.storage.account

import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.portfolio.Account

@Repository
@Transactional
class JpaAccountRepository(private val jpa: AccountJpaRepository) : AccountRepository {

    override fun upsert(account: Account): Account {
        val entity = jpa.findByBrokerAccountId(account.brokerAccountId)
            ?.apply {
                kind = account.kind.name
                name = account.name
                active = account.active
                brokerType = account.brokerType.name
            }
            ?: AccountEntity.from(account)
        return jpa.save(entity).toDomain()
    }

    @Transactional(readOnly = true)
    override fun findByBrokerAccountId(brokerAccountId: String): Account? =
        jpa.findByBrokerAccountId(brokerAccountId)?.toDomain()

    @Transactional(readOnly = true)
    override fun findAllActive(): List<Account> = jpa.findAllByActiveTrueOrderById().map { it.toDomain() }

}
