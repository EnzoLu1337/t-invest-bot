package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position

class UpcomingEventsTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun date(text: String) = LocalDate.parse(text)

    private val corp = InstrumentUid("corp")
    private val floater = InstrumentUid("floater")
    private val share = InstrumentUid("share")

    private fun position(uid: InstrumentUid, quantity: String) =
        Position(uid, BigDecimal(quantity), rub("1"), null, null, null, null)

    private fun schedule(secid: String, coupons: List<Coupon>, amortizations: List<Amortization>, offers: List<Offer> = emptyList()) =
        BondSchedule(secid, CurrencyCode.RUB, coupons, amortizations, offers, Instant.parse("2026-10-31T10:00:00Z"))

    @Test
    fun `events of held bonds within fourteen days`() {
        val schedules = mapOf(
            corp to schedule(
                "RU000A10F397",
                coupons = listOf(
                    Coupon(date("2026-11-01"), null, null, BigDecimal("13.15"), null),
                    Coupon(date("2026-11-06"), null, null, BigDecimal("13.59"), null),
                    Coupon(date("2026-12-06"), null, null, BigDecimal("13.15"), null),
                ),
                amortizations = listOf(
                    Amortization(date("2026-11-06"), BigDecimal("225"), maturity = false),
                    Amortization(date("2026-11-14"), BigDecimal("775"), maturity = true),
                    Amortization(date("2026-11-10"), BigDecimal.ZERO, maturity = false),
                ),
            ),
            floater to schedule(
                "RU000A10EF52",
                coupons = listOf(Coupon(date("2026-11-03"), null, null, null, null)),
                amortizations = emptyList(),
                offers = listOf(Offer(date("2026-11-12"), "Оферта", null)),
            ),
        )
        val positions = listOf(position(corp, "10"), position(floater, "3"), position(share, "5"))

        UpcomingEvents.of(positions, schedules, today = date("2026-11-01")) shouldContainExactly listOf(
            BondEvent(date("2026-11-03"), EventKind.COUPON, floater, null),
            BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("135.9")),
            BondEvent(date("2026-11-06"), EventKind.AMORTIZATION, corp, rub("2250")),
            BondEvent(date("2026-11-12"), EventKind.OFFER, floater, null),
            BondEvent(date("2026-11-14"), EventKind.MATURITY, corp, rub("7750")),
        )
    }

    @Test
    fun `window includes the fourteenth day and excludes the fifteenth`() {
        val schedules = mapOf(
            corp to schedule(
                "RU000A10F397",
                coupons = listOf(
                    Coupon(date("2026-11-15"), null, null, BigDecimal("13.59"), null),
                    Coupon(date("2026-11-16"), null, null, BigDecimal("13.59"), null),
                ),
                amortizations = emptyList(),
            ),
        )

        UpcomingEvents.of(listOf(position(corp, "10")), schedules, today = date("2026-11-01")) shouldContainExactly listOf(
            BondEvent(date("2026-11-15"), EventKind.COUPON, corp, rub("135.9")),
        )
    }

    @Test
    fun `cash opportunity cost at the key rate`() {
        val cost = CashOpportunityCost.of(rub("42650.47"), KeyRate(date("2026-10-30"), BigDecimal("14")))!!

        cost.perYear shouldBe rub("5971.0658")
        cost.perMonth shouldBe rub("497.588816667")
        CashOpportunityCost.of(rub("0"), KeyRate(date("2026-10-30"), BigDecimal("14"))) shouldBe null
    }
}
