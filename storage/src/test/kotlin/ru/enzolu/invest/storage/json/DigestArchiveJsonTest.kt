package ru.enzolu.invest.storage.json

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.CorporateEvidence
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.ResearchReplay
import ru.enzolu.invest.domain.digest.TradeTrigger
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.review.ReviewArchiveState
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRunStatus

class DigestArchiveJsonTest {
    private val date = LocalDate.parse("2026-12-08")
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val account = DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, emptyList(), emptyList(), emptySet())
    private val sheet = FactSheet(date, now, listOf(account), emptyList(), emptyList(), emptySet(), emptyList(), null, false)
    private val archive = DigestArchive(sheet, null, Commentary.Absent(NoCommentary.DISABLED))

    @Test
    fun `archive versions differ only by presence of the local section`() {
        val legacy = Json.parseToJsonElement(DigestArchiveJson.encode(archive)).jsonObject
        val enabled = Json.parseToJsonElement(DigestArchiveJson.encode(archive.copy(facts = sheet.copy(corporate = emptyList())))).jsonObject

        legacy.getValue("schemaVersion").jsonPrimitive.content shouldBe "1"
        legacy.getValue("factSheet").jsonObject.containsKey("corporate") shouldBe false
        enabled.getValue("schemaVersion").jsonPrimitive.content shouldBe "2"
        enabled.getValue("factSheet").jsonObject.getValue("corporate").jsonArray.isEmpty() shouldBe true
        enabled.getValue("factSheet").jsonObject - "corporate" shouldBe legacy.getValue("factSheet").jsonObject
    }

    @Test
    fun `archive encodes check provenance and exact string-valued calculation inputs`() {
        val local = CorporateEvidence("A1", "H1", "TEST", "PAYMENT", date.plusDays(2), 61L, now,
            mapOf("perShare" to "10.000000001", "quantity" to "1", "estimatedAmount" to "10.000000001"), "Q * D")
        val encoded = DigestArchiveJson.encode(archive.copy(facts = sheet.copy(corporate = listOf(local))))
        val row = Json.parseToJsonElement(encoded).jsonObject.getValue("factSheet").jsonObject
            .getValue("corporate").jsonArray.single().jsonObject

        row.getValue("accountRef").jsonPrimitive.content shouldBe "A1"
        row.getValue("subject").jsonPrimitive.content shouldBe "H1"
        row.getValue("label").jsonPrimitive.content shouldBe "TEST"
        row.getValue("role").jsonPrimitive.content shouldBe "PAYMENT"
        row.getValue("date").jsonPrimitive.content shouldBe "2026-12-10"
        row.getValue("checkId").jsonPrimitive.content shouldBe "61"
        row.getValue("checkedAt").jsonPrimitive.content shouldBe "2026-12-08T16:15:00Z"
        row.getValue("formula").jsonPrimitive.content shouldBe "Q * D"
        val amount = row.getValue("values").jsonObject.getValue("perShare").jsonPrimitive
        amount.isString shouldBe true
        amount.content shouldBe "10.000000001"
        row.getValue("inputs").jsonArray.isEmpty() shouldBe true
    }

    @Test
    fun `archive stores bounded research replay metadata without raw source content`() {
        val replay = ResearchReplay(now, "fingerprint", listOf("Проверено локально"), setOf("F1"), setOf("F2"))
        val encoded = DigestArchiveJson.encode(archive.copy(researchReplay = replay))
        val root = Json.parseToJsonElement(encoded).jsonObject
        root.getValue("schemaVersion").jsonPrimitive.content shouldBe "3"
        val row = root.getValue("researchReplay").jsonObject
        row.getValue("capturedAt").jsonPrimitive.content shouldBe now.toString()
        row.getValue("inputFingerprint").jsonPrimitive.content shouldBe "fingerprint"
        row.getValue("lines").jsonArray.single().jsonPrimitive.content shouldBe "Проверено локально"
        DigestArchiveJson.researchReplay(encoded) shouldBe replay
        encoded.contains("https://") shouldBe false
    }

    @Test
    fun `archive keeps structured local run state for trigger replay`() {
        val uid = InstrumentUid("uid-1")
        val structured = archive.copy(
            reviewed = setOf(uid),
            instrumentUids = mapOf("I1" to uid),
            tradeTriggers = listOf(TradeTrigger(42, uid, now.plusSeconds(5))),
        )
        val root = Json.parseToJsonElement(DigestArchiveJson.encode(structured)).jsonObject
        root.getValue("schemaVersion").jsonPrimitive.content shouldBe "4"
        val state = root.getValue("runState").jsonObject
        state.getValue("reviewed").jsonArray.single().jsonPrimitive.content shouldBe "uid-1"
        state.getValue("instrumentUids").jsonObject.getValue("I1").jsonPrimitive.content shouldBe "uid-1"
        val trigger = state.getValue("tradeTriggers").jsonArray.single().jsonObject
        trigger.getValue("issuedRunId").jsonPrimitive.content shouldBe "42"
        trigger.getValue("confirmedAt").jsonPrimitive.content shouldBe "2026-12-08T16:15:05Z"
    }

    @Test
    fun `archive round trips durable review report`() {
        val report = ReviewArchiveState(
            runId = 41L,
            capturedAt = now,
            status = ReviewRunStatus.BLOCKED,
            coverage = ReviewCoverage.PARTIAL,
            evidence = listOf(ReviewEvidence("F1", ReviewEvidenceSource.MARKET, date, metric = "INDEX_CLOSE")),
            gaps = listOf("feed unavailable"),
            blockedReason = "provider failed",
            attempt = 2,
        )
        val encoded = DigestArchiveJson.encode(archive.copy(reviewReport = report))
        val root = Json.parseToJsonElement(encoded).jsonObject
        root.getValue("schemaVersion").jsonPrimitive.content shouldBe "5"
        root.getValue("reviewReport").jsonObject.getValue("runId").jsonPrimitive.content shouldBe "41"
        DigestArchiveJson.storedReview(encoded)?.report shouldBe report.report()
        val detailed = report.copy(blockedReason = "VALIDATION_FAILED", marketNewsEnabled = false, draftPolicy = true,
            validationFailure = ru.enzolu.invest.domain.review.ValidationFailure("UNKNOWN_FACT", "headline", 1))
        val current = DigestArchiveJson.encode(archive.copy(reviewReport = detailed))
        DigestArchiveJson.storedReview(current)?.report shouldBe detailed.report()
        DigestArchiveJson.storedReview(current.replace("UNKNOWN_FACT", "sensitive"))?.report?.validationFailure shouldBe null
    }

    @Test
    fun `review reminders are optional and readable without inventing legacy observations`() {
        val report = ReviewArchiveState(51, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED)
        val encoded = DigestArchiveJson.encode(archive.copy(reviewReport = report))
        val legacy = Json.parseToJsonElement(encoded).jsonObject
        val review = legacy.getValue("reviewReport").jsonObject
        val old = kotlinx.serialization.json.JsonObject(legacy + ("reviewReport" to kotlinx.serialization.json.JsonObject(review - "reminders")))
        DigestArchiveJson.storedReview(old.toString())?.report?.reminders shouldBe emptyList()
        val annotated = report.copy(reminders = listOf("Оферта через две недели"))
        val saved = DigestArchiveJson.encode(archive.copy(reviewReport = annotated))
        DigestArchiveJson.storedReview(saved)?.report shouldBe annotated.report()
    }

    @Test
    fun `validated commentary is recovered from v5 without inventing actions or exposing failed output`() {
        val report = ReviewArchiveState(51, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED)
        val point = ru.enzolu.invest.domain.digest.EvidenceStatement("Вывод [F1]", listOf("F1"))
        val watch = ru.enzolu.invest.domain.digest.WatchEntry("I1", point, point, point)
        val answer = Commentary.Valid(ru.enzolu.invest.domain.digest.DecisionSet(false,
            listOf(point), listOf(point), listOf(watch)))
        val saved = archive.copy(reviewReport = report, commentary = answer)
        val read = requireNotNull(DigestArchiveJson.storedReview(DigestArchiveJson.encode(saved))).report
        read.analysis?.headline shouldBe listOf(point)
        read.analysis?.changes shouldBe listOf(point)
        read.analysis?.watch shouldBe listOf(watch)
        read.decisions shouldBe emptyList()
        val blocked = saved.copy(reviewReport = report.copy(status = ReviewRunStatus.BLOCKED))
        DigestArchiveJson.storedReview(DigestArchiveJson.encode(blocked))?.report?.analysis shouldBe null
    }

}
