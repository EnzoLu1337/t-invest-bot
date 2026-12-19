package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.ConsensusForecast
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.Ttm

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class FundamentalsHistoryTest @Autowired constructor(private val history: FundamentalsHistory) {
    @Test
    fun `immutable Moscow weeks by instrument retain identity currency and nulls at cutoff`() {
        val sunday = Instant.parse("2026-12-13T20:59:59Z")
        val consensus = ConsensusForecast(InstrumentUid("listing"), sunday.minusSeconds(60), LocalDate.of(2027, 6, 30),
            CurrencyCode.RUB, "125.5".toBigDecimal(), "100".toBigDecimal(), "150".toBigDecimal(), 3, 2, 1, 1)
        val first = FundamentalSample(InstrumentUid("listing"), sunday, AssetFigures("asset",
            mapOf(Ttm.FCF to Money.of("-1234.987654321", CurrencyCode.USD)), null, "6.25".toBigDecimal(), consensus))
        val second = first.copy(checkedAt = sunday.plusSeconds(1), figures = first.figures.copy(pe = "4.25".toBigDecimal()))
        val third = first.copy(checkedAt = sunday.plusSeconds(604801))
        val other = first.copy(uid = InstrumentUid("other"))
        listOf(first, second, third, other).forEach { history.append(it) shouldBe true }
        history.append(second.copy(checkedAt = sunday.plusSeconds(20))) shouldBe false
        history.recent(setOf(first.uid), second.checkedAt) shouldBe mapOf(first.uid to listOf(second, first))
        history.recent(setOf(first.uid), second.checkedAt).getValue(first.uid).last().figures.dividendYield shouldBe
            "6.25".toBigDecimal()
        history.recent(setOf(first.uid), second.checkedAt).getValue(first.uid).last().figures.consensus shouldBe consensus
        history.recent(setOf(first.uid, other.uid), third.checkedAt) shouldBe
            mapOf(first.uid to listOf(third, second), other.uid to listOf(other))
        history.recent(emptySet(), third.checkedAt).size shouldBe 0
    }
}
