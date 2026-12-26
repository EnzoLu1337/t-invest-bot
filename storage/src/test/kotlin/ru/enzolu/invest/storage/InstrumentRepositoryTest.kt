package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import java.time.Instant
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.InstrumentRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class InstrumentRepositoryTest @Autowired constructor(
    private val repository: InstrumentRepository,
    private val entityManager: EntityManager,
) {

    private val share = Instrument(
        uid = InstrumentUid("share-uid"), figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR",
        isin = "RU0009029540", type = InstrumentType.SHARE, name = "Сбербанк", sector = "financial", lot = 10,
        currency = CurrencyCode.RUB, nominal = null, flags = emptySet(), emitterId = "484",
        updatedAt = Instant.parse("2026-10-28T16:00:00Z"),
    )

    private val floater = Instrument(
        uid = InstrumentUid("bond-uid"), figi = "TCS00A0000", ticker = "SU29014RMFS6", classCode = "TQOB",
        isin = "RU000A101N52", type = InstrumentType.BOND, name = "ОФЗ 29014", sector = "government", lot = 1,
        currency = CurrencyCode.RUB, nominal = Money.of("1000", CurrencyCode.RUB),
        bondTickPoints = "0.01".toBigDecimal(),
        flags = setOf(BondFlag.FLOATING, BondFlag.AMORTIZING), emitterId = "1",
        updatedAt = Instant.parse("2026-10-28T16:00:00Z"),
    )

    @Test
    fun `round-trips a share and a bond with flags and nominal`() {
        repository.upsert(share)
        repository.upsert(floater)
        entityManager.flush()
        entityManager.clear()

        repository.findByUid(share.uid) shouldBe share
        repository.findByUid(floater.uid) shouldBe floater
    }

    @Test
    fun `round trips nullable share subtype and updates it on normal catalogue upsert`() {
        repository.upsert(share)
        val preferred = share.copy(uid = InstrumentUid("preferred"), shareType = ShareType.PREFERRED)
        val receipt = share.copy(uid = InstrumentUid("receipt"), shareType = ShareType.GDR)
        repository.upsert(preferred)
        repository.upsert(receipt)
        entityManager.flush()
        entityManager.clear()

        repository.findByUid(share.uid) shouldBe share
        repository.findByUid(preferred.uid) shouldBe preferred
        repository.findByUid(receipt.uid) shouldBe receipt

        val refreshed = share.copy(shareType = ShareType.COMMON)
        repository.upsert(refreshed)
        entityManager.flush()
        entityManager.clear()

        repository.findByUid(refreshed.uid) shouldBe refreshed
    }

    @Test
    fun `upsert replaces fields of an existing instrument`() {
        repository.upsert(share)
        val renamed = share.copy(name = "Сбер", updatedAt = Instant.parse("2026-10-29T16:00:00Z"))

        repository.upsert(renamed)
        entityManager.flush()
        entityManager.clear()

        repository.findByUid(share.uid) shouldBe renamed
    }

    @Test
    fun `finds several instruments by uid`() {
        repository.upsert(share)
        repository.upsert(floater)
        entityManager.flush()
        entityManager.clear()

        repository.findByUids(listOf(share.uid, floater.uid, InstrumentUid("missing"))) shouldContainExactlyInAnyOrder
            listOf(share, floater)
    }

    @Test
    fun `round trips qualification and fund focus`() {
        val qualifiedShare = share.copy(qualifiedOnly = true)
        val fund = share.copy(uid = InstrumentUid("fund-uid"), type = InstrumentType.ETF, fundFocus = "fixed_income")
        repository.upsert(qualifiedShare)
        repository.upsert(fund)
        entityManager.flush()
        entityManager.clear()

        repository.findByUid(qualifiedShare.uid) shouldBe qualifiedShare
        repository.findByUid(fund.uid) shouldBe fund
    }
}
