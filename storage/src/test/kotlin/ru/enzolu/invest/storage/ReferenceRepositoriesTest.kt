package ru.enzolu.invest.storage


import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ReferenceRepositoriesTest @Autowired constructor(
    private val infos: SecurityInfoRepository,
    private val schedules: BondScheduleRepository,
) {

    private fun date(text: String) = LocalDate.parse(text)

    private val fetchedAt = Instant.parse("2026-11-01T10:15:30Z")

    /** Fetch time of the stale rows that the upserts must overwrite. */
    private val earlier = Instant.parse("2026-10-01T00:00:00Z")

    private val ofzInfo = SecurityInfo(
        secid = "SU26233RMFS5",
        emitterId = "1228",
        bondType = "Облигация с фиксированным (известным) купоном",
        bondSubtype = "До погашения",
        hasDefault = false,
        hasTechnicalDefault = false,
        fetchedAt = fetchedAt,
    )

    private val sberInfo = SecurityInfo("SBER", "484", null, null, false, false, fetchedAt)

    private val schedule = BondSchedule(
        secid = "RU000A10F397",
        faceUnit = CurrencyCode.RUB,
        coupons = listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-07"), BigDecimal("13.59"), BigDecimal("16.5")),
            Coupon(date("2027-01-05"), null, null, null, BigDecimal("16")),
        ),
        amortizations = listOf(
            Amortization(date("2027-07-06"), BigDecimal("225"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("0"), maturity = true),
        ),
        offers = listOf(Offer(date("2028-06-06"), "Оферта по усмотрению эмитента", null)),
        fetchedAt = fetchedAt,
    )

    @Test
    fun `security info is upserted by secid`() {
        infos.upsert(
            ofzInfo.copy(
                emitterId = "1", bondType = null, bondSubtype = null, hasDefault = true, hasTechnicalDefault = true, fetchedAt = earlier,
            ),
        )
        infos.upsert(ofzInfo)
        infos.upsert(sberInfo)

        infos.findBySecids(listOf("SU26233RMFS5", "SBER", "GAZP")) shouldContainExactlyInAnyOrder listOf(ofzInfo, sberInfo)
        infos.findBySecids(emptyList()) shouldBe emptyList()
    }

    @Test
    fun `bond schedule round-trips through jsonb and is replaced on upsert`() {
        schedules.upsert(schedule.copy(faceUnit = CurrencyCode.USD, coupons = emptyList(), fetchedAt = earlier))
        schedules.upsert(schedule)

        schedules.findBySecids(listOf("RU000A10F397", "SU26233RMFS5")) shouldBe listOf(schedule)
        schedules.findBySecids(emptyList()) shouldBe emptyList()
    }

    @Test
    fun `security profile fields round-trip and update`() {
        val profiled = ofzInfo.copy(
            securityType = "exchange_bond", secSubtype = "Структурные облигации", qualifiedOnly = true,
        )
        infos.upsert(profiled)
        infos.findBySecids(listOf(profiled.secid)) shouldBe listOf(profiled)

        val updated = profiled.copy(qualifiedOnly = false)
        infos.upsert(updated)
        infos.findBySecids(listOf(updated.secid)) shouldBe listOf(updated)
    }
}
