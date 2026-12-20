package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.instrument.InstrumentUid

enum class ThesisStatus { ACTIVE, RETIRED }

data class ThesisRecord(
    val id: Long? = null,
    val instrumentUid: InstrumentUid,
    val version: Int,
    val status: ThesisStatus,
    val stance: Stance,
    val businessView: String,
    val valuationView: String? = null,
    val argumentsFor: String = "[]",
    val argumentsAgainst: String = "[]",
    val risks: String = "[]",
    val horizonDays: Int,
    val reviewBy: LocalDate,
    val evidence: String = "[]",
    val changeReason: String? = null,
    val createdRunId: Long? = null,
    val lastConfirmedRunId: Long? = null,
    val createdAt: Instant? = null,
)

interface ThesisStore {
    fun active(uid: InstrumentUid): ThesisRecord?
    fun save(record: ThesisRecord): ThesisRecord
    fun retire(uid: InstrumentUid, reason: String, runId: Long? = null): Boolean
}
