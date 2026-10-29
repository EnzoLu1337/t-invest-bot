package ru.enzolu.invest.storage.instrument

import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.InstrumentRepository

@Repository
@Transactional
class JpaInstrumentRepository(private val jpa: InstrumentJpaRepository) : InstrumentRepository {

    // save() merges by the assigned primary key: inserts new, updates existing.
    override fun upsert(instrument: Instrument) {
        jpa.save(InstrumentEntity.from(instrument))
    }

    @Transactional(readOnly = true)
    override fun findByUid(uid: InstrumentUid): Instrument? = jpa.findByIdOrNull(uid.value)?.toDomain()

    @Transactional(readOnly = true)
    override fun findByUids(uids: Collection<InstrumentUid>): List<Instrument> =
        jpa.findAllById(uids.map { it.value }).map { it.toDomain() }
}
