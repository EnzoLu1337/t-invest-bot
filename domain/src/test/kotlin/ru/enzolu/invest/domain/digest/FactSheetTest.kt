package ru.enzolu.invest.domain.digest

import io.kotest.assertions.throwables.shouldThrow
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode

class FactSheetTest {
    @Test
    fun `decimal values require currency only for money and exchange rate units`() {
        shouldThrow<IllegalArgumentException> { FactValue.Decimal(BigDecimal.ONE, FactUnit.MONEY) }
        shouldThrow<IllegalArgumentException> { FactValue.Decimal(BigDecimal.ONE, FactUnit.POINTS, CurrencyCode.RUB) }
        shouldThrow<IllegalArgumentException> { FactValue.Decimal(BigDecimal.ONE, FactUnit.DATE) }

        FactValue.Decimal(BigDecimal.ONE, FactUnit.RUB_PER_UNIT, CurrencyCode.USD)
    }

    @Test
    fun `calculated facts require a formula and at least one input`() {
        shouldThrow<IllegalArgumentException> {
            Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal.ONE, FactUnit.PIECES), FactSource.CALC, LocalDate.EPOCH)
        }
        shouldThrow<IllegalArgumentException> {
            Fact(
                "F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal.ONE, FactUnit.PIECES), FactSource.CALC,
                LocalDate.EPOCH, formula = "sum", inputs = emptyList(),
            )
        }
    }

    @Test
    fun `facts reject blank input identifiers`() {
        shouldThrow<IllegalArgumentException> {
            Fact(
                "F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal.ONE, FactUnit.PIECES), FactSource.TINVEST,
                LocalDate.EPOCH, inputs = listOf(" "),
            )
        }
    }

    @Test
    fun `fact sheet rejects unresolved references`() {
        val fact = Fact(
            "F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal.ONE, FactUnit.PIECES), FactSource.CALC,
            LocalDate.EPOCH, formula = "sum", inputs = listOf("F2"),
        )

        shouldThrow<IllegalArgumentException> {
            FactSheet(
                LocalDate.EPOCH,
                Instant.EPOCH,
                emptyList(),
                emptyList(),
                listOf(fact),
                emptySet(),
                emptyList(),
                null,
                false,
            )
        }
    }
}
