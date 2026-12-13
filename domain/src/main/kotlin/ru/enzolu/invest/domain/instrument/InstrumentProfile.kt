package ru.enzolu.invest.domain.instrument

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

// These declarations are the Task 7 domain interface. Do not rename types or fields.
enum class ProfileSource { TINVEST, MOEX_ISS, OVERRIDE, CALC, RATING_AGENCY }
data class ProfileField<T>(val value: T, val source: ProfileSource, val asOf: Instant)
// RatingInfo is declared in Task 3 (domain/instrument/RatingInfo.kt); reuse it.
data class InstrumentProfile(
    val uid: InstrumentUid,
    val issuerGroup: ProfileField<String>,
    val issuerKnown: Boolean,
    val sector: String?,
    val tags: Set<FactorTag>,
    val bondFeatures: ProfileField<Set<BondFeature>>?,
    val bondFeaturesKnown: Boolean,
    val governmentBond: Boolean,
    val qualifiedOnly: Boolean,
    val rating: ProfileField<RatingInfo>?,
    val fundFocus: String?,
    val averageTradedValue20: BigDecimal?,
)
