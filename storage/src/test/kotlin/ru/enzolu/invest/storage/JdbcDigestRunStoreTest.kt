package ru.enzolu.invest.storage

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.LockedDigestDate
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.review.ReviewArchiveState
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.storage.digest.JdbcDigestRunStore
import ru.enzolu.invest.storage.json.DigestArchiveJson

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
class JdbcDigestRunStoreTest @Autowired constructor(
    private val dataSource: DataSource,
    private val connectionDetails: JdbcConnectionDetails,
) {
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val date = LocalDate.of(2098, 1, 1).plusDays(nextDate.getAndIncrement() * 10L)

    private fun store() = JdbcDigestRunStore(dataSource) { openConnection() }

    private fun openConnection(): Connection = DriverManager.getConnection(
        connectionDetails.jdbcUrl, connectionDetails.username, connectionDetails.password,
    )

    private fun <T> external(block: (Connection) -> T): T = openConnection().use(block)

    @Test
    fun `local bond proof round trips and legacy terms remain unverified`() {
        val codec = ru.enzolu.invest.storage.json.TradeTermsJson
        val legacy = TradeTerms(4, 1, "A1", 1, 1, 1, "1100".toBigDecimal(), "1015".toBigDecimal(),
            "500".toBigDecimal(), "1015".toBigDecimal(), now, "RGBITR", "600".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, true)
        val valid = legacy.copy(bondQuote = BondQuoteBasis(InstrumentUid("bond"), "TEST", "TQOB", date,
            "100".toBigDecimal(), "1000".toBigDecimal(), "15".toBigDecimal(), "0.005".toBigDecimal(),
            date.plusDays(90)))
        codec.decode(codec.encode(legacy)).bondQuote shouldBe null
        codec.decode(codec.encode(valid)) shouldBe valid
    }

    @Test
    fun `official thesis is published only after final part is sent`() {
        val uid = InstrumentUid("thesis-publication-$date")
        val draft = RecommendationDraft(
            uid, "SYNTH", Advice.HOLD, InvestmentThesis(Stance.POSITIVE, "Бизнес устойчив", "Оценка приемлема", 120),
            date.plusDays(20), listOf("F1"), "Сохраняем", "Риск рынка", "Данные ограничены",
        )
        var runId = 0L
        store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            runId = run.id
            locked.rendered(run.id, archive().copy(recommendations = listOf(draft)), listOf("issue"))
            JdbcClient.create(dataSource).sql("select count(*) from thesis where instrument_uid = :uid")
                .param("uid", uid.value).query(Long::class.java).single() shouldBe 0
            locked.beginPart(run.id, 1, now)
            locked.confirmPart(run.id, 1, 200, now)
        }
        JdbcClient.create(dataSource).sql("select status, version, created_run_id from thesis where instrument_uid = :uid")
            .param("uid", uid.value).query { rs, _ -> Triple(rs.getString(1), rs.getInt(2), rs.getLong(3)) }.single() shouldBe
            Triple("ACTIVE", 1, runId)
    }

    @Test
    fun `review runs coexist with official run and publish recommendations without observations`() {
        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        val watch = WatchEntry(
            "I1",
            EvidenceStatement("Событие [F1]", listOf("F1")),
            EvidenceStatement("Данных недостаточно [F1]", listOf("F1")),
            EvidenceStatement("Проверить [F1]", listOf("F1")),
        )
        val commentary = Commentary.Valid(decision().copy(watch = listOf(watch)))
        val firstDraft = RecommendationDraft(
            InstrumentUid("review-first-$date"), "SYNTH1",
            Advice.WATCH, InvestmentThesis(Stance.NEUTRAL, "Проверяем", null, 30),
            date.plusDays(30), listOf("F1"), "Проверяем", "Риск", "Нужны данные",
        )
        val secondDraft = firstDraft.copy(uid = InstrumentUid("review-second-$date"), code = "SYNTH2")
        val reviewIds = requireNotNull(store().tryWithDate(date) { locked ->
            val first = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            locked.rendered(first.id, archive(commentary).copy(recommendations = listOf(firstDraft)), listOf("review-1"))
            locked.beginPart(first.id, 1, now)
            locked.confirmPart(first.id, 1, 200, now)
            val second = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now.plusSeconds(1), destination)
            locked.rendered(second.id, archive(commentary).copy(recommendations = listOf(secondDraft)), listOf("review-2"))
            locked.beginPart(second.id, 1, now.plusSeconds(1))
            locked.confirmPart(second.id, 1, 201, now.plusSeconds(1))
            val official = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now.plusSeconds(2), destination)
            listOf(first.id, second.id, official.id)
        })

        reviewIds shouldContainExactly reviewIds.sorted()
        history.issued(date, date).map { it.second.code } shouldContainExactly listOf("SYNTH1", "SYNTH2")
        JdbcClient.create(dataSource).sql("select count(*) from digest_observation where run_id in (:ids)")
            .param("ids", reviewIds.take(2)).query(Long::class.java).single() shouldBe 0
    }

    @Test
    fun `review report survives reopening the digest run store`() {
        val state = ReviewArchiveState(0L, now, ReviewRunStatus.BLOCKED, ReviewCoverage.PARTIAL,
            gaps = listOf("synthetic gap"), blockedReason = "VALIDATION_FAILED",
            validationFailure = ru.enzolu.invest.domain.review.ValidationFailure("HEADLINE_COUNT", "headline"))
        val runId = requireNotNull(store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            val persisted = state.copy(runId = run.id)
            locked.publishReview(run.id, archive().copy(reviewReport = persisted), now)
            run.id
        })

        store().reviewReport(runId)?.report shouldBe state.copy(runId = runId).report()
        store().latestReviewReport()?.report shouldBe state.copy(runId = runId).report()
    }

    @Test fun `assistant only reads first part of latest fully delivered official issue`() {
        val latest = JdbcLastIssue(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val day = LocalDate.of(2199, 1, 2)
        store().tryWithDate(day) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            locked.rendered(run.id, archive(), listOf("summary", "details"))
            locked.beginPart(run.id, 1, now)
            locked.confirmPart(run.id, 1, 100, now)
            (latest.firstPart()?.day == day) shouldBe false
            locked.beginPart(run.id, 2, now)
            locked.confirmPart(run.id, 2, 101, now)
        }
        store().tryWithDate(day.plusDays(1)) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive(), listOf("preview"))
            locked.beginPart(run.id, 1, now)
            locked.confirmPart(run.id, 1, 102, now)
        }
        latest.firstPart() shouldBe ru.enzolu.invest.domain.port.IssueExcerpt(day, "summary", true)
    }

    @Test
    fun `persisted preview research appears only after complete delivery`() {
        val day = LocalDate.of(2199, 2, 2)
        val replay = ResearchReplay(now, "fingerprint", listOf("local scan"), setOf("F1"), emptySet())
        store().tryWithDate(day) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive().copy(researchReplay = replay), listOf("preview"))
            locked.researchReplay() shouldBe null
            locked.beginPart(run.id, 1, now)
            locked.confirmPart(run.id, 1, 120, now)
            locked.researchReplay() shouldBe replay
            Unit
        }
    }

    @Test
    fun `official closure staging is atomic and only delivered closes affect history`() {
        val jdbc = JdbcClient.create(dataSource)
        val history = JdbcRecommendationHistory(jdbc)
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "201".toBigDecimal(),
            "249".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false)
        val rows = listOf("EXP", "INV", "PRICED", "UNPRICED").map { code ->
            RecommendationDraft(InstrumentUid("close-$date-$code"), code, Advice.BUY,
                InvestmentThesis(Stance.POSITIVE, "Рост", null, 90), date.plusDays(2), listOf("F1"),
                "Доходность", "Риск", "Нет оценки", trade = terms)
        }
        val id = requireNotNull(store().tryWithDate(date) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            it.rendered(run.id, archive().copy(recommendations = rows), listOf("issue"))
            it.beginPart(run.id, 1, now)
            it.confirmPart(run.id, 1, 101, now)
            run.id
        })
        val at = now.plusSeconds(3)
        val day = date.plusDays(3)
        val events = listOf(
            TradeClose(id, rows[0].uid, at, null, null, CloseReason.EXPIRED),
            TradeClose(id, rows[1].uid, at, null, null, CloseReason.INVALIDATED),
            TradeClose(id, rows[2].uid, at, "1".toBigDecimal(), "204".toBigDecimal()),
            TradeClose(id, rows[3].uid, at, "1".toBigDecimal(), null),
        )
        val closing = archive().copy(tradeCloses = events)
        val closure = requireNotNull(store().tryWithDate(day) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, at, destination)
            fun closeCount() = jdbc.sql("select count(*) from digest_trade_close where run_id = :run")
                .param("run", run.id).query(Int::class.java).single()
            shouldThrow<DataAccessException> { locked.rendered(run.id, closing, listOf("bad\u0000part")) }
            closeCount() shouldBe 0
            locked.parts(run.id) shouldBe emptyList()
            locked.runs().single().status shouldBe DigestRunStatus.RUNNING
            val unbound = events.last().copy(issuedRunId = Long.MAX_VALUE)
            shouldThrow<IllegalArgumentException> {
                locked.rendered(run.id, closing.copy(tradeCloses = events.take(1) + unbound), listOf("orphan"))
            }
            closeCount() shouldBe 0
            locked.runs().single().status shouldBe DigestRunStatus.RUNNING
            locked.rendered(run.id, closing, listOf("closed"))
            closeCount() shouldBe 4
            run.id
        })
        fun issued() = history.issuedDetailed(date, day).filter { it.runId == id }
        issued().count { it.closed } shouldBe 0
        store().tryWithDate(day) {
            it.beginPart(closure, 1, at)
            it.confirmPart(closure, 1, 102, at)
        }
        issued().count { it.closed } shouldBe 4
        issued().associate { it.draft.code to it.closeReason } shouldBe mapOf(
            "EXP" to CloseReason.EXPIRED, "INV" to CloseReason.INVALIDATED,
            "PRICED" to CloseReason.EXECUTED, "UNPRICED" to CloseReason.EXECUTED,
        )
        history.executedBuys(rows.map { it.uid }.toSet(), day).map { it.uid }.toSet() shouldBe
            setOf(rows[2].uid, rows[3].uid)
    }

    @Test
    fun `report resolves same day close revisions by event time then publishing run`() {
        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "201".toBigDecimal(),
            "249".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false)
        val uid = InstrumentUid("close-order-$date")
        val draft = RecommendationDraft(uid, "TEST", Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Рост", null, 90), date.plusDays(2), listOf("F1"),
            "Доходность", "Риск", "Нет оценки", trade = terms)
        val issued = requireNotNull(store().tryWithDate(date) {
            val run = it.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            it.publishReview(run.id, archive().copy(recommendations = listOf(draft)), now)
            run.id
        })
        val day = date.plusDays(3)
        requireNotNull(store().tryWithDate(day) { locked ->
            fun close(offset: Long, reason: CloseReason) {
                val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now.plusSeconds(5), destination)
                val event = TradeClose(issued, uid, now.plusSeconds(offset), null, null, reason)
                locked.publishReview(run.id, archive().copy(tradeCloses = listOf(event)), now.plusSeconds(5))
            }
            fun current() = history.issuedDetailed(date, day).single { it.runId == issued }.closeReason
            close(2, CloseReason.EXPIRED)
            close(1, CloseReason.INVALIDATED)
            current() shouldBe CloseReason.EXPIRED
            close(2, CloseReason.INVALIDATED)
            current() shouldBe CloseReason.INVALIDATED
            history.issuedDetailed(date, day.minusDays(1)).single { it.runId == issued }.closed shouldBe false
        })
    }

    @Test
    fun `malformed duplicate review rolls back before retry and leaves the same day official slot free`() {
        val uid = InstrumentUid("overlap-$date")
        val watch = RecommendationDraft(uid, "TEST", Advice.WATCH, InvestmentThesis(Stance.NEUTRAL, "Событие", null, 14),
            date.plusDays(4), listOf("F1"), "Оферта", "Риск", "Срок")
        val hold = watch.copy(action = Advice.HOLD, blocks = setOf("REVIEW_ACTION"))
        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        requireNotNull(store().tryWithDate(date) { locked ->
            val review = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            shouldThrow<IllegalArgumentException> {
                locked.publishReview(review.id, archive().copy(recommendations = listOf(watch, hold)), now)
            }
            locked.runs().single().status shouldBe DigestRunStatus.RUNNING
            history.issuedDetailed(date, date) shouldBe emptyList()
            locked.publishReview(review.id, archive().copy(recommendations = listOf(hold)), now)
            val official = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now.plusSeconds(5), destination)
            locked.rendered(official.id, archive().copy(recommendations = listOf(watch)), listOf("issue"))
            locked.beginPart(official.id, 1, now.plusSeconds(6))
            locked.confirmPart(official.id, 1, 202, now.plusSeconds(7))
            val rows = history.issuedDetailed(date, date)
            rows.associate { it.runId to it.draft } shouldBe mapOf(review.id to hold, official.id to watch)
        })
    }

    @Test
    fun `sandbox history keeps both timestamps of the exact sent official trigger and ignores review triggers`() {
        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        val issued = date.atTime(19, 0).atZone(java.time.ZoneId.of("Europe/Moscow")).toInstant()
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "200".toBigDecimal(),
            "300".toBigDecimal(), "200".toBigDecimal(), issued, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false,
            PriceLevels("190".toBigDecimal(), "200".toBigDecimal()))
        val drafts = listOf("FIRST", "SECOND").mapIndexed { index, code ->
            RecommendationDraft(InstrumentUid("trigger-$date-$code"), code, Advice.BUY,
                InvestmentThesis(Stance.POSITIVE, "Рост", null, 30), date.plusDays(5), listOf("F1"),
                "Тезис", "Риск", "Оценка", trade = terms.copy(ordinal = 4 + index))
        }
        val issueId = requireNotNull(store().tryWithDate(date) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, issued, destination)
            it.rendered(run.id, archive().copy(recommendations = drafts), listOf("issue"))
            it.beginPart(run.id, 1, issued)
            it.confirmPart(run.id, 1, 100, issued)
            run.id
        })
        val next = date.plusDays(1)
        val confirmed = issued.plusSeconds(86400)
        val published = confirmed.plusSeconds(6 * 3600)
        val trigger = TradeTrigger(issueId, drafts.first().uid, confirmed)
        val officialId = requireNotNull(store().tryWithDate(next) {
            val before = confirmed.minusSeconds(30)
            val review = it.start(DigestRunKind.REVIEW, DigestRole.REVIEW, before, destination)
            it.publishReview(review.id, archive().copy(tradeTriggers = listOf(trigger.copy(at = before))), before)
            val official = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, confirmed, destination)
            it.rendered(official.id, archive().copy(tradeTriggers = listOf(trigger)), listOf("trigger"))
            official.id
        })
        fun rows(through: LocalDate) = history.issuedDetailed(date, through).filter { it.runId == issueId }
            .associateBy { it.draft.code }
        val reviewed = rows(next).getValue("FIRST")
        reviewed.triggered shouldBe true
        reviewed.officialTriggeredAt shouldBe null
        reviewed.officialTriggerPublishedAt shouldBe null
        store().tryWithDate(next) {
            it.beginPart(officialId, 1, confirmed)
            it.confirmPart(officialId, 1, 101, published)
        }
        rows(next).getValue("FIRST").officialTriggeredAt shouldBe null
        val visible = rows(next.plusDays(1))
        visible.getValue("FIRST").officialTriggeredAt shouldBe confirmed
        visible.getValue("FIRST").officialTriggerPublishedAt shouldBe published
        visible.getValue("SECOND").officialTriggeredAt shouldBe null
        visible.getValue("SECOND").officialTriggerPublishedAt shouldBe null
    }

    @Test
    fun `sold out holdings remain trackable until an official settlement is delivered`() {
        val history = JdbcRecommendationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val uid = InstrumentUid("settlement-$date")
        val terms = TradeTerms(4, 1, "A1", 2, 1, 1, "500".toBigDecimal(), "199.92".toBigDecimal(),
            "249.92".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, true, false,
            ru.enzolu.invest.domain.digest.PriceLevels("200".toBigDecimal(), "210".toBigDecimal()))
        val draft = RecommendationDraft(uid, "SYNTH", Advice.SELL, InvestmentThesis(Stance.NEGATIVE, "Риск", null, 90),
            date.plusDays(2), listOf("F1"), "Лимит", "Возможен рост", "Нет оценки", trade = terms)
        val first = requireNotNull(store().tryWithDate(date) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            it.rendered(run.id, archive().copy(recommendations = listOf(draft)), listOf("issue"))
            it.beginPart(run.id, 1, now)
            it.confirmPart(run.id, 1, 100, now)
            run.id
        })
        val next = date.plusDays(1)
        fun open() = history.unsettled(next).singleOrNull { it.createdRunId == first }
        open()?.draft shouldBe draft
        val trigger = TradeTrigger(first, uid, now.plusSeconds(3))
        val review = TradeReview(first, uid, ReviewKind.UNCHANGED, "Сохраняем", listOf("F1"))
        val published = requireNotNull(store().tryWithDate(next) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now.plusSeconds(3), destination)
            it.rendered(run.id, archive().copy(tradeTriggers = listOf(trigger), tradeReviews = listOf(review)), listOf("trigger"))
            run.id
        })
        open()?.lastReviewedRunId shouldBe first
        open()?.triggeredAt shouldBe null
        store().tryWithDate(next) {
            it.beginPart(published, 1, now.plusSeconds(3))
            it.confirmPart(published, 1, 101, now.plusSeconds(4))
        }
        open()?.lastReviewedRunId shouldBe published
        open()?.createdRunId shouldBe first
        open()?.triggeredAt shouldBe trigger.at
        val last = next.plusDays(1)
        val close = TradeClose(first, uid, now.plusSeconds(5), "1".toBigDecimal(), "201".toBigDecimal())
        val issue = requireNotNull(store().tryWithDate(last) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now.plusSeconds(20), destination)
            it.rendered(run.id, archive().copy(tradeCloses = listOf(close)), listOf("review"))
            run.id
        })
        open()?.draft shouldBe draft
        store().tryWithDate(last) {
            it.beginPart(issue, 1, now.plusSeconds(21))
            it.confirmPart(issue, 1, 101, now.plusSeconds(22))
        }
        history.unsettled(last).none { it.createdRunId == first } shouldBe true
        history.latest(setOf(uid), date).single().draft shouldBe draft
        history.latest(setOf(uid), last) shouldBe emptyList()
    }

    @Test
    fun `delivered changes replace only linked terms and matching buys become visible after settlement`() {
        val history = JdbcRecommendationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val uid = InstrumentUid("revisions-$date")
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "201".toBigDecimal(),
            "249".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, true, false,
            onEvent = DividendSignal.RAISED, invalidateOn = DividendSignal.CUT)
        val draft = RecommendationDraft(uid, "SYNTH", Advice.BUY, InvestmentThesis(Stance.POSITIVE, "Рост", null, 90),
            date.plusDays(10), listOf("F1"), "Доходность", "Риск", "Нет оценки", trade = terms)
        fun issue(offset: Long, row: RecommendationDraft?, review: TradeReview? = null, close: TradeClose? = null,
                  sent: Boolean = true): Long = requireNotNull(store().tryWithDate(date.plusDays(offset)) {
            val run = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now.plusSeconds(offset), destination)
            it.rendered(run.id, archive().copy(recommendations = listOfNotNull(row), tradeReviews = listOfNotNull(review),
                tradeCloses = listOfNotNull(close)), listOf("one"))
            if (sent) {
                it.beginPart(run.id, 1, now.plusSeconds(offset))
                it.confirmPart(run.id, 1, 100, now.plusSeconds(offset))
            }
            run.id
        })
        val first = issue(0, draft)
        val update = TradeReview(first, uid, ReviewKind.MODIFIED, "Новые данные", listOf("F1"))
        val revised = draft.copy(validUntil = date.plusDays(9), trade = terms.copy(referenceRub = "210".toBigDecimal()))
        val second = issue(1, revised, update)
        val latest = history.unsettled(date.plusDays(1)).single { it.draft.uid == uid }
        latest.createdRunId shouldBe second
        latest.previousRunId shouldBe first
        latest.draft.trade shouldBe revised.trade
        val observation = JdbcObservationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
            .find(4, date.plusDays(1))
        observation?.reviewKind shouldBe ReviewKind.MODIFIED
        observation?.reviewReason?.text shouldBe "Новые данные"
        observation?.recommendation?.trade shouldBe revised.trade
        observation?.previousRecommendation?.trade shouldBe terms
        issue(2, null, update.copy(issuedRunId = second, kind = ReviewKind.CANCELLED))
        history.unsettled(date.plusDays(2)).none { it.draft.uid == uid } shouldBe true
        history.latest(setOf(uid), date.plusDays(2)) shouldBe emptyList()
        val third = issue(3, draft.copy(trade = terms.copy(onEvent = null, invalidateOn = null)))
        val close = TradeClose(third, uid, now.plusSeconds(4), "1".toBigDecimal(), "203".toBigDecimal())
        val settlement = issue(4, null, close = close, sent = false)
        history.executedBuys(setOf(uid), date.plusDays(4)) shouldBe emptyList()
        store().tryWithDate(date.plusDays(4)) {
            it.beginPart(settlement, 1, now.plusSeconds(5))
            it.confirmPart(settlement, 1, 101, now.plusSeconds(6))
        }
        history.executedBuys(setOf(uid), date.plusDays(4)) shouldBe listOf(ExecutedBuy(1L, uid, close.at, draft.reason))
    }

    @Test
    fun `official publication versions the thesis while blocked or undelivered changes preserve the last decision`() {
        val history = JdbcRecommendationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val uid = InstrumentUid("thesis-$date")
        val view = InvestmentThesis(Stance.NEUTRAL, "Стабильный спрос", null, 60)
        val initial = RecommendationDraft(uid, "SYNTH", Advice.WATCH, view, date.plusDays(90),
            listOf("F1"), "Ожидаем отчёт", "Возможен спад", "Нет оценки")
        fun issue(offset: Long, draft: RecommendationDraft?, role: DigestRole = DigestRole.OFFICIAL,
                  finish: Boolean = true): Long {
            val day = date.plusDays(offset)
            return checkNotNull(store().tryWithDate(day) { locked ->
                val run = locked.start(DigestRunKind.MANUAL, role, now.plusSeconds(offset * 86400), destination)
                val base = archive()
                locked.rendered(run.id, base.copy(facts = base.facts.copy(date = day),
                    recommendations = listOfNotNull(draft)), listOf("one", "two"))
                locked.beginPart(run.id, 1, now)
                locked.confirmPart(run.id, 1, 100, now)
                if (finish) {
                    locked.beginPart(run.id, 2, now)
                    locked.confirmPart(run.id, 2, 101, now)
                }
                run.id
            })
        }
        fun current() = history.latest(setOf(uid), date.plusDays(10)).singleOrNull()
        issue(0, initial, DigestRole.PREVIEW)
        current() shouldBe null
        val first = issue(0, initial, finish = false)
        current() shouldBe null
        store().tryWithDate(date) {
            it.beginPart(first, 2, now)
            it.confirmPart(first, 2, 101, now)
        }
        val original = checkNotNull(current())
        original.version shouldBe 1
        original.reviewBy shouldBe date.plusDays(15)
        original.createdRunId shouldBe first
        original.draft shouldBe initial
        val second = issue(1, initial)
        val repeated = checkNotNull(current())
        repeated.createdRunId shouldBe first
        repeated.lastReviewedRunId shouldBe second
        repeated.version shouldBe 1
        repeated.reviewBy shouldBe date.plusDays(16)
        val next = initial.copy(thesis = view.copy(stance = Stance.NEGATIVE), action = Advice.AVOID)
        issue(2, next.copy(blocks = setOf("STALE")))
        current() shouldBe repeated
        val third = issue(3, next)
        val changed = checkNotNull(current())
        changed.version shouldBe 2
        changed.createdRunId shouldBe third
        changed.previousRunId shouldBe first
        changed.reviewBy shouldBe date.plusDays(18)
        history.latest(setOf(uid), date.plusDays(2)).single() shouldBe repeated
        history.latest(setOf(uid), date.plusDays(90)).single().draft.action shouldBe Advice.AVOID
        history.latest(setOf(uid), date.plusDays(91)) shouldBe emptyList()
    }

    @Test
    fun `observation history follows delivered official UIDs even across recovery and ticker collisions`() {
        val history = JdbcObservationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val statement = EvidenceStatement("Проверить [F1]", listOf("F1"))
        val watch = WatchEntry("I1", statement, statement, statement)
        val base = archive(Commentary.Valid(decision().copy(watch = listOf(watch))))
        val uid = InstrumentUid("first-$date")
        fun stage(day: LocalDate, instrument: InstrumentUid, role: DigestRole = DigestRole.OFFICIAL): Long =
            checkNotNull(store().tryWithDate(day) { locked ->
                val run = locked.start(DigestRunKind.MANUAL, role, now, destination)
                locked.rendered(run.id, base.copy(facts = base.facts.copy(date = day),
                    instrumentUids = mapOf("I1" to instrument)), listOf("one", "two"))
                locked.beginPart(run.id, 1, now)
                locked.confirmPart(run.id, 1, 100, now)
                run.id
            })
        fun finish(day: LocalDate, id: Long) {
            store().tryWithDate(day) { locked ->
                locked.beginPart(id, 2, now)
                locked.confirmPart(id, 2, 101, now)
            }
        }
        finish(date, stage(date, uid, DigestRole.PREVIEW))
        val id = stage(date, uid)
        history.find(1, date) shouldBe null
        finish(date, id)
        val first = checkNotNull(history.find(1, date))
        first.entry shouldBe watch
        first.code shouldBe "SBER"
        first.facts shouldBe base.facts.facts
        first.previousDate shouldBe null
        history.find(2, date) shouldBe null
        val next = date.plusDays(1)
        finish(next, stage(next, InstrumentUid("other-$date")))
        checkNotNull(history.find(1, next)).previousDate shouldBe null
        val later = date.plusDays(2)
        finish(later, stage(later, uid))
        checkNotNull(history.find(1, later)).previousDate shouldBe date
    }

    @Test
    fun `date lock is session scoped nonblocking and released when callback throws`() {
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val holder = executor.submit {
                store().tryWithDate(date) {
                    acquired.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    error("release lock through callback failure")
                }
            }
            check(acquired.await(10, TimeUnit.SECONDS))

            store().tryWithDate(date) { error("same date lock must be busy") } shouldBe null
            store().tryWithDate(date.plusDays(1)) { "other date" } shouldBe "other date"

            release.countDown()
            shouldThrow<Exception> { holder.get(10, TimeUnit.SECONDS) }
            store().tryWithDate(date) { "reacquired" } shouldBe "reacquired"
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `official uniqueness survives direct inserts and failed run releases official slot`() {
        store().tryWithDate(date) { locked ->
            val first = locked.start(DigestRunKind.SCHEDULED, DigestRole.OFFICIAL, now, destination)
            external { connection ->
                shouldThrow<SQLException> {
                    connection.prepareStatement(
                        """insert into digest_run (run_date, kind, role, status, started_at, destination)
                            values (?, 'SCHEDULED', 'OFFICIAL', 'RUNNING', ?, ?)""",
                    ).use { statement ->
                        statement.setObject(1, date)
                        statement.setObject(2, now.atOffset(java.time.ZoneOffset.UTC))
                        statement.setString(3, destination)
                        statement.executeUpdate()
                    }
                }
            }

            locked.failBeforeRender(first.id, now)
            val replacement = locked.start(DigestRunKind.SCHEDULED, DigestRole.OFFICIAL, now, destination)
            replacement.id shouldBe (first.id + 2)

            locked.claimManualRequest(receipt) shouldBe true
        }

        store().tryWithDate(date.plusDays(2)) { locked ->
            locked.claimManualRequest(receipt) shouldBe false
        }
    }

    @Test
    fun `only fully delivered official research counts across recovery and as of the requested date`() {
        val uid = InstrumentUid("held-$date")
        val other = InstrumentUid("other-$date")
        val history = JdbcResearchHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val id = checkNotNull(store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            locked.rendered(run.id, archive().copy(reviewed = setOf(uid, other)), listOf("one", "two"))
            locked.beginPart(run.id, 1, now)
            locked.confirmPart(run.id, 1, 100, now)
            run.id
        })
        history.latest(setOf(uid), date) shouldBe emptyMap()
        store().tryWithDate(date) { locked ->
            locked.beginPart(id, 2, now)
            locked.confirmPart(id, 2, 101, now)
            val preview = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(preview.id, archive().copy(reviewed = setOf(InstrumentUid("preview-$date"))), listOf("preview"))
            locked.beginPart(preview.id, 1, now)
            locked.confirmPart(preview.id, 1, 102, now)
        }
        history.latest(setOf(uid), date.minusDays(1)) shouldBe emptyMap()
        history.latest(setOf(uid, InstrumentUid("preview-$date")), date) shouldBe mapOf(uid to date)
    }

    @Test
    fun `confirmed first part survives reopening and last confirmation atomically marks run sent`() {
        val id = checkNotNull(store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            locked.rendered(run.id, archive(), listOf("one", "two"))
            assertCommitted(run.id, "RENDERED", "PENDING")
            locked.beginPart(run.id, 1, now)
            locked.runs().single().firstAttemptAt shouldBe now
            assertCommitted(run.id, "RENDERED", "IN_FLIGHT")
            locked.confirmPart(run.id, 1, 100, now)
            assertCommitted(run.id, "RENDERED", "SENT")
            run.id
        })

        val reopened = store()
        reopened.tryWithDate(date) { locked ->
            locked.parts(id).map { it.messageId } shouldContainExactly listOf(100L, null)
            locked.parts(id).map { it.status } shouldContainExactly listOf(PartStatus.SENT, PartStatus.PENDING)
            locked.beginPart(id, 2, now)
            locked.confirmPart(id, 2, 101, now)
            locked.runs().single().status shouldBe DigestRunStatus.SENT
            locked.parts(id).map { it.messageId } shouldContainExactly listOf(100L, 101L)
            assertCommittedSent(id)
        }
    }

    @Test
    fun `malformed render and rejected conditional transitions leave no partial mutation`() {
        val current = store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            shouldThrow<IllegalArgumentException> { locked.rendered(run.id, archive(), listOf("valid", "")) }
            shouldThrow<DataAccessException> { locked.rendered(run.id, archive(), listOf("valid", "bad\u0000html")) }
            locked.runs().single().status shouldBe DigestRunStatus.RUNNING
            locked.parts(run.id) shouldBe emptyList()

            locked.rendered(run.id, archive(), listOf("one", "two"))
            shouldThrow<IllegalStateException> {
                locked.failDelivery(run.id, 2, DeliveryFailure.REJECTED, now)
            }
            locked.runs().single().status shouldBe DigestRunStatus.RENDERED
            shouldThrow<IllegalStateException> { locked.beginPart(run.id, 2, now) }
            locked.runs().single().firstAttemptAt shouldBe null
            locked.parts(run.id).map { it.status } shouldContainExactly listOf(PartStatus.PENDING, PartStatus.PENDING)

            locked.beginPart(run.id, 1, now)
            shouldThrow<IllegalStateException> { locked.beginPart(run.id, 1, now) }
            locked.parts(run.id).map { it.status } shouldContainExactly listOf(PartStatus.IN_FLIGHT, PartStatus.PENDING)
            run.id
        }

        val foreignId = checkNotNull(store().tryWithDate(date.plusDays(1)) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive(), listOf("foreign"))
            run.id
        })
        store().tryWithDate(date) { locked ->
            shouldThrow<IllegalStateException> { locked.beginPart(foreignId, 1, now) }
            locked.runs().single().id shouldBe current
            locked.parts(checkNotNull(current)).map { it.status } shouldContainExactly listOf(PartStatus.IN_FLIGHT, PartStatus.PENDING)
        }
        store().tryWithDate(date.plusDays(1)) { locked ->
            locked.runs().single().status shouldBe DigestRunStatus.RENDERED
            locked.parts(foreignId).single().status shouldBe PartStatus.PENDING
        }
    }

    @Test
    fun `defer respects due time and unknown and permanent failure are terminal`() {
        val deferredId = checkNotNull(store().tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive(), listOf("retry"))
            locked.beginPart(run.id, 1, now)
            locked.deferPart(run.id, 1, now.plusSeconds(60))
            locked.parts(run.id).single().notBefore shouldBe now.plusSeconds(60)
            shouldThrow<IllegalStateException> { locked.beginPart(run.id, 1, now) }
            locked.beginPart(run.id, 1, now.plusSeconds(60))
            run.id
        })
        store().tryWithDate(date) { locked ->
            locked.unknownPart(deferredId, 1, now.plusSeconds(61))
            locked.runs().single().status shouldBe DigestRunStatus.DELIVERY_UNKNOWN
            locked.parts(deferredId).single().status shouldBe PartStatus.UNKNOWN
        }

        val failedId = checkNotNull(store().tryWithDate(date.plusDays(1)) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive(), listOf("reject"))
            locked.failDelivery(run.id, 1, DeliveryFailure.REJECTED, now)
            locked.runs().single().status shouldBe DigestRunStatus.DELIVERY_FAILED
            locked.parts(run.id).single().status shouldBe PartStatus.FAILED
            run.id
        })
        store().tryWithDate(date.plusDays(1)) { locked ->
            locked.runs().single().id shouldBe failedId
        }
    }

    @Test
    fun `in-flight state survives reopening and stale writer cannot reconnect after session closes`() {
        val opened = AtomicInteger()
        val stale = AtomicReference<LockedDigestDate>()
        val trackedStore = JdbcDigestRunStore(dataSource) {
            opened.incrementAndGet()
            openConnection().also { /* retain physical session count, not its credentials */ }
        }
        val runId = checkNotNull(trackedStore.tryWithDate(date) { locked ->
            stale.set(locked)
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, now, destination)
            locked.rendered(run.id, archive(), listOf("one"))
            locked.beginPart(run.id, 1, now)
            run.id
        })
        opened.get() shouldBe 1

        shouldThrow<Exception> { stale.get().confirmPart(runId, 1, 200, now) }
        opened.get() shouldBe 1
        checkNotNull(store().tryWithDate(date) { locked ->
            locked.runs().single().status shouldBe DigestRunStatus.RENDERED
            locked.parts(runId).single().status shouldBe PartStatus.IN_FLIGHT
            locked.parts(runId).single().messageId shouldBe null
            Unit
        })
    }

    @Test
    fun `archive JSON includes typed facts and validated commentary without broker identifiers`() {
        val encoded = DigestArchiveJson.encode(archive())
        val root = kotlinx.serialization.json.Json.parseToJsonElement(encoded).jsonObject
        root["schemaVersion"]!!.jsonPrimitive.content shouldBe "1"
        val fact = root["factSheet"]!!.jsonObject["facts"]!!.let { it as kotlinx.serialization.json.JsonArray }.first().jsonObject
        fact["value"]!!.jsonObject["amount"]!!.jsonPrimitive.content shouldBe "1234.50"
        fact["value"]!!.jsonObject["currency"]!!.jsonPrimitive.content shouldBe "RUB"
        fact["date"]!!.jsonPrimitive.content shouldBe date.toString()
        val account = (root.getValue("factSheet").jsonObject.getValue("accounts") as kotlinx.serialization.json.JsonArray).single().jsonObject
        val holding = (account.getValue("holdings") as kotlinx.serialization.json.JsonArray).single().jsonObject
        holding.getValue("displayValue").jsonObject.getValue("amount").jsonPrimitive.content shouldBe "1000.000000000"
        holding.containsKey("displayAccrued") shouldBe false
        root["commentary"]!!.jsonObject["decision"]!!.jsonObject
            .getValue("headline").toString().contains("[F1]") shouldBe true
        encoded.contains("brokerAccountId") shouldBe false

        val fallback = DigestArchiveJson.encode(archive(Commentary.Absent(NoCommentary.DATA_OR_POLICY)))
        val commentary = kotlinx.serialization.json.Json.parseToJsonElement(fallback).jsonObject.getValue("commentary").jsonObject
        commentary.getValue("reason").jsonPrimitive.content shouldBe "DATA_OR_POLICY"
        commentary.containsKey("decision") shouldBe false
        fallback.contains("brokerAccountId") shouldBe false
    }

    private fun assertCommittedSent(runId: Long) = external { connection ->
        connection.prepareStatement("select status from digest_run where id = ? and run_date = ?").use { statement ->
            statement.setLong(1, runId)
            statement.setObject(2, date)
            statement.executeQuery().use { result ->
                check(result.next())
                result.getString(1) shouldBe "SENT"
            }
        }
        connection.prepareStatement(
            "select status, message_id from digest_message_part where run_id = ? order by ordinal",
        ).use { statement ->
            statement.setLong(1, runId)
            statement.executeQuery().use { result ->
                check(result.next())
                result.getString(1) shouldBe "SENT"
                result.getLong(2) shouldBe 100L
                check(result.next())
                result.getString(1) shouldBe "SENT"
                result.getLong(2) shouldBe 101L
                check(!result.next())
            }
        }
    }

    private fun assertCommitted(runId: Long, runStatus: String, partStatus: String) = external { connection ->
        connection.prepareStatement("select status from digest_run where id = ? and run_date = ?").use { statement ->
            statement.setLong(1, runId)
            statement.setObject(2, date)
            statement.executeQuery().use { result ->
                check(result.next())
                result.getString(1) shouldBe runStatus
            }
        }
        connection.prepareStatement("select status from digest_message_part where run_id = ? order by ordinal").use { statement ->
            statement.setLong(1, runId)
            statement.executeQuery().use { result ->
                check(result.next())
                result.getString(1) shouldBe partStatus
            }
        }
    }

    private fun archive(commentary: Commentary = Commentary.Valid(decision())): DigestArchive {
        val fact = Fact(
            "F1", FactMetric.TOTAL,
            FactValue.Decimal(java.math.BigDecimal("1234.50"), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, date, observedAt = now, accountRef = "A1",
        )
        val account = DigestAccount(
            "A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"),
            listOf(DigestHolding("I1", "Instrument", listOf("F1"),
                displayValue = ru.enzolu.invest.domain.money.Money.of("1000", CurrencyCode.RUB))), emptySet(),
        )
        val sheet = FactSheet(
            date, now, listOf(account), listOf(DigestInstrument("I1", "SBER", "Sberbank")), listOf(fact),
            emptySet(), emptyList(), PolicyStatus.DRAFT, true,
        )
        return DigestArchive(sheet, DIGEST_PROMPT_VERSION, commentary)
    }

    private fun decision() = DecisionSet(
        noMaterialChange = false,
        headline = listOf(EvidenceStatement("Изменение [F1]", listOf("F1"))),
        changes = emptyList(),
        watch = emptyList(),
    )

    @Test
    fun `review evidence cannot be replaced by an official fact with the same ordinal and day`() {
        val history = JdbcObservationHistory(JdbcClient.create(dataSource))
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "200".toBigDecimal(),
            "300".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false)
        val uid = InstrumentUid("scoped-$date")
        val draft = RecommendationDraft(uid, "SBER", Advice.BUY, InvestmentThesis(Stance.POSITIVE, "Test", null, 30),
            date.plusDays(2), listOf("F1"), "Thesis", "Risk", "Estimate", trade = terms)
        val first = archive().copy(recommendations = listOf(draft), instrumentUids = mapOf("I1" to uid))
        val other = first.facts.facts.single().copy(value =
            FactValue.Decimal("9876.54".toBigDecimal(), FactUnit.MONEY, CurrencyCode.RUB))
        val runs = requireNotNull(store().tryWithDate(date) {
            val review = it.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            it.publishReview(review.id, first, now)
            val official = it.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            it.rendered(official.id, first.copy(facts = first.facts.copy(facts = listOf(other))), listOf("test"))
            it.beginPart(official.id, 1, now)
            it.confirmPart(official.id, 1, 100, now)
            review.id to official.id
        })
        fun find(id: Long, key: InstrumentUid) =
            history.forRecommendation(ru.enzolu.invest.domain.port.RecommendationKey(id, key))
        find(runs.first, uid)?.facts?.single()?.value shouldBe first.facts.facts.single().value
        find(runs.second, uid)?.facts?.single()?.value shouldBe other.value
        find(runs.first, InstrumentUid("other")) shouldBe null
        history.find(4, date)?.facts?.single()?.value shouldBe other.value

        val jdbc = JdbcClient.create(dataSource)
        val rows = JdbcRecommendationHistory(jdbc)
        val mismatched = first.copy(instrumentUids = mapOf("I1" to InstrumentUid("wrong")))
        val unbound = requireNotNull(store().tryWithDate(date) {
            val review = it.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            it.publishReview(review.id, mismatched, now)
            review.id
        })
        find(unbound, uid) shouldBe null
        val midnight = date.plusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Moscow")).toInstant()
        jdbc.sql("update digest_run set finished_at = :at where id = :id")
            .param("id", runs.second).param("at", java.sql.Timestamp.from(midnight)).update()
        rows.issuedDetailed(date, date).map { it.runId }.toSet() shouldBe setOf(runs.first, unbound)
        val both = rows.issuedDetailed(date, date.plusDays(1))
        both.single { it.runId == runs.second }.previousRunId shouldBe runs.first
        both.filter { it.official }.map { it.runId } shouldBe listOf(runs.second)
    }

    @Test
    fun `a watch may cite peer facts only inside its own verified review and account`() {
        val history = JdbcObservationHistory(JdbcClient.create(dataSource))
        val first = archive().facts
        val uid = InstrumentUid("local-target")
        val peer = InstrumentUid("local-peer")
        val primary = first.facts.single().copy(id = "F2", instrumentRef = "I1", metric = FactMetric.MARKET_VALUE)
        val other = primary.copy(id = "F3", instrumentRef = "I2")
        val secondAccount = first.accounts.single().copy(ref = "A2", holdings = emptyList(), factIds = emptyList())
        val sheet = first.copy(instruments = first.instruments + DigestInstrument("I2", "PEER", "Other"),
            accounts = first.accounts + secondAccount, facts = first.facts + primary + other)
        val decision = ReviewDecision(ru.enzolu.invest.domain.review.ReviewAction.WATCH, "A1", "I1",
            reason = EvidenceStatement("Наблюдаем за бумагой", listOf("F2", "F3")),
            counterArgument = EvidenceStatement("Сравним с портфелем", listOf("F1")),
            uncertainty = EvidenceStatement("Ждём отчёт", listOf("F2")))
        val draft = RecommendationDraft(uid, "SBER", Advice.WATCH,
            InvestmentThesis(Stance.NEUTRAL, decision.reason.text, null, 30), date.plusDays(30),
            listOf("F2", "F3", "F1"), decision.reason.text, decision.counterArgument.text, decision.uncertainty.text,
            setOf("REVIEW_ACTION"))
        val ids = mapOf("I1" to uid, "I2" to peer)
        fun checkCase(facts: FactSheet = sheet, bindings: Map<String, InstrumentUid> = ids,
            rows: List<ReviewDecision> = listOf(decision), wrongRun: Boolean = false,
            item: RecommendationDraft = draft, official: Boolean = false): List<String>? {
            val id = requireNotNull(store().tryWithDate(date) { locked ->
                val run = if (official) locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
                    else locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
                val report = ReviewArchiveState(if (wrongRun) -1 else run.id, now, ReviewRunStatus.SUCCEEDED,
                    ReviewCoverage.VERIFIED, decisions = rows)
                val bundle = archive(Commentary.Valid(decision().copy(review = rows))).copy(facts = facts,
                    recommendations = listOf(item), instrumentUids = bindings, reviewReport = report)
                if (official) {
                    locked.rendered(run.id, bundle, listOf("issue"))
                    locked.beginPart(run.id, 1, now)
                    locked.confirmPart(run.id, 1, 123, now)
                } else locked.publishReview(run.id, bundle, now)
                run.id
            })
            return history.forRecommendation(ru.enzolu.invest.domain.port.RecommendationKey(id, uid))?.facts?.map { it.id }
        }
        checkCase() shouldBe listOf("F2")
        val calculated = primary.copy(source = FactSource.CALC, formula = "value", inputs = listOf("F4"))
        val input = other.copy(id = "F4", metric = FactMetric.INPUT_PRICE)
        val withInputs = first.facts + calculated + other
        checkCase(facts = sheet.copy(facts = withInputs + input)) shouldBe listOf("F2")
        checkCase(facts = sheet.copy(facts = withInputs + input.copy(accountRef = "A2"))) shouldBe null
        checkCase(facts = sheet.copy(instruments = sheet.instruments + DigestInstrument("I3", "MISSING", "Third"),
            facts = withInputs + input.copy(instrumentRef = "I3"))) shouldBe null
        checkCase(facts = sheet.copy(facts = first.facts + primary + other.copy(metric = FactMetric.INPUT_PRICE))) shouldBe null
        checkCase(facts = sheet.copy(facts = first.facts + primary.copy(instrumentRef = null) + other)) shouldBe null
        checkCase(bindings = ids - "I2") shouldBe null
        checkCase(bindings = ids + ("I3" to peer)) shouldBe null
        checkCase(wrongRun = true) shouldBe null
        checkCase(rows = listOf(decision, decision)) shouldBe null
        checkCase(rows = listOf(decision.copy(accountRef = "A2"))) shouldBe null
        checkCase(rows = listOf(decision.copy(reason = decision.reason.copy(evidence = listOf("F2"))))) shouldBe null
        checkCase(facts = sheet.copy(facts = first.facts + primary + other.copy(accountRef = "A2"))) shouldBe null
        checkCase(facts = sheet.copy(facts = first.facts + other)) shouldBe null
        checkCase(item = draft.copy(action = Advice.HOLD)) shouldBe null
        checkCase(item = draft.copy(blocks = setOf("POLICY"))) shouldBe null
        checkCase(official = true) shouldBe null
    }

    @Test
    fun `legacy watch needs one verifiable account and exposes no calculation inputs`() {
        val sheet = archive().facts
        val uid = InstrumentUid("legacy-target")
        val draft = RecommendationDraft(uid, "SBER", Advice.WATCH, InvestmentThesis(Stance.NEUTRAL, "Test", null, 30),
            date.plusDays(2), listOf("F2"), "Thesis", "Risk", "Estimate", setOf("REVIEW_ACTION"))
        val primary = sheet.facts.single().copy(id = "F2", metric = FactMetric.MARKET_VALUE, instrumentRef = "I1",
            source = FactSource.CALC, formula = "value", inputs = listOf("F3"))
        val input = sheet.facts.single().copy(id = "F3", metric = FactMetric.INPUT_PRICE, instrumentRef = "I1")
        fun read(second: Boolean) = DigestArchiveJson.recommendationEvidence(
            DigestArchiveJson.encode(archive().copy(
                instrumentUids = mapOf("I1" to uid), recommendations = listOf(draft),
                facts = sheet.copy(
                    accounts = if (second) sheet.accounts + sheet.accounts.single().copy(ref = "A2",
                        holdings = emptyList(), factIds = emptyList()) else sheet.accounts,
                    facts = sheet.facts + primary + if (second) input.copy(accountRef = "A2") else input,
                ),
            )), date, draft, reviewRunId = 1,
        )
        read(true) shouldBe null
        read(false)?.facts?.map { it.id } shouldBe listOf("F2")
    }

    @Test
    fun `same-day fill needs a previously delivered recommendation and its own archived candidate facts`() {
        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        val facts = JdbcObservationHistory(JdbcClient.create(dataSource))
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, "500".toBigDecimal(), "200".toBigDecimal(),
            "300".toBigDecimal(), "200".toBigDecimal(), now, "MCFTR", "4000".toBigDecimal(),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false)
        val uid = InstrumentUid("outside-$date")
        val draft = RecommendationDraft(uid, "CAND", Advice.BUY, InvestmentThesis(Stance.POSITIVE, "Test", null, 30),
            date.plusDays(2), listOf("F900001"), "Thesis", "Risk", "Estimate", trade = terms)
        val sheet = archive().facts
        val extra = sheet.facts.single().copy(id = "F900001", instrumentRef = "CAND_1")
        val issue = archive().copy(facts = sheet.copy(
            instruments = sheet.instruments + DigestInstrument("CAND_1", "CAND", "Test"),
            facts = sheet.facts + extra,
        ), instrumentUids = mapOf("CAND_1" to uid), recommendations = listOf(draft))
        requireNotNull(store().tryWithDate(date) { locked ->
            val first = locked.start(DigestRunKind.MANUAL, DigestRole.OFFICIAL, now, destination)
            locked.rendered(first.id, issue, listOf("test"))
            locked.beginPart(first.id, 1, now)
            locked.confirmPart(first.id, 1, 100, now.plusSeconds(1))
            val review = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now.plusSeconds(5), destination)
            fun fill(at: Instant) = archive().copy(tradeCloses = listOf(
                TradeClose(first.id, uid, at, java.math.BigDecimal.ONE, "200".toBigDecimal(), CloseReason.EXECUTED),
            ))
            shouldThrow<IllegalArgumentException> { locked.publishReview(review.id, fill(now), now.plusSeconds(6)) }
            locked.publishReview(review.id, fill(now.plusSeconds(3)), now.plusSeconds(6))
            val watch = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now.plusSeconds(7), destination)
            locked.publishReview(watch.id, issue.copy(recommendations = listOf(draft.copy(
                action = Advice.WATCH, trade = null, blocks = setOf("REVIEW_ACTION")))), now.plusSeconds(8))
            for (id in listOf(first.id, watch.id)) {
                facts.forRecommendation(ru.enzolu.invest.domain.port.RecommendationKey(id, uid))?.facts?.single()?.id shouldBe "F900001"
            }
            history.issuedDetailed(date, date).single { it.runId == first.id }.closeReason shouldBe CloseReason.EXECUTED
            Unit
        })
    }

    private val destination = "a".repeat(64)
    private val receipt = "b".repeat(64)

    companion object {
        private val nextDate = AtomicInteger()
    }
}
