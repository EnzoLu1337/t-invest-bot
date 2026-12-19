package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.port.MarketBarRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class MarketBarRepositoryTest @Autowired constructor(private val repository: MarketBarRepository) {

    private fun date(text: String) = LocalDate.parse(text)

    private fun sber(date: String, close: String) =
        DailyBar("SBER", "TQBR", date(date), BigDecimal(close), QuoteUnit.CURRENCY, BigDecimal("4416114588.63"))

    @Test
    fun `main extrema round trip with their exact close and are removed by a close correction`() {
        val bar = sber("2026-10-30", "296.4")
        val verified = bar.copy(main = ru.enzolu.invest.domain.market.SessionPrices(
            BigDecimal("294.2"), BigDecimal("298.2"), bar.close))
        fun read() = repository.findRange("SBER", "TQBR", bar.date, bar.date).single()
        repository.saveAll(listOf(verified))
        read() shouldBe verified
        repository.saveAll(listOf(bar))
        read() shouldBe verified
        val changed = bar.copy(close = BigDecimal("297.1"))
        repository.saveAll(listOf(changed))
        read() shouldBe changed
    }

    private val ofz = DailyBar(
        "SU26233RMFS5", "TQOB", date("2026-10-30"), BigDecimal("56.66"), QuoteUnit.PERCENT_OF_NOMINAL,
        BigDecimal("390900837.49"), accruedInterest = BigDecimal("15.54"), yieldPercent = BigDecimal("15.81"), durationDays = 2188,
    )

    private val imoex = DailyBar("IMOEX", "SNDX", date("2026-10-30"), BigDecimal("2509.26"), QuoteUnit.POINTS, null)

    @Test
    fun `saves bars and reads a range oldest first`() {
        repository.saveAll(listOf(sber("2026-10-30", "296.4"), sber("2026-10-28", "298.6"), sber("2026-10-29", "294.45"), ofz, imoex))

        repository.findRange("SBER", "TQBR", date("2026-10-29"), date("2026-10-30")) shouldContainExactly
            listOf(sber("2026-10-29", "294.45"), sber("2026-10-30", "296.4"))
        repository.findRange("SU26233RMFS5", "TQOB", date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(ofz)
        repository.findRange("IMOEX", "SNDX", date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(imoex)
    }

    @Test
    fun `saving a bar again replaces it`() {
        repository.saveAll(listOf(sber("2026-10-30", "296.25")))
        repository.saveAll(listOf(sber("2026-10-30", "296.4")))

        repository.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")) shouldContainExactly
            listOf(sber("2026-10-30", "296.4"))
    }

    @Test
    fun `latest date per series`() {
        repository.saveAll(listOf(sber("2026-10-28", "298.6"), sber("2026-10-30", "296.4"), ofz))

        repository.latestDate("SBER", "TQBR") shouldBe date("2026-10-30")
        repository.latestDate("SBER", "SMAL") shouldBe null
    }
}
