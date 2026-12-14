package ru.enzolu.invest.digest.render

import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioRendererTest {

    private val renderer = PortfolioRenderer()
    private val sber = InstrumentUid("sber-uid")
    private val ofz = InstrumentUid("bond-uid")

    private fun nb(text: String) = text.replace('_', ' ')

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun instrument(uid: InstrumentUid, ticker: String, name: String, type: InstrumentType) = Instrument(
        uid = uid, figi = "FIGI-$uid", ticker = ticker, classCode = "TQBR", isin = null, type = type, name = name,
        sector = null, lot = 1, currency = CurrencyCode.RUB, nominal = if (type == InstrumentType.BOND) rub("1000") else null,
        flags = emptySet(), emitterId = null, updatedAt = Instant.parse("2026-10-29T10:00:00Z"),
    )

    private val instruments = mapOf(
        sber to instrument(sber, "SBER", "Сбербанк", InstrumentType.SHARE),
        ofz to instrument(ofz, "SU26244RMFS2", "ОФЗ 26244", InstrumentType.BOND),
    )

    private val bondPosition = Position(ofz, BigDecimal("10"), rub("9800"), rub("980"), null, rub("123.4"), null)
    private val sharePosition = Position(sber, BigDecimal("100"), rub("30050"), rub("300.5"), null, null, null)

    private fun sync(total: String, positions: List<Position>, known: Map<InstrumentUid, Instrument> = instruments): AccountSync {
        val snapshot = PortfolioSnapshot(
            accountId = 1, tradingDate = LocalDate.parse("2026-10-29"), takenAt = Instant.parse("2026-10-29T16:05:00Z"),
            totalValue = rub(total), cash = rub("10000"), positions = positions,
        )
        return AccountSync(
            account = Account(1, "2000123456", AccountKind.REAL, "Брокерский <счёт>", true),
            snapshot = snapshot,
            consistency = PortfolioConsistency.check(snapshot, known),
            instruments = known,
            savedOperations = 0,
        )
    }

    @Test
    fun `renders a consistent account with positions sorted by value`() {
        renderer.render(listOf(sync("49973.4", listOf(bondPosition, sharePosition))), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский &lt;счёт&gt;</b> · 29.10.2026 19:05 МСК
            Всего: 49_973,40 ₽ · деньги: 10_000,00 ₽
            • SBER Сбербанк — 100 шт · 30_050,00 ₽ · 60,1 %
            • SU26244RMFS2 ОФЗ 26244 — 10 шт · 9_800,00 ₽ + НКД 123,40 ₽ · 19,9 %
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a total mismatch`() {
        renderer.render(listOf(sync("100000", listOf(bondPosition, sharePosition))), stale = false) shouldContain nb(
            "⚠️ Сумма позиций и денег 49_973,40 ₽ расходится с итогом брокера 100_000,00 ₽ на 50,0 %.",
        )
    }

    @Test
    fun `foreign and unknown positions have no weight and are flagged`() {
        val usd = Position(InstrumentUid("usd-uid"), BigDecimal("1"), Money.of("100", CurrencyCode.USD), null, null, null, null)
        val text = renderer.render(listOf(sync("20000", listOf(usd))), stale = false)
        text shouldContain "• usd-uid — 1 шт · 100,00 $\n"
        text shouldContain "⚠️ Инструмент не найден в справочнике T-Invest: usd-uid."
        text shouldContain "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
    }

    @Test
    fun `accrued interest in another currency is shown but not added to the market value`() {
        val bond = Position(ofz, BigDecimal("10"), rub("40000"), rub("4000"), null, Money.of("1.234", CurrencyCode.USD), null)
        renderer.render(listOf(sync("80050", listOf(sharePosition, bond))), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский &lt;счёт&gt;</b> · 29.10.2026 19:05 МСК
            Всего: 80_050,00 ₽ · деньги: 10_000,00 ₽
            • SU26244RMFS2 ОФЗ 26244 — 10 шт · 40_000,00 ₽ + НКД 1,23 $
            • SBER Сбербанк — 100 шт · 30_050,00 ₽ · 37,5 %
            Итог не сверен: есть позиции в валюте, нужны курсы ЦБ.
            """.trimIndent(),
        )
    }

    @Test
    fun `an account without positions, cash or value is one line`() {
        val empty = sync("0", emptyList()).let { it.copy(snapshot = it.snapshot.copy(cash = rub("0"))) }

        renderer.render(listOf(empty), stale = false) shouldBe "<b>Портфель</b>\n\n<b>Брокерский &lt;счёт&gt;</b> · счёт пуст"
    }

    @Test
    fun `stale and empty output says so`() {
        renderer.render(emptyList(), stale = true) shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.
        """.trimIndent()
    }

    @Test
    fun `missing balances are not reported as explicit zero for a held position`() {
        val input = sync("0", listOf(sharePosition))
        val incomplete = input.snapshot.copy(totalValueObserved = false, cashObserved = false, cash = rub("0"))
        renderer.render(listOf(input.copy(snapshot = incomplete)), stale = false) shouldContain "Всего: нет данных · деньги: нет данных"
    }

    @Test
    fun `unknown DFA position is labelled and does not show consistency warnings`() {
        val uid = InstrumentUid("dfa-unknown")
        val dfa = sync("100", listOf(Position(uid, BigDecimal.ONE, rub("100"), null, null, null, null)), emptyMap())
            .let { it.copy(snapshot = it.snapshot.copy(cash = rub("0"))) }
            .let { it.copy(account = it.account.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA)) }
        val reply = renderer.render(listOf(dfa), stale = false)

        reply shouldContain "• ЦФА — 1 шт"
        reply shouldNotContain "Инструмент не найден"
        reply shouldNotContain "Итог не сверен"
        reply shouldNotContain "расходится"
    }
}
