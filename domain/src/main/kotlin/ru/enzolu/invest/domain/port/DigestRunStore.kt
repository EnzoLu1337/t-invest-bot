package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestPart
import ru.enzolu.invest.domain.digest.DigestRun
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.ResearchReplay
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.review.PortfolioReviewReport

fun interface TradingCalendar {
    fun session(date: LocalDate): MarketSession
}

interface DigestSender {
    val destination: String
    fun send(html: String, finalPart: Boolean = true): SendOutcome
}

/** Internal archive projection. Only resolved statements are sent to the owner UI. */
data class StoredReview(val report: PortfolioReviewReport, val facts: List<Fact>)

interface DigestRunStore {
    fun recoveryDates(): List<LocalDate>
    fun <T : Any> tryWithDate(date: LocalDate, block: (LockedDigestDate) -> T): T?
    fun reviewReport(runId: Long): StoredReview? = null
    fun latestReviewReport(): StoredReview? = null
}

interface LockedDigestDate {
    fun runs(): List<DigestRun>
    fun parts(runId: Long): List<DigestPart>
    /** Latest fully delivered ordinary preview research, if present. */
    fun researchReplay(): ResearchReplay?
    fun claimManualRequest(key: String): Boolean
    fun start(kind: DigestRunKind, role: DigestRole, now: Instant, destination: String): DigestRun
    fun rendered(runId: Long, archive: DigestArchive, parts: List<String>)
    /** Finalize an owner-triggered review without Telegram delivery parts. */
    fun publishReview(runId: Long, archive: DigestArchive, finishedAt: Instant)
    fun failBeforeRender(runId: Long, now: Instant)
    fun beginPart(runId: Long, ordinal: Int, now: Instant)
    fun confirmPart(runId: Long, ordinal: Int, messageId: Long, now: Instant)
    fun deferPart(runId: Long, ordinal: Int, notBefore: Instant)
    fun unknownPart(runId: Long, ordinal: Int, now: Instant)
    fun failDelivery(runId: Long, ordinal: Int, reason: DeliveryFailure, now: Instant)
}
