package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType

class InstrumentMappingTest {

    private val now = Instant.parse("2026-10-29T16:05:00Z")

    private val ofz = ProtoInstrument.newBuilder()
        .setUid("bond-uid").setFigi("BBG00ZZ00000").setTicker("SU26244RMFS2").setClassCode("TQOB")
        .setIsin("RU000A1060J0").setName("ОФЗ 26244").setLot(1).setCurrency("rub")
        .setInstrumentKind(ProtoInstrumentType.INSTRUMENT_TYPE_BOND).build()

    @Test
    fun `base instrument fields map with type, sector, nominal and flags`() {
        ofz.toDomain(InstrumentType.BOND, "government", Money.of("1000", CurrencyCode.RUB), setOf(BondFlag.AMORTIZING), now) shouldBe
            Instrument(
                uid = InstrumentUid("bond-uid"), figi = "BBG00ZZ00000", ticker = "SU26244RMFS2", classCode = "TQOB",
                isin = "RU000A1060J0", type = InstrumentType.BOND, name = "ОФЗ 26244", sector = "government", lot = 1,
                currency = CurrencyCode.RUB, nominal = Money.of("1000", CurrencyCode.RUB), flags = setOf(BondFlag.AMORTIZING),
                emitterId = null, updatedAt = now,
            )
    }

    @Test
    fun `blank isin and sector become null`() {
        val instrument = ofz.toBuilder().setIsin("").setInstrumentKind(ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY).build()
            .toDomain(InstrumentType.CURRENCY, "", null, emptySet(), now)

        instrument.isin shouldBe null
        instrument.sector shouldBe null
    }

    @Test
    fun `bond flags and current nominal`() {
        val bond = Bond.newBuilder()
            .setFloatingCouponFlag(true).setAmortizationFlag(true).setPerpetualFlag(false).setSubordinatedFlag(true)
            .setNominal(moneyValue("700")).setInitialNominal(moneyValue("1000"))
            .build()

        bond.bondFlags() shouldBe setOf(BondFlag.FLOATING, BondFlag.AMORTIZING, BondFlag.SUBORDINATED)
        bond.currentNominal() shouldBe Money.of("700", CurrencyCode.RUB)
        bond.toBuilder().clearNominal().build().currentNominal() shouldBe Money.of("1000", CurrencyCode.RUB)
    }

    @Test
    fun `only modelled instrument kinds map to a domain type`() {
        ProtoInstrumentType.INSTRUMENT_TYPE_SHARE.toDomainType() shouldBe InstrumentType.SHARE
        ProtoInstrumentType.INSTRUMENT_TYPE_BOND.toDomainType() shouldBe InstrumentType.BOND
        ProtoInstrumentType.INSTRUMENT_TYPE_ETF.toDomainType() shouldBe InstrumentType.ETF
        ProtoInstrumentType.INSTRUMENT_TYPE_CURRENCY.toDomainType() shouldBe InstrumentType.CURRENCY
        ProtoInstrumentType.INSTRUMENT_TYPE_FUTURES.toDomainType() shouldBe null
        ProtoInstrumentType.INSTRUMENT_TYPE_OPTION.toDomainType() shouldBe null
    }

    @Test
    fun `maps qualification and normalizes blank fund focus`() {
        val mapped = ofz.toDomain(InstrumentType.ETF, "", null, emptySet(), now,
            qualifiedOnly = true, fundFocus = "fixed_income")
        mapped.qualifiedOnly shouldBe true
        mapped.fundFocus shouldBe "fixed_income"
        ofz.toDomain(InstrumentType.ETF, "", null, emptySet(), now, fundFocus = " ").fundFocus shouldBe null
    }
}
