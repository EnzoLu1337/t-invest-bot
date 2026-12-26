package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.digest.check.ReviewCheckBinding
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.Clock
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.telegram.api.Markup

class ReviewCommandTest {
    @Test
    fun `latest shows escaped analysis without actions or a new model call`() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        val point = EvidenceStatement("Риск <выше> [F1]", listOf("F1"))
        val observation = ru.enzolu.invest.domain.digest.WatchEntry("I1", point, point, point)
        val report = PortfolioReviewReport(11, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED,
            reminders = listOf("Оферта <TEST>"),
            analysis = ru.enzolu.invest.domain.review.ReviewAnalysis(listOf(point), listOf(point), listOf(observation)))
        val command = ReviewCommand({ error("paid call") }, Clock.fixed(now, java.time.ZoneOffset.UTC), { report })
        val reply = command.reply("latest")
        reply.html shouldContain "Выводы"
        reply.html shouldContain "Что проверить по облигациям"
        reply.html shouldContain "Оферта &lt;TEST&gt;"
        reply.html shouldContain "Изменения"
        reply.html shouldContain "На что смотреть"
        reply.html shouldContain "Риск &lt;выше&gt;"
        reply.html shouldNotContain "/check"
        reply.html shouldNotContain "прошедших локальную проверку, нет"
        reply.markup shouldBe null
        command.run("latest") shouldBe reply.html
        reply.html shouldContain "Сведения о лентах не сохранены"
        val scoped = report.copy(news = ru.enzolu.invest.domain.review.ReviewNews(
            ru.enzolu.invest.domain.review.FeedState.RECENT, ru.enzolu.invest.domain.review.FeedState.UNAVAILABLE),
            candidatesRequested = true)
        val message = ReviewCommand({ scoped }, Clock.fixed(now, java.time.ZoneOffset.UTC)).run("news candidates")
        message shouldContain "Новых кандидатов нет"
        message shouldContain "ЦБ — недоступна"
        message shouldContain "Рыночные показатели проверены"
    }

    @Test
    fun `review coverage uses candidate evidence when report evidence is empty`() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        val evidence = ru.enzolu.invest.domain.review.ReviewEvidence(
            "F9", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
            now.atZone(java.time.ZoneOffset.UTC).toLocalDate(), accountRef = "A1", instrumentRef = "I1", metric = "SCREEN_SCORE",
            coverage = ReviewCoverage.PARTIAL,
        )
        val report = PortfolioReviewReport(
            11L, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.PARTIAL,
            candidates = listOf(ru.enzolu.invest.domain.review.ReviewCandidate(
                "I1", "SBER", "A1", false, listOf(evidence), ReviewCoverage.PARTIAL,
            )),
            decisions = listOf(ReviewDecision(
                ReviewAction.WATCH, "A1", "I1",
                reason = EvidenceStatement("Наблюдать [F9]", listOf("F9")),
                counterArgument = EvidenceStatement("Покрытие неполное [F9]", listOf("F9")),
                uncertainty = EvidenceStatement("Проверить цену [F9]", listOf("F9")),
            )),
        )

        val result = ReviewCommand(
            start = { report },
            clock = Clock.fixed(now, java.time.ZoneOffset.UTC),
        ).run("news")

        result shouldContain "Доказательства: частичные"
        result shouldContain "Наблюдать · SBER"
        val duplicate = report.candidates.single().copy(accountRef = "A2",
            evidence = listOf(evidence.copy(id = "F10", accountRef = "A2")))
        val expanded = report.copy(candidatesRequested = true, candidates = report.candidates + duplicate)
        expanded.display.selection shouldBe "Новых кандидатов — 1"
    }

    @Test
    fun `latest shows missing local coverage once and never requests another review`() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        val evidence = ru.enzolu.invest.domain.review.ReviewEvidence(
            "F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.PORTFOLIO,
            now.atZone(java.time.ZoneOffset.UTC).toLocalDate(), "A1", "I1", "MARKET_VALUE")
        val candidate = ru.enzolu.invest.domain.review.ReviewCandidate(
            "I1", "TEST@A&B", "A1", true, listOf(evidence), ReviewCoverage.VERIFIED)
        val point = EvidenceStatement("Наблюдаем [F1]", listOf("F1"))
        val watch = ReviewDecision(ReviewAction.WATCH, "A1", "I1", reason = point,
            counterArgument = point, uncertainty = point)
        val report = PortfolioReviewReport(11, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED,
            candidates = listOf(candidate), decisions = listOf(watch), tradeAssessment = listOf("Только наблюдения."))
        val command = ReviewCommand({ error("paid call") }, Clock.fixed(now, java.time.ZoneOffset.UTC), { report })
        val reply = command.reply("latest")
        reply.html shouldContain "Наблюдать · TEST@A&amp;B"
        val notice = "TEST@A&amp;B · A1 · в архиве нет оценки условий покупки и продажи."
        reply.html.lines().count { it == notice } shouldBe 1
        reply.html shouldNotContain "TEST@A&B"
        reply.html shouldNotContain "/check"
        reply.markup shouldBe null
    }

    @Test
    fun `check buttons keep same instrument candidates per account`() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        fun candidate(account: String, evidenceId: String) = ru.enzolu.invest.domain.review.ReviewCandidate(
            "I1", "SBER", account, true,
            listOf(ru.enzolu.invest.domain.review.ReviewEvidence(
                evidenceId, ru.enzolu.invest.domain.review.ReviewEvidenceSource.PORTFOLIO,
                now.atZone(java.time.ZoneOffset.UTC).toLocalDate(), accountRef = account, instrumentRef = "I1", metric = "MARKET_VALUE",
            )), ReviewCoverage.VERIFIED,
            attributes = mapOf("proposedLots" to if (account == "A1") "3" else "1", "checkPrice" to "101.25"),
        )
        fun decision(account: String, evidenceId: String) = ReviewDecision(
            ReviewAction.SELL, account, "I1",
            reason = EvidenceStatement("Причина [$evidenceId]", listOf(evidenceId)),
            counterArgument = EvidenceStatement("Риск [$evidenceId]", listOf(evidenceId)),
            uncertainty = EvidenceStatement("Проверить [$evidenceId]", listOf(evidenceId)),
        )
        val report = PortfolioReviewReport(
            10L, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED,
            candidates = listOf(candidate("A1", "F1"), candidate("A2", "F2")),
            decisions = listOf(decision("A1", "F1"), decision("A2", "F2")),
        )
        val command = ReviewCommand(
            start = { report },
            clock = Clock.fixed(now, java.time.ZoneOffset.UTC),
            accountResolver = { _, ref, instrument -> binding("broker-${ref.removePrefix("A")}", instrument) },
        )

        val buttons = ((command.reply("news").markup as Markup.Inline).rows.flatten())
        buttons.size shouldBe 2
        val requests = buttons.map { command.checkRequest(it.data)!! }
        requests.map { it.expectedAccount } shouldBe listOf("broker-1", "broker-2")
        requests.map { it.lots } shouldBe listOf(3, 1)
        requests.first().price?.toPlainString() shouldBe "101.25"
    }

    @Test
    fun `review renders coverage and local check handoff without order language`() {
        val command = ReviewCommand({ request ->
            request.includeMarketNews shouldBe true
            PortfolioReviewReport(
                1L, request.capturedAt, ReviewRunStatus.SUCCEEDED, ReviewCoverage.PARTIAL,
                evidence = listOf(ru.enzolu.invest.domain.review.ReviewEvidence(
                    "F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
                    request.capturedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate(),
                    accountRef = "A1", instrumentRef = "CAND_1", metric = "PE_RATIO", coverage = ReviewCoverage.PARTIAL,
                )),
                decisions = listOf(ReviewDecision(
                    ReviewAction.BUY, "A1", "CAND_1", reason = EvidenceStatement("Причина [F1]", listOf("F1")),
                    counterArgument = EvidenceStatement("Риск [F1]", listOf("F1")),
                    uncertainty = EvidenceStatement("Проверить [F1]", listOf("F1")),
                )),
                candidates = listOf(ru.enzolu.invest.domain.review.ReviewCandidate(
                    "CAND_1", "SBER", "A1", false, listOf(
                        ru.enzolu.invest.domain.review.ReviewEvidence("F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
                            request.capturedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate(), accountRef = "A1", instrumentRef = "CAND_1", metric = "PE_RATIO"),
                    ), ReviewCoverage.PARTIAL,
                )),
            )
        }, Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), java.time.ZoneOffset.UTC))

        val result = command.run("news candidates account A1")

        result shouldContain "Данные частичные"
        result shouldContain "Причина: Причина [F1]"
        result shouldContain "Контраргумент: Риск [F1]"
        result shouldContain "Неопределённость: Проверить [F1]"
        result shouldContain "Доказательства: частичные"
        result shouldContain "Условия сделок в этом архиве не сохранены"
        result shouldContain "Идея покупки · SBER"
        result shouldNotContain "BUY SBER"
        result shouldNotContain "/check buy SBER 1"
        result shouldNotContain "заявка отправлена"
    }

    @Test
    fun `running review is reused and failed review keeps deterministic limitation`() {
        var starts = 0
        val running = PortfolioReviewReport(
            7L, Instant.parse("2026-12-23T12:00:00Z"), ReviewRunStatus.RUNNING, ReviewCoverage.PARTIAL,
            gaps = listOf("Проверка рынка ещё выполняется"), attempt = 1,
        )
        val command = ReviewCommand(
            start = {
                starts++
                error("a running review must be reused")
            },
            clock = Clock.fixed(Instant.parse("2026-12-23T12:01:00Z"), java.time.ZoneOffset.UTC),
            latest = { running },
        )

        val result = command.run("news")

        starts shouldBe 0
        result shouldContain "Ревью выполняется"
        result shouldContain "Проверка рынка ещё выполняется"

        val blocked = ReviewCommand({
            PortfolioReviewReport(
                8L, Instant.parse("2026-12-23T12:00:00Z"), ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
                gaps = listOf("Проверенные исследовательские факты отсутствуют"),
                blockedReason = "PROVIDER_FAILED",
            )
        }, Clock.fixed(Instant.parse("2026-12-23T12:01:00Z"), java.time.ZoneOffset.UTC))

        val blockedText = blocked.run("news")

        blockedText shouldContain "Ревью остановлено"
        blockedText shouldContain "Решений нет"
        blockedText shouldContain "23.12.2026 15:00 МСК"
        blockedText shouldContain "Сервис ИИ недоступен"
        blockedText shouldContain "Проверенные исследовательские факты отсутствуют"
    }

    @Test
    fun `review callback creates a bounded local check for the resolved account`() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        val report = PortfolioReviewReport(
            9L, now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED,
            evidence = listOf(
                ru.enzolu.invest.domain.review.ReviewEvidence(
                    "F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
                    now.atZone(java.time.ZoneOffset.UTC).toLocalDate(),
                    accountRef = "A1", instrumentRef = "CAND_1", metric = "PRICE",
                ),
            ),
            candidates = listOf(
                ru.enzolu.invest.domain.review.ReviewCandidate(
                    "CAND_1", "SBER", "A1", false,
                    listOf(ru.enzolu.invest.domain.review.ReviewEvidence(
                        "F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
                        now.atZone(java.time.ZoneOffset.UTC).toLocalDate(),
                        accountRef = "A1", instrumentRef = "CAND_1", metric = "PRICE",
                    )),
                    ReviewCoverage.VERIFIED,
                    attributes = mapOf("proposedLots" to "2", "checkPrice" to "101.25"),
                ),
            ),
            decisions = listOf(ReviewDecision(
                ReviewAction.BUY, "A1", "CAND_1",
                reason = EvidenceStatement("Причина [F1]", listOf("F1")),
                counterArgument = EvidenceStatement("Риск [F1]", listOf("F1")),
                uncertainty = EvidenceStatement("Проверить [F1]", listOf("F1")),
            )),
        )
        val testClock = MutableTestClock(now)
        var active: String? = "broker-1"
        val command = ReviewCommand(
            start = { report },
            clock = testClock,
            latest = { report },
            accountResolver = { run, ref, instrument ->
                if (run == report.runId && ref == "A1") active?.let { binding(it, instrument) } else null
            },
        )

        val reply = command.reply("news")
        val button = ((reply.markup as Markup.Inline).rows.flatten()).single()
        val request = command.checkRequest(button.data)

        button.text shouldContain "A1"
        button.text shouldContain "SBER"
        button.text shouldContain "2 лот"
        command.checkRequest(button.data) shouldBe null
        val saved = (command.reply("latest").markup as Markup.Inline).rows.flatten().single()
        command.checkRequest(saved.data) shouldBe request
        request?.ticker shouldBe "SBER"
        request?.lots shouldBe 2
        request?.price?.toPlainString() shouldBe "101.25"
        request?.expectedAccount shouldBe "broker-1"
        request?.expected?.uid shouldBe InstrumentUid("CAND_1")
        request?.expectedAccounts shouldBe setOf(1L, 2L)

        for (changed in listOf(null, "broker-2")) {
            val stale = (command.reply("news").markup as Markup.Inline).rows.flatten().single()
            active = changed
            command.checkRequest(stale.data) shouldBe null
            active = "broker-1"
        }

        val preview = report.copy(candidates = listOf(report.candidates.single().copy(
            attributes = mapOf("exampleLots" to "1", "checkPrice" to "101.25"),
        )))
        val examples = ReviewCommand({ preview }, testClock, accountResolver = { _, _, ref -> binding("broker-1", ref) })
        val example = (examples.reply("news").markup as Markup.Inline).rows.flatten().single()
        example.text shouldContain "Пример покупки"
        examples.checkRequest(example.data)?.lots shouldBe 1
        val expiredReply = command.reply("news")
        val expiredButton = ((expiredReply.markup as Markup.Inline).rows.flatten()).single()
        testClock.current = now.plusSeconds(600)
        command.checkRequest(expiredButton.data) shouldBe null

        val replacement = report.copy(
            candidates = report.candidates + report.candidates.single().copy(
                instrumentRef = "CAND_2", code = "LKOH",
                evidence = report.candidates.single().evidence.map { it.copy(instrumentRef = "CAND_2") },
                attributes = mapOf("proposedLots" to "3", "checkPrice" to "102"),
            ),
            decisions = listOf(report.decisions.single().copy(action = ReviewAction.REPLACE, replacementInstrumentRef = "CAND_2")),
        )
        val stored = ReviewCommand({ error("read only") }, testClock, { replacement }) { _, _, instrument -> binding("smaller", instrument) }
        val legs = (stored.reply("latest").markup as Markup.Inline).rows.flatten().map { stored.checkRequest(it.data)!! }
        legs.map { it.side.name } shouldBe listOf("SELL", "BUY")
        legs.map { it.lots } shouldBe listOf(2, 3)
        legs.last().expectedAccount shouldBe "smaller"
        legs.last().price?.toPlainString() shouldBe "102"
        testClock.current = now.plusSeconds(21601)
        stored.reply("latest").markup shouldBe null
        val crossAccount = report.copy(decisions = listOf(report.decisions.single().copy(accountRef = "A2")))
        ReviewCommand(
            start = { crossAccount },
            clock = Clock.fixed(now, java.time.ZoneOffset.UTC),
            accountResolver = { _, _, instrument -> binding("broker-2", instrument) },
        ).reply("news").markup shouldBe null
        ReviewCommand(
            start = { report.copy(status = ReviewRunStatus.BLOCKED) },
            clock = Clock.fixed(now, java.time.ZoneOffset.UTC),
            accountResolver = { _, _, instrument -> binding("broker-1", instrument) },
        ).reply("news").markup shouldBe null
    }

    private class MutableTestClock(var current: Instant) : Clock() {
        override fun getZone() = java.time.ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
        override fun instant() = current
    }
    private fun binding(account: String, ref: String) = ReviewCheckBinding(
        account,
        CheckSuggestion(InstrumentUid(ref), if (ref == "CAND_2") "LKOH" else "SBER", InstrumentType.SHARE, 1, CurrencyCode.RUB),
        setOf(1L, 2L),
    )

}
