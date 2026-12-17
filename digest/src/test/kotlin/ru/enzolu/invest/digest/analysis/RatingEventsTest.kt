package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.render.eventNews
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.Watched

class RatingEventsTest {
    private val now = Instant.parse("2026-12-08T16:05:00Z")
    private val today = LocalDate.parse("2026-12-08")
    private val isin = "RU0009029540"
    private val bond = Watched(InstrumentUid("bond"), "BOND1", "TQCB", isin)
    private val prior = IssueRating("НКР", "A.ru", today.minusDays(7), "TBND", "NW")
    private val upgrade = prior.copy(action = "UP", grade = "A+.ru", published = today)
    private fun check(days: Long, vararg rows: IssueRating) =
        RatingCheck(isin, now.minusSeconds(days * 86400), rows.toList())
    private fun scan(vararg rows: RatingCheck, watch: List<Watched> = listOf(bond)) =
        ratingEvents(IssueRatingHistory { keys, at ->
            keys shouldBe setOf(isin)
            at shouldBe now
            mapOf(isin to rows.toList())
        }, emptyList(), watch, now)

    @Test
    fun `watch rating requires exact issue topic and keeps registry data informational`() {
        val plan = scan(check(0, upgrade), check(1, prior))
        plan.events.single().topic shouldBe Topic.UPGRADE
        val headlines = mapOf(Headline(1, "BOND1", now) to setOf(bond.uid),
            Headline(2, "Рейтинг BOND2", now) to emptySet(),
            Headline(3, "Рейтинг BOND1", now) to setOf(bond.uid))
        val result = eventNews(plan, true, false, headlines, now) { "checked ${it.id}" }
        result shouldContain "BOND1 (наблюдение) · повышение рейтинга"
        result shouldContain "реестр ЦБ, справочно"
        result shouldContain "checked 3"
    }

    @Test
    fun `rating review rejects reports preceding the rating release`() {
        val plan = scan(check(0, upgrade), check(1, prior))
        val old = Headline(1, "Рейтинг BOND1", now.minusSeconds(86400))
        val result = eventNews(plan, true, false, mapOf(old to setOf(bond.uid)), now) { "checked" }
        result shouldContain "совпадений нет"
    }

    @Test
    fun `withdrawal supersedes repeated observation and failed checks break the chain`() {
        val withdrawn = prior.copy(published = today.minusDays(1), grade = null, action = "WD")
        val failed = check(1).copy(rows = null)
        scan(check(0, withdrawn), check(1, withdrawn), check(2, prior)).events.single().topic shouldBe Topic.WITHDRAWAL
        scan(check(0, withdrawn), failed, check(2, prior)).events shouldBe emptyList()
        scan(check(0, withdrawn.copy(action = "UP,WD")), check(2, prior)).events shouldBe emptyList()
        scan(failed, check(2, prior)).events shouldBe emptyList()
    }

    @Test
    fun `stale ambiguous contradictory and incomparable actions are excluded`() {
        for (row in listOf(upgrade.copy(agency = "Other"), upgrade.copy(grade = "AA(RU)"),
            upgrade.copy(grade = "AAA(ru.sf)"), upgrade.copy(objectType = "TMNB"), upgrade.copy(action = "DG"),
            upgrade.copy(action = "DG,UP"), upgrade.copy(published = today.plusDays(1)),
            upgrade.copy(published = today.minusDays(3)))) {
            scan(check(0, row), check(1, prior)).events shouldBe emptyList()
        }
        scan(check(0, upgrade, upgrade.copy(grade = "AA.ru")), check(1, prior)).events shouldBe emptyList()
        scan(check(0, upgrade), check(1, prior), watch = listOf(bond, bond.copy(uid = InstrumentUid("other"))))
            .events shouldBe emptyList()
        scan(check(2, upgrade.copy(published = today.minusDays(2))), check(3, prior)).events shouldBe emptyList()
    }
}
