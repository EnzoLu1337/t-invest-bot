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
        Account(null, "2000123456", AccountKind.REAL, name, active, null)

    @Test
    fun `upsert inserts and assigns an id`() {
        val saved = repository.upsert(account())

        saved.id.shouldNotBeNull()
        entityManager.flush()
        entityManager.clear()
        repository.findByBrokerAccountId("2000123456") shouldBe saved
    }

    @Test
    fun `upsert updates an existing account and keeps the cursor`() {
        val saved = repository.upsert(account())
        repository.updateOperationsCursor(saved.id!!, "cursor-1")

        val updated = repository.upsert(account(name = "Основной"))

        updated.id shouldBe saved.id
        updated.name shouldBe "Основной"
        updated.operationsCursor shouldBe "cursor-1"
    }

    @Test
    fun `findAllActive skips inactive accounts`() {
        val active = repository.upsert(account())
        repository.upsert(Account(null, "2000999999", AccountKind.SANDBOX_SHADOW, "Тень", false, null))
        entityManager.flush()
        entityManager.clear()

        repository.findAllActive() shouldContainExactly listOf(active)
    }
}
