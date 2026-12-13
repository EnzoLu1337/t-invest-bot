package ru.enzolu.invest.analytics.profile

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag

class ProfileBuilderTest {
    private val now = Instant.parse("2026-11-09T12:00:00Z")

    private fun instrument(
        ticker: String,
        type: InstrumentType = InstrumentType.SHARE,
        sector: String? = null,
        flags: Set<BondFlag> = emptySet(),
        qualifiedOnly: Boolean = false,
        fundFocus: String? = null,
    ) = Instrument(
        uid = InstrumentUid("uid-$ticker"), figi = "figi-$ticker", ticker = ticker, classCode = "TQBR",
        isin = "ISIN-$ticker", type = type, name = ticker, sector = sector, lot = 1,
        currency = CurrencyCode.RUB, nominal = if (type == InstrumentType.BOND) Money.of("1000", CurrencyCode.RUB) else null,
        flags = flags, emitterId = null, updatedAt = now, qualifiedOnly = qualifiedOnly, fundFocus = fundFocus,
    )

    @Test
    fun `only latest unique supported issue proof can supply a rating and owner corrections keep precedence`() {
        val bond = instrument("TEST", InstrumentType.BOND).copy(isin = "RU0000000011", classCode = "TQCB")
        val row = IssueRating("ООО \"НКР\"", "A+.ru", LocalDate.parse("2026-07-13"), "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-130726/", now.minusSeconds(7200))
        val other = row.copy(agency = "Другое", grade = "AAA(RU)", confirmedAt = null)
        val check = RatingCheck(bond.isin!!, now, listOf(row, other.copy(published = row.published.minusDays(1))))
        fun rating(record: RatingCheck, override: ProfileOverride? = null) =
            ProfileBuilder.build(bond, null, null, override, now, record).rating
        rating(check)?.value shouldBe RatingInfo(CreditRating.parse("A+")!!, row.agency, row.published)
        rating(check)?.asOf shouldBe row.confirmedAt
        rating(check)?.source?.name shouldBe "RATING_AGENCY"
        val corrected = RatingInfo(CreditRating.parse("B")!!, "Ручной", row.published)
        rating(check, ProfileOverride(null, null, corrected, null))?.value shouldBe corrected
        rating(check.copy(isin = "RU0000000029")) shouldBe null
        rating(check.copy(checkedAt = now.plusSeconds(1))) shouldBe null
        rating(check.copy(checkedAt = now.minusSeconds(172800), rows = listOf(row.copy(confirmedAt = now.minusSeconds(172900))))) shouldBe null
        rating(check.copy(rows = listOf(row, other))) shouldBe null
        rating(check.copy(rows = listOf(row, other.copy(published = row.published.plusDays(1))))) shouldBe null
        for (bad in listOf(row.copy(action = "WD"), row.copy(action = "NW,WD"), row.copy(grade = "AAA(ru.sf)"),
            row.copy(objectType = "TMNB"), row.copy(agency = "Other"), row.copy(confirmedAt = null),
            row.copy(confirmedAt = now.minusSeconds(90 * 86400L)), row.copy(confirmedAt = now.plusSeconds(1)),
            row.copy(published = LocalDate.parse("2026-11-10")))) {
            rating(check.copy(rows = listOf(bad))) shouldBe null
        }
    }

    @Test
    fun `factor tags combine sector, bond, and fund focus mappings`() {
        FactorTags.of(instrument("BANK", sector = "financial")) shouldBe
            setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("OIL", sector = "energy")) shouldBe
            setOf(FactorTag.EXPORTERS, FactorTag.OIL_EXPORTERS)
        FactorTags.of(instrument("BOND", InstrumentType.BOND)) shouldBe setOf(FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("FUND", InstrumentType.ETF, fundFocus = "fixed_income")) shouldBe
            setOf(FactorTag.RATE_SENSITIVE)
        FactorTags.of(instrument("GOLD", InstrumentType.ETF, fundFocus = "commodity")) shouldBe emptySet()
    }

    @Test
    fun `MOEX description adds issuer, structured and defaulted bond features`() {
        val bond = instrument("CORP", InstrumentType.BOND, flags = setOf(BondFlag.FLOATING))
        val info = SecurityInfo(
            secid = bond.ticker, emitterId = "4456", bondType = "Структурная облигация",
            bondSubtype = null, hasDefault = true, hasTechnicalDefault = false, fetchedAt = now,
            securityType = "corporate_bond", secSubtype = "Структурные облигации", qualifiedOnly = false,
        )

        val profile = ProfileBuilder.build(bond, info, null, null, now)

        profile.issuerGroup shouldBe ru.enzolu.invest.domain.instrument.ProfileField("4456", ProfileSource.MOEX_ISS, now)
        profile.issuerKnown shouldBe true
        profile.bondFeatures!!.value shouldBe setOf(BondFeature.FLOATING, BondFeature.STRUCTURED, BondFeature.DEFAULTED)
        profile.bondFeatures!!.source shouldBe ProfileSource.MOEX_ISS
        profile.bondFeaturesKnown shouldBe true
        profile.governmentBond shouldBe false
        profile.qualifiedOnly shouldBe false
    }

    @Test
    fun `missing MOEX bond description is unknown and issuer falls back to uid`() {
        val bond = instrument("SU000", InstrumentType.BOND)

        val profile = ProfileBuilder.build(bond, null, null, null, now)

        profile.issuerGroup.value shouldBe "uid:uid-SU000"
        profile.issuerGroup.source shouldBe ProfileSource.CALC
        profile.issuerKnown shouldBe false
        profile.bondFeaturesKnown shouldBe false
        profile.qualifiedOnly shouldBe false
    }

    @Test
    fun `override replaces issuer tags rating and bond features`() {
        val bond = instrument("OVR", InstrumentType.BOND, sector = "energy")
        val rating = RatingInfo(CreditRating.parse("A-")!!, "Эксперт РА", LocalDate.parse("2026-11-01"))
        val override = ProfileOverride("issuer-override", setOf(FactorTag.BANKS), rating,
            setOf(BondFeature.SUBORDINATED))

        val profile = ProfileBuilder.build(bond, null, null, override, now)

        profile.issuerGroup.value shouldBe "issuer-override"
        profile.issuerGroup.source shouldBe ProfileSource.OVERRIDE
        profile.tags shouldBe setOf(FactorTag.BANKS)
        profile.rating!!.value shouldBe rating
        profile.rating!!.source shouldBe ProfileSource.OVERRIDE
        profile.bondFeatures!!.value shouldBe setOf(BondFeature.SUBORDINATED)
        profile.bondFeatures!!.source shouldBe ProfileSource.OVERRIDE
        profile.bondFeaturesKnown shouldBe true
    }
}
