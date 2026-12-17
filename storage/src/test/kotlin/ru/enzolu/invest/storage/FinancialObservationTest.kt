package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FinancialObservations
import ru.enzolu.invest.domain.port.FinancialReading
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class FinancialObservationTest @Autowired constructor(private val history: FinancialObservations) {
    @Test
    fun `one immutable sample per issuer per Moscow week and two latest per issuer at cutoff`() {
        val sunday = Instant.parse("2026-12-13T20:59:59Z")
        val first = FinancialObservation(Issuer.YDEX, sunday, LocalDate.parse("2026-09-30"),
            mapOf(Indicator.PROFIT to FinancialReading("-12.500".toBigDecimal(), null),
                Indicator.REVENUE to FinancialReading("1200.10".toBigDecimal(), "1100".toBigDecimal())))
        val second = first.copy(checkedAt = sunday.plusSeconds(1))
        val third = first.copy(checkedAt = sunday.plusSeconds(604801))
        val other = first.copy(issuer = Issuer.MGNT, period = LocalDate.parse("2025-12-31"))
        listOf(first, second, third, other).forEach { history.append(it) shouldBe true }
        history.append(second.copy(checkedAt = sunday.plusSeconds(20))) shouldBe false
        history.recent(second.checkedAt) shouldBe mapOf(Issuer.YDEX to listOf(second, first), Issuer.MGNT to listOf(other))
        history.recent(third.checkedAt).getValue(Issuer.YDEX) shouldBe listOf(third, second)
    }
}
