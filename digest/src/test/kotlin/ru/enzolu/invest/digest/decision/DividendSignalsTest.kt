package ru.enzolu.invest.digest.decision

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.*
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class DividendSignalsTest {
    private val key = CorporateKey(InstrumentUid("share"), CorporateKind.DIVIDEND)
    private val now = Instant.parse("2026-12-08T16:00:00Z")
    private val window = EventWindow.of(LocalDate.parse("2026-12-08"), CorporateKind.DIVIDEND)
    private val dividend = DividendRow(Instant.parse("2026-12-20T00:00:00Z"), Money.of("5", CurrencyCode.RUB))
    private fun check(at: Instant, vararg rows: DividendRow) = CorporateCheck(key, window, at, at, rows.toList())

    @Test
    fun `only explicit cancellation of previously observed terms counts and never a missing record`() {
        val before = check(now.minusSeconds(86400), dividend)
        val cancelled = dividend.copy(type = "Cancelled")
        fun signals(vararg checks: CorporateCheck) = dividendSignals(key, checks.toList(), now)
        signals(before, check(now)) shouldBe emptyList()
        signals(before, check(now, dividend, cancelled)) shouldBe emptyList()
        signals(before, check(now, cancelled).copy(key = key.copy(uid = InstrumentUid("other")))) shouldBe emptyList()
        signals(before, check(now.plusSeconds(1), cancelled)) shouldBe emptyList()
        signals(check(now.minusSeconds(60)), check(now, cancelled)) shouldBe emptyList()
        signals(before, check(now, cancelled)).single().key shouldBe "CANCELLED"
        signals(before, check(now, cancelled)).single().at shouldBe now
    }

    @Test
    fun `increase and cut compare positive regular RUB amounts for the same record date`() {
        val before = check(now.minusSeconds(86400), dividend)
        fun signals(row: DividendRow) = dividendSignals(key, listOf(before, check(now, row)), now)
        signals(dividend.copy(amount = Money.of("4", CurrencyCode.RUB))).single().key shouldBe "CUT"
        signals(dividend.copy(amount = Money.of("6", CurrencyCode.RUB))).single().key shouldBe "RAISED"
        signals(dividend.copy(amount = Money.of("4", CurrencyCode.USD))) shouldBe emptyList()
        signals(dividend.copy(amount = null)) shouldBe emptyList()
        signals(dividend.copy(type = "Special", amount = Money.of("4", CurrencyCode.RUB))) shouldBe emptyList()
    }
}
