package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.port.MarketBreadthRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class MarketBreadthRepositoryTest @Autowired constructor(private val repository: MarketBreadthRepository) {
    @Test
    fun `stores one breadth observation per date and returns newest`() {
        repository.save(MarketBreadth(LocalDate.parse("2026-10-29"), 10, 8, 2, BigDecimal("100")))
        val latest = MarketBreadth(LocalDate.parse("2026-10-30"), 12, 6, 3, BigDecimal("120"))
        repository.save(latest)
        repository.save(latest.copy(advancers = 13))

        repository.latest() shouldBe latest.copy(advancers = 13)
    }
}
