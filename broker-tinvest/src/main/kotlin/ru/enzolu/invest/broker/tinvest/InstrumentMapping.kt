package ru.enzolu.invest.broker.tinvest

import java.time.Instant
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.ShareType as ProtoShareType

/** Instrument kinds the bot models; other contract types are not modelled. */
internal fun ProtoInstrumentType.toDomainType(): InstrumentType? = when (this) {
    ProtoInstrumentType.INSTRUMENT_TYPE_SHARE -> InstrumentType.SHARE
    ProtoInstrumentType.INSTRUMENT_TYPE_BOND -> InstrumentType.BOND
    ProtoInstrumentType.INSTRUMENT_TYPE_ETF -> InstrumentType.ETF
    ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY -> InstrumentType.CURRENCY
    else -> null
}

internal fun ProtoInstrument.toDomain(
    type: InstrumentType,
    sector: String?,
    nominal: Money?,
    flags: Set<BondFlag>,
    updatedAt: Instant,
    qualifiedOnly: Boolean = false,
    fundFocus: String? = null,
    shareType: ShareType? = null,
): Instrument = Instrument(
    uid = InstrumentUid(uid),
    figi = figi,
    ticker = ticker,
    classCode = classCode,
    isin = isin.ifBlank { null },
    type = type,
    name = name,
    sector = sector?.ifBlank { null },
    lot = lot,
    currency = CurrencyCode.of(currency),
    nominal = nominal,
    flags = flags,
    emitterId = null,
    updatedAt = updatedAt,
    qualifiedOnly = qualifiedOnly,
    fundFocus = fundFocus?.ifBlank { null },
    shareType = shareType,
)

internal fun ProtoInstrument.toDomainShare(share: Share, updatedAt: Instant): Instrument =
    toDomain(InstrumentType.SHARE, share.sector, null, emptySet(), updatedAt,
        qualifiedOnly = share.forQualInvestorFlag, shareType = share.shareType.toDomain())

private fun ProtoShareType.toDomain(): ShareType? = when (this) {
    ProtoShareType.SHARE_TYPE_COMMON -> ShareType.COMMON
    ProtoShareType.SHARE_TYPE_PREFERRED -> ShareType.PREFERRED
    ProtoShareType.SHARE_TYPE_ADR -> ShareType.ADR
    ProtoShareType.SHARE_TYPE_GDR -> ShareType.GDR
    ProtoShareType.SHARE_TYPE_MLP -> ShareType.MLP
    ProtoShareType.SHARE_TYPE_NY_REG_SHRS -> ShareType.NY_REG_SHRS
    ProtoShareType.SHARE_TYPE_CLOSED_END_FUND -> ShareType.CLOSED_END_FUND
    ProtoShareType.SHARE_TYPE_REIT -> ShareType.REIT
    ProtoShareType.SHARE_TYPE_UNSPECIFIED, ProtoShareType.UNRECOGNIZED -> null
}

internal fun Bond.bondFlags(): Set<BondFlag> = buildSet {
    if (floatingCouponFlag) add(BondFlag.FLOATING)
    if (amortizationFlag) add(BondFlag.AMORTIZING)
    if (perpetualFlag) add(BondFlag.PERPETUAL)
    if (subordinatedFlag) add(BondFlag.SUBORDINATED)
}

internal fun Bond.tickPoints(): java.math.BigDecimal? =
    minPriceIncrement.toDecimal().takeIf { it.signum() > 0 && nominal.toMoneyOrNull()?.let { value ->
        value.currency == CurrencyCode.RUB && value.amount.signum() > 0
    } == true }?.stripTrailingZeros()

internal fun Bond.currentNominal(): Money = nominal.toMoneyOrNull() ?: initialNominal.toMoney()
