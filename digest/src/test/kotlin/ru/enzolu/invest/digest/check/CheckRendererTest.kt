package ru.enzolu.invest.digest.check

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class CheckRendererTest {
    @Test
    fun `rejected reason is escaped and shown as complete reply`() {
        CheckRenderer().render(CheckResult.Rejected("рейтинг неизвестен <SBER>")) shouldBe
            "<b>Проверка плана</b>\n⚠️ рейтинг неизвестен &lt;SBER&gt;"
    }

    @Test
    fun `blocked corporate bond check renders complete reply and source`() {
        val result = doneWithOutcome(
            ticker = "RU000A10F397",
            policyStatus = PolicyStatus.DRAFT,
            side = TradeSide.BUY,
            lots = 1,
            status = TradeStatus.BLOCKED,
            note = HardRuleBlock(HardRule.RATING_UNKNOWN),
        )

        CheckRenderer().render(result) shouldBe nb("""
            <b>Проверка плана</b> · черновик
            Покупка RU000A10F397 · 1 лот
            Цена: 10,0000 % от номинала · указана владельцем
            Сейчас: 10_000,00 ₽ · деньги 10_000,00 ₽
            После плана: 10_000,00 ₽ · деньги 10_000,00 ₽
            Итог: заблокировано
            ⚠️ рейтинг неизвестен
        """.trimIndent())
    }

    @Test
    fun `last price time renders in Moscow time and escaped ticker stays safe`() {
        val result = doneWithOutcome(
            ticker = "BOND&<1>",
            policyStatus = PolicyStatus.APPROVED,
            side = TradeSide.BUY,
            lots = 2,
            status = TradeStatus.BLOCKED,
            note = HardRuleBlock(HardRule.RATING_UNKNOWN),
            priceTime = Instant.parse("2026-11-09T10:15:00Z"),
        )

        CheckRenderer().render(result) shouldBe nb("""
            <b>Проверка плана</b> · утверждена
            Покупка BOND&amp;&lt;1&gt; · 2 лота
            Цена: 10,0000 % от номинала · на 09.11.2026 13:15 МСК
            Сейчас: 10_000,00 ₽ · деньги 10_000,00 ₽
            После плана: 10_000,00 ₽ · деньги 10_000,00 ₽
            Итог: заблокировано
            ⚠️ рейтинг неизвестен
        """.trimIndent())
    }
}

private fun nb(text: String) = text.replace('_', ' ')

private fun doneWithOutcome(
    ticker: String, policyStatus: PolicyStatus, side: TradeSide, lots: Int,
    status: TradeStatus, note: ProFormaNote, priceTime: Instant? = null,
): CheckResult.Done {
    val now = Instant.parse("2026-11-09T10:15:00Z")
    val uid = InstrumentUid("uid-$ticker")
    val instrument = Instrument(
        uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = "TQOB", isin = null,
        type = InstrumentType.BOND, name = ticker, sector = null, lot = 1, currency = CurrencyCode.RUB,
        nominal = Money.of("1000", CurrencyCode.RUB), flags = emptySet(), emitterId = null, updatedAt = now,
    )
    val before = PortfolioState(emptyList(), BigDecimal("10000"))
    val trade = ProposedTrade(uid, side, lots, instrument.lot, BigDecimal("100"), priority = 1)
    val outcome = TradeOutcome(trade, status, if (status == TradeStatus.BLOCKED) 0 else lots, BigDecimal.ZERO, listOf(note))
    val result = ProFormaResult(listOf(outcome), before, Ratio(BigDecimal.ONE), trancheShare = null)
    val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", active = true)
    return CheckResult.Done(account, instrument, BigDecimal("10"), priceTime, result, policyStatus, before)
}
