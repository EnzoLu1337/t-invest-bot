package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.Duration
import java.time.Instant
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.corporate.CORPORATE_CHECK_ORDER
import ru.enzolu.invest.digest.corporate.CorporateUniverse
import ru.enzolu.invest.digest.corporate.covers
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.domain.port.CorporateSourceException

/** Refreshes stored corporate observations. The caller owns scheduling and admission. */
class CorporateEventsSync(
    private val portfolio: PortfolioSync,
    private val universe: CorporateUniverse,
    private val source: CorporateEventsSource,
    private val repository: CorporateEventsRepository,
    private val clock: Clock,
    private val pause: (Duration) -> Unit = { Thread.sleep(it) },
) {
    fun refresh() {
        val thread = Thread.currentThread()
        if (thread.isInterrupted) return
        val began = clock.instant()
        val stopAt = began.plusSeconds(180)
        try {
            val selection = universe.select(portfolio.storedAccounts(), began, repository)
            val queue = selection.windows.mapNotNull { (key, window) ->
                val latest = selection.checks[key]?.maxWithOrNull(CORPORATE_CHECK_ORDER)
                if (latest != null && latest.skippable(window, began)) return@mapNotNull null
                val priority = when {
                    key.kind == CorporateKind.REPORT -> 1
                    CorporateKey(key.uid, CorporateKind.REPORT) in selection.windows -> 0
                    else -> 2
                }
                Candidate(key, window, latest?.attemptedAt, priority)
            }.sortedWith(compareBy(Candidate::attemptedAt, Candidate::priority, { it.key.uid.value }, { it.key.kind }))

            var next = began
            for ((key, window) in queue.take(60)) {
                if (next >= stopAt) break
                val start = awaitStart(next) ?: break
                if (start >= stopAt) break
                next = start.plusSeconds(1)
                val timeout = minOf(Duration.ofSeconds(5), Duration.between(start, stopAt))
                val failure = window.fetchAndPublish(key, start, timeout)
                if (failure == CorporateFailure.AUTH || failure == CorporateFailure.QUOTA) break
            }
        } catch (_: InterruptedException) {
            thread.interrupt()
        }
    }

    private fun awaitStart(next: Instant): Instant? {
        // Sleep can return before the wall-clock target. Bound rechecks if the clock stalls or moves back.
        var waits = 0
        while (!Thread.currentThread().isInterrupted) {
            val now = clock.instant()
            if (now >= next) return now
            if (waits >= MAX_PACING_WAITS) {
                log.warn("Corporate refresh stopped: pacing clock did not reach the next start")
                return null
            }
            pause(minOf(Duration.between(now, next), Duration.ofSeconds(1)))
            waits++
        }
        return null
    }

    private fun CorporateCheck.skippable(required: EventWindow, asOf: Instant): Boolean =
        if (failure == null) window.covers(required) && completedAt > asOf.minus(Duration.ofHours(6))
        else attemptedAt > asOf.minus(Duration.ofMinutes(30))

    private fun EventWindow.fetchAndPublish(key: CorporateKey, start: Instant, timeout: Duration): CorporateFailure? {
        var failure: CorporateFailure? = null
        val rows = try {
            when (key.kind) {
                CorporateKind.DIVIDEND -> source.dividends(key.uid, this, timeout)
                CorporateKind.REPORT -> source.reports(key.uid, this, timeout)
            }
        } catch (e: CorporateSourceException) {
            failure = e.failure
            null
        }
        if (Thread.currentThread().isInterrupted) return failure
        val completed = clock.instant()
        if (completed < start) return failure
        val check = CorporateCheck(key, this, start, completed, rows, failure)
        try {
            repository.append(check)
        } catch (e: RuntimeException) {
            // Storage failure leaves previous coverage unchanged; it is not an empty provider result.
            log.warn("Corporate check append failed: {}", e.javaClass.simpleName)
        }
        return failure
    }

    private data class Candidate(val key: CorporateKey, val window: EventWindow, val attemptedAt: Instant?, val priority: Int)

    private companion object {
        const val MAX_PACING_WAITS = 5
        val log = LoggerFactory.getLogger(CorporateEventsSync::class.java)
    }
}
