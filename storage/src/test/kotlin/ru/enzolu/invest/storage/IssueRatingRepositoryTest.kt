package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.RatingStage

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class IssueRatingRepositoryTest @Autowired constructor(
    private val repository: IssueRatingRepository,
    private val history: IssueRatingHistory,
) {
    @Test
    fun `stage round trips and last completed search looks past four failures without looking ahead`() {
        val now = Instant.parse("2026-10-30T16:00:00Z")
        val isin = "RU0000000011"
        val earlier = now.minusSeconds(30)
        repository.append(RatingCheck(isin, earlier, emptyList(), RatingStage.NO_RATING))
        repeat(5) { offset ->
            repository.append(RatingCheck(isin, now.minusSeconds(offset.toLong()), null, RatingStage.REGISTRY_ERROR))
        }
        repository.append(RatingCheck(isin, now.plusSeconds(5), emptyList(), RatingStage.NO_RATING))
        val failed = "RU0000000029"
        repository.append(RatingCheck(failed, now, null))
        repository.latest(setOf(isin), now).getValue(isin).stage shouldBe RatingStage.REGISTRY_ERROR
        history.recent(setOf(isin), now).getValue(isin).map { it.stage } shouldBe List(4) { RatingStage.REGISTRY_ERROR }
        repository.lastSuccessfulAt(setOf(isin, failed), now) shouldBe mapOf(isin to earlier)
        repository.lastSuccessfulAt(setOf(isin), earlier.minusNanos(1)) shouldBe emptyMap()
        repository.lastSuccessfulAt(emptySet(), now) shouldBe emptyMap()
    }

    @Test
    fun `recent checks are bounded per issue as of snapshot and retain failures`() {
        val now = Instant.parse("2026-10-30T16:00:00Z")
        val isins = setOf("RU0000000011", "RU0000000029")
        val checks = isins.associateWith { isin ->
            (-1L..4L).map { offset ->
                RatingCheck(isin, now.minusSeconds(offset), if (offset == 1L) null else emptyList())
            }.also { it.forEach(repository::append) }
        }
        history.recent(isins, now) shouldBe checks.mapValues { it.value.drop(1).take(4) }
        history.recent(emptySet(), now) shouldBe emptyMap()
    }

    @Test
    fun `submicrosecond confirmation never becomes later than the PostgreSQL check`() {
        val at = Instant.parse("2026-10-30T16:00:00Z")
        val row = IssueRating("НКР", "A+.ru", LocalDate.parse("2026-07-13"), "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-130726/", at.plusNanos(100))
        val isin = "RU0000000011"
        repository.append(RatingCheck(isin, at.plusNanos(300), listOf(row)))
        val check = repository.latest(setOf(isin), at.plusSeconds(1)).getValue(isin)
        check.confirmedAssignment(at.plusSeconds(1))?.grade shouldBe "A+.ru"
    }

    @Test
    fun `reservations enforce a persistent ten query weekly cap`() {
        val monday = LocalDate.parse("2026-10-26")
        repeat(10) { repository.reserveAgencyQuery(monday) shouldBe true }
        repository.reserveAgencyQuery(monday) shouldBe false
        repository.reserveAgencyQuery(monday.plusWeeks(1)) shouldBe true
    }

    @Test
    fun `as-of lookup retains all agencies and does not resurrect a grade after withdrawal or failed search`() {
        val isin = "RU0000000011"
        val now = Instant.parse("2026-10-30T16:00:00Z")
        val day = LocalDate.parse("2026-10-30")
        val active = IssueRating("НКР", "A+.ru", day, "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-301026/", now)
        val first = RatingCheck(isin, now, listOf(active, active.copy(agency = "Other", grade = "AAA(RU)")))
        val withdrawal = RatingCheck(isin, now.plusSeconds(60), listOf(active.copy(grade = null, action = "WD")))
        val failed = RatingCheck(isin, now.plusSeconds(120), null)
        val empty = RatingCheck("RU0000000029", now, emptyList())
        listOf(first, withdrawal, failed, empty).forEach(repository::append)
        repository.latest(setOf(isin), now.minusSeconds(1)) shouldBe emptyMap()
        repository.latest(setOf(isin), now) shouldBe mapOf(isin to first)
        repository.latest(setOf(isin), now.plusSeconds(90)) shouldBe mapOf(isin to withdrawal)
        repository.latest(setOf(isin, empty.isin), failed.checkedAt) shouldBe mapOf(isin to failed, empty.isin to empty)
    }
}
