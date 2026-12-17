package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalTime
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Publication

class CandidateArticlesTest {
    private val now = Instant.parse("2026-12-17T14:00:00Z")
    private val item = Headline(123, "О ценной бумаге MTLR", now.minusSeconds(1))
    private val codes = mapOf("MTLR" to InstrumentUid("test"))
    private val stamp = "17.12.2026, 13-29 (мск) изменены значения нижней границы ценового коридора "
    private val repo = stamp + "РЕПО с кодом расчетов Y0/Y1Dt (до -79.23 %), ставки переноса и диапазона " +
        "оценки процентных рисков (до -0.09 руб., эквивалентно ставке 102.73 %) ценной бумаги MTLR (Мечел ао)."
    private val market = stamp + "(до 131.43) и диапазона оценки рыночных рисков " +
        "(до 1540.95 руб., эквивалентно ставке 50.0 %) ценной бумаги MTLR (Мечел ао)."

    private fun pair(id: Int, iss: String, web: String) = listOf(
        CandidateExcerpt(id, ArticleSource.ISS, Publication(iss, now)),
        CandidateExcerpt(id, ArticleSource.WEBSITE, Publication(web, now)),
    )

    private fun compare(iss: String, web: String = iss) =
        CandidateArticles.verify(listOf(item), pair(item.id, iss, web), codes, now)[item.id]

    @Test fun `REPO bounds and equivalent market rates are distinct and decimals compare by value`() {
        val finding = requireNotNull(compare(repo, repo.replace("-79.23", "-79,230")))
        finding.minute shouldBe LocalTime.of(13, 29)
        finding.metric shouldBe ArticleMetric.REPO_LOWER
        finding.percent shouldBe "-79.23".toBigDecimal()
        finding.verification shouldBe Verification.CONFIRMED
        compare(market)?.percent shouldBe "50.0".toBigDecimal()
        compare(market, repo) shouldBe null
        compare(repo, repo.replace("нижней", "верхней")) shouldBe null
        compare(market, market.replace("нижней", "верхней")) shouldBe null
    }

    @Test fun `unrelated dates codes and ambiguous candidates never create a numeric verdict`() {
        for (different in listOf(repo.replace("13-29", "13-30"), repo.replace("17.12", "16.12"),
            repo.replace("MTLR", "MTLRP"), repo.replace("Y0/Y1Dt", "OTHER"), "Изменение 12%.")) {
            compare(repo, different) shouldBe null
        }
        compare(repo.replace("17.12", "31.11")) shouldBe null
        val rows = pair(item.id, repo, repo)
        CandidateArticles.verify(listOf(item), rows, mapOf("MTLR" to null), now).isEmpty() shouldBe true
        CandidateArticles.verify(listOf(item.copy(title = "MTLRP")), rows, codes, now).isEmpty() shouldBe true
        CandidateArticles.verify(listOf(item), rows, codes, now.minusSeconds(1)).isEmpty() shouldBe true
        CandidateArticles.verify(listOf(item), rows.take(1), codes, now).isEmpty() shouldBe true
    }

    @Test fun `separate notices contradict only for the same instrument metric and Moscow minute`() {
        val changed = repo.replace("-79.23", "-78.00")
        val results = CandidateArticles.verify(listOf(item, item.copy(id = 124)),
            pair(123, repo, repo) + pair(124, changed, changed), codes, now)
        results.size shouldBe 2
        results.values.forEach {
            it.verification shouldBe Verification.CONTESTED
            it.percent shouldBe null
        }
    }

    @Test fun `ranking stays public and ignores conflicting duplicate ids`() {
        val rows = listOf(item, item.copy(title = "FAKE"), item.copy(id = 125, title = "Рынок"),
            item.copy(id = 126, title = "ABC"), item.copy(id = 127, title = "DEF"),
            item.copy(id = 128, title = "Параметры ценной бумаги MTLR"))
        CandidateArticles.select(rows).map { it.id } shouldBe listOf(128, 126)
    }
}
