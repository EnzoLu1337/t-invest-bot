package ru.enzolu.invest.storage.instrument

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.storage.json.storageJson

@Entity
@Table(name = "instrument")
class InstrumentEntity(
    @Id
    var uid: String,
    @Column(nullable = false) var figi: String,
    @Column(nullable = false) var ticker: String,
    @Column(name = "class_code", nullable = false) var classCode: String,
    var isin: String?,
    @Column(nullable = false) var type: String,
    @Column(nullable = false) var name: String,
    var sector: String?,
    @Column(nullable = false) var lot: Int,
    @Column(nullable = false) var currency: String,
    @Column(precision = 24, scale = 9) var nominal: BigDecimal?,
    @Column(name = "nominal_currency") var nominalCurrency: String?,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    var flags: String,
    @Column(name = "emitter_id") var emitterId: String?,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant,
    @Column(name = "qualified_only", nullable = false) var qualifiedOnly: Boolean,
    @Column(name = "fund_focus") var fundFocus: String?,
    @Column(name = "share_type") var shareType: String?,
    @Column(name = "bond_tick_points", precision = 24, scale = 9) var bondTickPoints: BigDecimal?,
) {
    fun toDomain() = Instrument(
        uid = InstrumentUid(uid),
        figi = figi,
        ticker = ticker,
        classCode = classCode,
        isin = isin,
        type = InstrumentType.valueOf(type),
        name = name,
        sector = sector,
        lot = lot,
        currency = CurrencyCode(currency),
        nominal = nominal?.let { Money(it, CurrencyCode(nominalCurrency!!)) },
        flags = storageJson.decodeFromString(flagsSerializer, flags).map(BondFlag::valueOf).toSet(),
        emitterId = emitterId,
        updatedAt = updatedAt,
        qualifiedOnly = qualifiedOnly,
        fundFocus = fundFocus,
        shareType = shareType?.let(ShareType::valueOf),
        bondTickPoints = bondTickPoints?.stripTrailingZeros(),
    )

    companion object {
        private val flagsSerializer = ListSerializer(String.serializer())

        fun from(instrument: Instrument) = InstrumentEntity(
            uid = instrument.uid.value,
            figi = instrument.figi,
            ticker = instrument.ticker,
            classCode = instrument.classCode,
            isin = instrument.isin,
            type = instrument.type.name,
            name = instrument.name,
            sector = instrument.sector,
            lot = instrument.lot,
            currency = instrument.currency.code,
            nominal = instrument.nominal?.amount,
            nominalCurrency = instrument.nominal?.currency?.code,
            flags = storageJson.encodeToString(flagsSerializer, instrument.flags.map { it.name }.sorted()),
            emitterId = instrument.emitterId,
            updatedAt = instrument.updatedAt,
            qualifiedOnly = instrument.qualifiedOnly,
            fundFocus = instrument.fundFocus,
            shareType = instrument.shareType?.name,
            bondTickPoints = instrument.bondTickPoints,
        )
    }
}
