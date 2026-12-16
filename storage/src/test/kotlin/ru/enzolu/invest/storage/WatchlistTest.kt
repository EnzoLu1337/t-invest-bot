package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class WatchlistTest @Autowired constructor(private val watchlist: Watchlist) {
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
}
