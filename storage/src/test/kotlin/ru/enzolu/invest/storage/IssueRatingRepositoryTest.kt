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

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class IssueRatingRepositoryTest @Autowired constructor(private val repository: IssueRatingRepository) {
    @Test
    fun `as-of lookup retains all agencies and does not resurrect a grade after withdrawal or failed search`() {
        val isin = "RU0000000011"
        val now = Instant.parse("2026-10-30T16:00:00Z")
        val day = LocalDate.parse("2026-10-30")
        val active = IssueRating("Agency", "A+.ru", day, "TBND", "NW")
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
