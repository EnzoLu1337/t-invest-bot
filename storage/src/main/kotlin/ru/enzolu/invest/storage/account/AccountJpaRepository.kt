package ru.enzolu.invest.storage.account

import org.springframework.data.jpa.repository.JpaRepository

interface AccountJpaRepository : JpaRepository<AccountEntity, Long> {
    fun findByBrokerAccountId(brokerAccountId: String): AccountEntity?
    fun findAllByActiveTrueOrderById(): List<AccountEntity>
}
