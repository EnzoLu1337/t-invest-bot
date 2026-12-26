package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.RatingLookupException
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

private fun Instrument.corporateIsin(): String? = isin?.takeIf {
    type == InstrumentType.BOND && classCode != "TQOB" && sector != "government" && validIsin(it)
}

internal fun AccountSync.heldIssues(): Map<InstrumentUid, String> {
    if (!account.active || account.kind != AccountKind.REAL || account.brokerType == BrokerAccountType.DFA) return emptyMap()
    return buildMap {
        for (position in snapshot.positions) {
            if (position.quantity.signum() == 0) continue
            val instrument = instruments[position.instrumentUid] ?: continue
            instrument.corporateIsin()?.let { put(instrument.uid, it) }
        }
    }
}

/** Aggregated evidence only. No account IDs, ISINs or provider messages leave the collector. */
data class RatingCoverage(
    val required: Int,
    val checked: Int,
    val successful: Int,
    val missing: Int,
    val confirmed: Int,
    val lastAttempt: Instant?,
    val lastSuccess: Instant?,
    val oldestProofAgeSeconds: Long?,
    val stages: Map<RatingStage, Int>,
    val unknownErrors: Int,
)

class IssueRatingSync(
    private val source: IssueRatingSource,
    private val repository: IssueRatingRepository,
    private val clock: Clock,
) {
    private fun heldIsins(accounts: List<AccountSync>) = accounts.flatMap { it.heldIssues().values }.toSortedSet()

    /** Read the same issue universe as the daily gate, including issues still waiting for a later batch. */
    fun coverage(accounts: List<AccountSync>, asOf: Instant): RatingCoverage {
        val isins = heldIsins(accounts)
        val latest = repository.latest(isins, asOf).values
        val today = latest.filter { it.checkedAt.moscowDate() == asOf.moscowDate() }
        val proofs = latest.mapNotNull { it.confirmedAssignment(asOf)?.confirmedAt }
        val stages = latest.mapNotNull { check ->
            val rows = check.rows
            when {
                rows == null -> check.stage
                rows.isEmpty() -> RatingStage.NO_RATING
                check.confirmedAssignment(asOf) != null -> RatingStage.CONFIRMED
                check.stage == RatingStage.CONFIRMED -> RatingStage.INFORMATIONAL
                else -> check.stage ?: RatingStage.INFORMATIONAL
            }
        }.groupingBy { it }.eachCount()
        return RatingCoverage(
            required = isins.size, checked = today.size, successful = today.count { it.rows != null },
            missing = isins.size - latest.size, confirmed = proofs.size,
            lastAttempt = latest.maxOfOrNull { it.checkedAt },
            lastSuccess = repository.lastSuccessfulAt(isins, asOf).values.maxOrNull(),
            oldestProofAgeSeconds = proofs.minOrNull()?.let { Duration.between(it, asOf).seconds },
            stages = stages, unknownErrors = latest.count { it.rows == null && it.stage == null },
        )
    }

    fun refreshCandidate(instrument: Instrument) {
        instrument.corporateIsin()?.let { refreshOne(it, clock.instant().moscowDate()) }
    }

    fun refresh(accounts: List<AccountSync>): Map<RatingStage, Int> {
        val now = clock.instant()
        val today = now.moscowDate()
        val isins = heldIsins(accounts)
        val last = repository.latest(isins, now)
        val pending = isins.filter { last[it]?.checkedAt?.moscowDate() != today }
            .sortedBy { last[it]?.checkedAt }.take(10)
        return pending.mapNotNull { refreshOne(it, today) }.groupingBy { it }.eachCount()
    }

    // One shared browser for scheduled collection and /check. Recheck the daily gate under the lock.
    @Synchronized
    internal fun refreshOne(isin: String, today: LocalDate): RatingStage? {
        val now = clock.instant()
        if (Thread.currentThread().isInterrupted || now.moscowDate() != today) return null
        val last = repository.latest(setOf(isin), now)[isin]
        if (last?.checkedAt?.moscowDate() == today) return null
        val rows = try {
            source.search(isin, today).map { it.copy(confirmedAt = null) }
        } catch (e: MarketDataException) {
            val stage = (e as? RatingLookupException)?.stage ?: RatingStage.SEARCH_FAILED
            repository.append(RatingCheck(isin, clock.instant(), null, stage))
            return stage
        }
        val observation = RatingCheck(isin, clock.instant(), rows)
        val agencyDate = observation.checkedAt.moscowDate()
        val candidate = observation.latestAssignment()
        var stage = if (rows.isEmpty()) RatingStage.NO_RATING else RatingStage.INFORMATIONAL
        val proof = if (candidate == null) null else {
            val previous = last?.confirmedAssignment(last.checkedAt)
            when {
                previous != null && previous.copy(confirmedAt = null) == candidate &&
                    requireNotNull(previous.confirmedAt).moscowDate() > agencyDate.minusDays(90) -> previous.confirmedAt
                Thread.currentThread().isInterrupted -> null
                !repository.reserveAgencyQuery(agencyDate.with(DayOfWeek.MONDAY)) -> {
                    stage = RatingStage.AGENCY_BUDGET
                    null
                }
                else -> try {
                    if (source.confirm(isin, candidate)) clock.instant() else {
                        stage = RatingStage.AGENCY_MISMATCH
                        null
                    }
                } catch (_: MarketDataException) {
                    stage = RatingStage.AGENCY_UNAVAILABLE
                    null
                }
            }
        }
        val verified = if (proof == null) rows else rows.map { if (it == candidate) it.copy(confirmedAt = proof) else it }
        val outcome = if (proof != null) RatingStage.CONFIRMED else stage
        repository.append(RatingCheck(isin, clock.instant(), verified, outcome))
        return outcome
    }
}
