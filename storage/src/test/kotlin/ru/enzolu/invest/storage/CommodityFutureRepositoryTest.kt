package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.port.CommodityFutureRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class CommodityFutureRepositoryTest @Autowired constructor(private val repository: CommodityFutureRepository) {
    @Test
    fun `keeps newest observation per commodity and replaces same trading date`() {
        val day = LocalDate.parse("2026-10-30")
        val brent = CommodityFuture(CommodityFutureKind.BRENT, "BRF7", LocalDate.parse("2027-01-04"), day,
            BigDecimal("90.9"), BigDecimal("90.6"))
        val gold = CommodityFuture(CommodityFutureKind.GOLD, "GDH7", LocalDate.parse("2027-03-19"), day,
            BigDecimal("3750.1"), BigDecimal("3741.3"))
        repository.saveAll(listOf(brent, gold))
        repository.saveAll(listOf(brent.copy(close = BigDecimal("91"))))

        repository.latest() shouldContainExactly listOf(brent.copy(close = BigDecimal("91")), gold)
    }

    @Test
    fun `finds bounded history for one commodity`() {
        val day = LocalDate.parse("2026-10-30")
        val rows = listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", LocalDate.parse("2027-01-04"), day.minusDays(1),
                BigDecimal("90.9"), null),
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", LocalDate.parse("2027-01-04"), day,
                BigDecimal("91.9"), null),
            CommodityFuture(CommodityFutureKind.GOLD, "GDH7", LocalDate.parse("2027-03-19"), day,
                BigDecimal("3750.1"), null),
        )
        repository.saveAll(rows)

        repository.findRange(CommodityFutureKind.BRENT, day.minusDays(1), day) shouldContainExactly rows.take(2)
    }
}
