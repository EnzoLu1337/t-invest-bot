package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class AccountRepositoryTest @Autowired constructor(
    private val repository: AccountRepository,
    private val entityManager: EntityManager,
) {

    private fun account(name: String = "Брокерский счёт", active: Boolean = true) =
        Account(null, "2000123456", AccountKind.REAL, name, active)

    @Test
    fun `upsert inserts and assigns an id`() {
        val saved = repository.upsert(account())

        saved.id.shouldNotBeNull()
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId("2000123456") shouldBe saved
    }

    @Test
    fun `upsert updates name and active flag of an existing account`() {
        val saved = repository.upsert(account())

        repository.upsert(account(name = "Основной", active = false))
        entityManager.flush()
        entityManager.clear()

        repository.findByBrokerAccountId("2000123456") shouldBe saved.copy(name = "Основной", active = false)
    }

    @Test
    fun `findAllActive skips inactive accounts`() {
        val active = repository.upsert(account())
        repository.upsert(Account(null, "2000999999", AccountKind.SANDBOX_SHADOW, "Тень", false))
        entityManager.flush()
        entityManager.clear()

        repository.findAllActive() shouldContainExactly listOf(active)
    }

    @Test
    fun `broker type round-trips and updates`() {
        val original = repository.upsert(account().copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA))
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId(original.brokerAccountId) shouldBe original

        repository.upsert(original.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS))
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId(original.brokerAccountId)!!.brokerType shouldBe
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS
    }
}
