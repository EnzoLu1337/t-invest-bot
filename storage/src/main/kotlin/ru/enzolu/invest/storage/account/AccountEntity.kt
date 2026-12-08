package ru.enzolu.invest.storage.account

import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@Entity
@Table(name = "account")
class AccountEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    @Column(name = "broker_account_id", nullable = false, unique = true)
    var brokerAccountId: String,
    @Column(nullable = false)
    var kind: String,
    @Column(nullable = false)
    var name: String,
    @Column(nullable = false)
    var active: Boolean,
    @Column(name = "broker_type", nullable = false)
    var brokerType: String,
) {
    fun toDomain() = Account(id, brokerAccountId, AccountKind.valueOf(kind), name, active, BrokerAccountType.valueOf(brokerType))

    companion object {
        fun from(account: Account) = AccountEntity(
            id = account.id,
            brokerAccountId = account.brokerAccountId,
            kind = account.kind.name,
            name = account.name,
            active = account.active,
            brokerType = account.brokerType.name,
        )
    }
}
