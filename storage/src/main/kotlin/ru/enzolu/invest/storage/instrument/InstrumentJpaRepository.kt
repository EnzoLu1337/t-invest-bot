package ru.enzolu.invest.storage.instrument

import org.springframework.data.jpa.repository.JpaRepository

interface InstrumentJpaRepository : JpaRepository<InstrumentEntity, String>
