package ru.enzolu.invest.domain.instrument

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class InstrumentTest {

    private fun share(lot: Int = 10, nominal: Money? = null, type: InstrumentType = InstrumentType.SHARE) = Instrument(
        uid = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13"),
        figi = "BBG004730N88",
        ticker = "SBER",
        classCode = "TQBR",
        isin = "RU0009029540",
        type = type,
        name = "Сбербанк",
        sector = "financial",
        lot = lot,
        currency = CurrencyCode.RUB,
        nominal = nominal,
        flags = emptySet(),
        emitterId = "484",
        updatedAt = Instant.EPOCH,
    )

    @Test
    fun `blank uid is rejected`() {
        shouldThrow<IllegalArgumentException> { InstrumentUid(" ") }
    }

    @Test
    fun `lot must be positive`() {
        shouldThrow<IllegalArgumentException> { share(lot = 0) }
    }

    @Test
    fun `bond requires a nominal`() {
        shouldThrow<IllegalArgumentException> { share(type = InstrumentType.BOND, nominal = null) }
    }

    @Test
    fun `valid share is created`() {
        val instrument = share()
        instrument.lot shouldBe 10
        instrument.type shouldBe InstrumentType.SHARE
        instrument.nominal shouldBe null
        instrument.currency shouldBe CurrencyCode.RUB
    }
}
