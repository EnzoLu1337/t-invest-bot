package ru.enzolu.invest.analytics.bond

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.CurrencyCode

class BondMathTest {

    private fun date(text: String) = LocalDate.parse(text)

    private fun coupon(date: String, value: String?) =
        Coupon(date(date), null, null, value?.let(::BigDecimal), null)

    private fun schedule(coupons: List<Coupon>, amortizations: List<Amortization>, offers: List<Offer> = emptyList()) =
        BondSchedule("TEST", CurrencyCode.RUB, coupons, amortizations, offers, Instant.parse("2026-10-31T10:00:00Z"))

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String) {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    /** OFZ 26233: 6.1 % semiannual coupons of 30.42 RUB, maturity 2035-07-18 (MOEX ISS bondization). */
    private val ofz26233 = schedule(
        coupons = listOf(
            "2026-07-29", "2027-01-27", "2027-07-28", "2028-01-26", "2028-07-26", "2029-01-24", "2029-07-25",
            "2030-01-23", "2030-07-24", "2031-01-22", "2031-07-23", "2032-01-21", "2032-07-21", "2033-01-19",
            "2033-07-20", "2034-01-18", "2034-07-19", "2035-01-17", "2035-07-18",
        ).map { coupon(it, "30.42") },
        amortizations = listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true)),
    )

    @Test
    fun `fixed coupon bond to maturity matches the reference and the MOEX cross-check`() {
        // MOEX ISS 2026-10-30: CLOSE 56.715 %, ACCINT 15.54, YIELDCLOSE 15.81 %, DURATION 2188 days.
        val metrics = BondMath.metrics(ofz26233, floating = false, settle = date("2026-10-30"), dirtyPrice = BigDecimal("582.69"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.MATURITY
        metrics.horizon shouldBe date("2035-07-18")
        // Reference computed independently (Python bisection, ACT/365, annual compounding).
        metrics.ytm.value.shouldBeNear("0.1580462207", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("6.006429")
        metrics.modifiedYears shouldBe BigDecimal("5.186692")
        metrics.ytm.value.shouldBeNear("0.1581", "0.0005")
        (metrics.macaulayYears * BigDecimal(365)).shouldBeNear("2188", "11")
    }

    @Test
    fun `the nearest offer sets the horizon and redeems at the offer price`() {
        val bond = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "40"), coupon("2027-07-01", "40"), coupon("2028-01-01", "40")),
            amortizations = listOf(Amortization(date("2028-01-01"), BigDecimal("1000"), maturity = true)),
            offers = listOf(Offer(date("2027-01-01"), "Оферта", BigDecimal("100"))),
        )

        val metrics = BondMath.metrics(bond, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.OFFER
        metrics.horizon shouldBe date("2027-01-01")
        metrics.ytm.value.shouldBeNear("0.0816136777", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("0.980605")
        metrics.modifiedYears shouldBe BigDecimal("0.906613")
    }

    @Test
    fun `an offer bond ignores unset coupons after the offer`() {
        // MOEX publishes the coupons after a put offer with a null value until the issuer sets the new rate.
        val bond = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "40"), coupon("2027-07-01", null), coupon("2028-01-01", null)),
            amortizations = listOf(Amortization(date("2028-01-01"), BigDecimal("1000"), maturity = true)),
            offers = listOf(Offer(date("2027-01-01"), "Оферта", BigDecimal("100"))),
        )

        val metrics = BondMath.metrics(bond, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.OFFER
        metrics.horizon shouldBe date("2027-01-01")
        // The flows up to the offer are those of the fully known bond above (Python decimal reference).
        metrics.ytm.value.shouldBeNear("0.0816136777", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("0.980605")
        metrics.modifiedYears shouldBe BigDecimal("0.906613")
    }

    @Test
    fun `amortizing bond ignores unset coupons after the last repayment`() {
        val bond = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "20"), coupon("2027-07-01", null)),
            amortizations = listOf(
                Amortization(date("2026-07-01"), BigDecimal("500"), maturity = false),
                Amortization(date("2027-01-01"), BigDecimal("500"), maturity = false),
                Amortization(date("2027-07-01"), BigDecimal.ZERO, maturity = false),
            ),
        )

        val metrics = BondMath.metrics(bond, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000"))

        metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.basis shouldBe YieldBasis.MATURITY
        metrics.horizon shouldBe date("2027-01-01")
        metrics.ytm.value.shouldBeNear("0.0818452890", "1e-9")
        metrics.macaulayYears shouldBe BigDecimal("0.738196")
        metrics.modifiedYears shouldBe BigDecimal("0.682349")
    }

    @Test
    fun `floating flag or an unknown coupon gives floater metrics without a yield`() {
        val known = schedule(
            coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", "40")),
            amortizations = listOf(Amortization(date("2027-01-01"), BigDecimal("1000"), maturity = true)),
        )
        val unknown = known.copy(coupons = listOf(coupon("2026-07-01", "40"), coupon("2027-01-01", null)))
        val expected = FloaterMetrics(date("2026-07-01"), BigDecimal("0.495890"))

        BondMath.metrics(known, floating = true, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe expected
        BondMath.metrics(unknown, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe expected
    }

    @Test
    fun `a bond without future principal has no metrics`() {
        val perpetual = schedule(coupons = listOf(coupon("2026-07-01", "40")), amortizations = emptyList())
        val repaid = schedule(
            coupons = listOf(coupon("2025-07-01", "40")),
            amortizations = listOf(Amortization(date("2025-07-01"), BigDecimal("1000"), maturity = true)),
        )

        BondMath.metrics(perpetual, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe null
        BondMath.metrics(repaid, floating = false, settle = date("2026-01-01"), dirtyPrice = BigDecimal("1000")) shouldBe null
    }
}
