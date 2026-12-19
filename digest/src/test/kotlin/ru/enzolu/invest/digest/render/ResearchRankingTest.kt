package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid

class ResearchRankingTest {
    private val day = LocalDate.parse("2026-12-19")

    @Test
    fun `events always rank before candidates and ties are deterministic`() {
        val events = listOf(
            ResearchEvent(InstrumentUid("e2"), "BBB", day, Topic.MOVE),
            ResearchEvent(InstrumentUid("e1"), "AAA", day, Topic.KEY_RATE),
        )
        val candidates = listOf(
            ResearchCandidate(InstrumentUid("c2"), "ZZZ", CandidateCategory.BOND, 99, day, "saved"),
            ResearchCandidate(InstrumentUid("c1"), "AAA", CandidateCategory.SHARE, 1, day, "saved"),
        )

        rankResearch(events, candidates).map { it.label } shouldBe listOf("AAA", "BBB", "ZZZ", "AAA")
        rankResearch(events, candidates).map { it.kind } shouldBe listOf(
            ResearchRankKind.EVENT, ResearchRankKind.EVENT,
            ResearchRankKind.CANDIDATE, ResearchRankKind.CANDIDATE,
        )
    }

    @Test
    fun `candidate ordering uses score then date then safe identity`() {
        val later = day.plusDays(1)
        val candidates = listOf(
            ResearchCandidate(InstrumentUid("z"), "ZZZ", CandidateCategory.SHARE, 2, day, "saved"),
            ResearchCandidate(InstrumentUid("a"), "AAA", CandidateCategory.SHARE, 2, day, "saved"),
            ResearchCandidate(InstrumentUid("b"), "BBB", CandidateCategory.SHARE, 2, later, "saved"),
        )

        rankResearch(emptyList(), candidates).map { it.label } shouldBe listOf("AAA", "ZZZ", "BBB")
    }

    @Test
    fun `same candidate identity is shown once across screen categories`() {
        val candidates = listOf(
            ResearchCandidate(InstrumentUid("same"), "ABC", CandidateCategory.SHARE, 1, day, "saved"),
            ResearchCandidate(InstrumentUid("same"), "ABC", CandidateCategory.FUND, 2, day, "saved"),
        )

        rankResearch(emptyList(), candidates).map { it.label } shouldBe listOf("ABC")
    }

    @Test
    fun `all supplied candidates are ranked independently of weekly budget`() {
        val candidates = (1..5).map {
            ResearchCandidate(InstrumentUid("c$it"), "C$it", CandidateCategory.FUND, it, day, "saved")
        }

        rankResearch(emptyList(), candidates, limit = 5).size shouldBe 5
        rankResearch(emptyList(), candidates, limit = 2).size shouldBe 2
    }

    @Test
    fun `rendering escapes labels and keeps ranking bounded`() {
        val text = renderResearchRanking(
            listOf(ResearchEvent(InstrumentUid("e"), "<SBER>", day, Topic.REPORT)),
            emptyList(),
        )

        text shouldBe "<b>Приоритеты исследования</b>\n1. &lt;SBER&gt; · 19.12.2026 · балл 10 · событие · отчётность"
    }

    @Test
    fun `policy breaches and drawdowns rank as local research signals`() {
        val events = listOf(
            ResearchEvent(null, "Портфель", day, Topic.DRAWDOWN),
            ResearchEvent(InstrumentUid("sber"), "SBER", day, Topic.POLICY_BREACH),
            ResearchEvent(InstrumentUid("move"), "GAZP", day, Topic.MOVE),
        )

        rankResearch(events, emptyList()).map { it.detail } shouldBe listOf(
            "нарушение политики", "просадка", "движение цены",
        )
    }
}
