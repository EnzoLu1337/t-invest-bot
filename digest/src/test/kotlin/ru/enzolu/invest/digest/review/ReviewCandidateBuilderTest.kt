package ru.enzolu.invest.digest.review

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRequest

class ReviewCandidateBuilderTest {
    private val date = LocalDate.parse("2026-12-23")
    private val now = Instant.parse("2026-12-23T16:00:00Z")

    @Test
    fun `builds held candidates with account and instrument scoped evidence`() {
        val fact = fact("F1", "A1", "I1")
        val sheet = FactSheet(
            date, now,
            listOf(DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"),
                listOf(DigestHolding("I1", "Held", listOf("F1"))), emptySet())),
            listOf(DigestInstrument("I1", "SBER", "Sberbank")), listOf(fact), emptySet(), emptyList(),
            PolicyStatus.DRAFT, true,
        )
        val result = ReviewCandidateBuilder().build(ReviewRequest(now), DigestInput(sheet, null, emptyMap()))
        result.single().code shouldBe "SBER"
        result.single().held shouldBe true
        result.single().evidence.single().accountRef shouldBe "A1"
        result.single().coverage shouldBe ReviewCoverage.VERIFIED
    }

    @Test
    fun `does not leak another account and marks withheld evidence unavailable`() {
        val first = fact("F1", "A1", "I1")
        val second = fact("F2", "A2", "I2")
        val sheet = FactSheet(
            date, now,
            listOf(
                DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"),
                    listOf(DigestHolding("I1", "One", listOf("F1"))), emptySet()),
                DigestAccount("A2", BrokerAccountType.BROKERAGE, date, now, listOf("F2"),
                    listOf(DigestHolding("I2", "Two", listOf("F2"))), emptySet()),
            ),
            listOf(DigestInstrument("I1", "ONE", "One"), DigestInstrument("I2", "Two", "Two")),
            listOf(first, second), emptySet(), emptyList(), PolicyStatus.DRAFT, true,
        )
        val input = DigestInput(sheet, null, emptyMap(),
            research = ru.enzolu.invest.digest.facts.DigestResearch())
        val result = ReviewCandidateBuilder().build(ReviewRequest(now, accountRefs = setOf("A1")), input)
        result.map { it.code } shouldContainExactly listOf("ONE")
    }

    private fun fact(id: String, account: String, instrument: String) = Fact(
        id, FactMetric.MARKET_VALUE,
        FactValue.Decimal(BigDecimal("100"), FactUnit.MONEY, ru.enzolu.invest.domain.money.CurrencyCode.RUB),
        FactSource.TINVEST, date, accountRef = account, instrumentRef = instrument,
    )
}
