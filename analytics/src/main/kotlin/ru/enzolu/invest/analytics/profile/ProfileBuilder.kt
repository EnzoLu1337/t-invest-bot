package ru.enzolu.invest.analytics.profile

import java.time.Instant
import java.time.ZoneOffset
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

/** Analytics-side override keeps analytics independent of digest YAML types. */
data class ProfileOverride(
    val issuerGroup: String?,
    val tags: Set<FactorTag>?,
    val rating: RatingInfo?,
    val bondFeatures: Set<BondFeature>?,
)

object ProfileBuilder {
    fun build(instrument: Instrument, info: SecurityInfo?, stats: InstrumentStats?, override: ProfileOverride?, now: Instant): InstrumentProfile {
        val issuer = override?.issuerGroup ?: info?.emitterId ?: instrument.emitterId
        val issuerSource = when {
            override?.issuerGroup != null -> ProfileSource.OVERRIDE
            issuer != null -> ProfileSource.MOEX_ISS
            else -> ProfileSource.CALC
        }
        val issuerAsOf = when (issuerSource) {
            ProfileSource.OVERRIDE, ProfileSource.CALC -> now
            ProfileSource.MOEX_ISS -> info?.fetchedAt ?: instrument.updatedAt
            ProfileSource.TINVEST -> instrument.updatedAt
        }
        val bond = instrument.type == InstrumentType.BOND
        val detectedFeatures = buildSet {
            if (BondFlag.FLOATING in instrument.flags) add(BondFeature.FLOATING)
            if (BondFlag.AMORTIZING in instrument.flags) add(BondFeature.AMORTIZING)
            if (BondFlag.PERPETUAL in instrument.flags) add(BondFeature.PERPETUAL)
            if (BondFlag.SUBORDINATED in instrument.flags) add(BondFeature.SUBORDINATED)
            if (info?.secSubtype == "Структурные облигации" || info?.bondType == "Структурная облигация") {
                add(BondFeature.STRUCTURED)
            }
            if (info?.secSubtype == "Облигации с ипотечным покрытием") add(BondFeature.SECURITIZED)
            if (info?.hasDefault == true || info?.hasTechnicalDefault == true) add(BondFeature.DEFAULTED)
        }
        val featureSource = when {
            override?.bondFeatures != null -> ProfileSource.OVERRIDE
            info != null -> ProfileSource.MOEX_ISS
            else -> ProfileSource.TINVEST
        }
        val featureAsOf = when (featureSource) {
            ProfileSource.OVERRIDE, ProfileSource.CALC -> now
            ProfileSource.MOEX_ISS -> info!!.fetchedAt
            ProfileSource.TINVEST -> instrument.updatedAt
        }
        val features = override?.bondFeatures ?: detectedFeatures
        val rating = override?.rating?.let {
            ProfileField(it, ProfileSource.OVERRIDE, it.date.atStartOfDay().toInstant(ZoneOffset.UTC))
        }
        return InstrumentProfile(
            uid = instrument.uid,
            issuerGroup = ProfileField(issuer ?: "uid:${instrument.uid.value}", issuerSource, issuerAsOf),
            issuerKnown = issuer != null,
            sector = instrument.sector,
            tags = override?.tags ?: FactorTags.of(instrument),
            bondFeatures = if (bond) ProfileField(features, featureSource, featureAsOf) else null,
            bondFeaturesKnown = !bond || info != null || override?.bondFeatures != null,
            governmentBond = bond && (info?.securityType == "ofz_bond" || instrument.sector == "government"),
            qualifiedOnly = instrument.qualifiedOnly || info?.qualifiedOnly == true,
            rating = rating,
            fundFocus = instrument.fundFocus,
            averageTradedValue20 = stats?.averageTradedValue20,
        )
    }
}
