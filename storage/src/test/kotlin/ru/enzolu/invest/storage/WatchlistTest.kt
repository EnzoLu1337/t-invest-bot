package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchStatus
import ru.enzolu.invest.domain.port.ThesisRecord
import ru.enzolu.invest.domain.port.ThesisStatus
import ru.enzolu.invest.domain.port.ThesisStore
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class WatchlistTest @Autowired constructor(private val watchlist: Watchlist, private val theses: ThesisStore) {
    @Test
    fun `watchlist is idempotent and removes only selected UID`() {
        val first = Watched(InstrumentUid("one"), "TEST", "TQBR", null)
        val second = first.copy(uid = InstrumentUid("two"), board = "TQTF")
        watchlist.add(first) shouldBe true
        watchlist.add(first) shouldBe false
        watchlist.add(second) shouldBe true
        watchlist.remove(first.uid) shouldBe true
        watchlist.remove(first.uid) shouldBe false
        watchlist.entries() shouldBe listOf(second)
    }

    @Test
    fun `screen candidate keeps lifecycle state separate from manual watches`() {
        val candidate = WatchCandidate(
            uid = InstrumentUid("screen-one"), ticker = "SCREEN", board = "TQBR", isin = "RU0000000001",
            bucket = "shares", need = "shares", score = 4, scoreBreakdown = "{\"pe\":4}",
            lastScreenedAt = Instant.parse("2026-12-20T10:00:00Z"),
        )
        watchlist.saveCandidate(candidate) shouldBe true
        watchlist.entries() shouldBe emptyList()
        watchlist.candidates().single().status shouldBe WatchStatus.CANDIDATE

        watchlist.updateCandidate(candidate.uid, WatchStatus.REJECTED, "NON_RUB", cooldownUntil = LocalDate.parse("2027-02-18")) shouldBe true
        watchlist.candidates().single().let {
            it.status shouldBe WatchStatus.REJECTED
            it.reason shouldBe "NON_RUB"
            it.cooldownUntil shouldBe LocalDate.parse("2027-02-18")
        }
        watchlist.updateCandidate(candidate.uid, WatchStatus.WATCHED, "verified", researchedAt = Instant.parse("2026-12-20T11:00:00Z")) shouldBe true
        watchlist.entries() shouldBe listOf(Watched(candidate.uid, candidate.ticker, candidate.board, candidate.isin))
    }

    @Test
    fun `thesis store keeps one active version and retires prior version`() {
        val first = ThesisRecord(
            instrumentUid = InstrumentUid("thesis-one"), version = 1, status = ThesisStatus.ACTIVE,
            stance = Stance.POSITIVE, businessView = "Проверенная позиция", horizonDays = 120,
            reviewBy = LocalDate.parse("2027-01-20"), evidence = "[\"F1\"]",
        )
        val savedFirst = theses.save(first)
        savedFirst.id shouldNotBe null
        theses.active(first.instrumentUid)?.version shouldBe 1
        val second = theses.save(first.copy(version = 2, businessView = "Обновлённая позиция", changeReason = "новые данные"))
        second.id!! shouldBe (savedFirst.id!! + 1)
        theses.active(first.instrumentUid)?.version shouldBe 2
        theses.retire(first.instrumentUid, "тезис устарел") shouldBe true
        theses.active(first.instrumentUid) shouldBe null
    }
}
