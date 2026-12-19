package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import org.springframework.jdbc.core.simple.JdbcClient
import ru.enzolu.invest.domain.port.*

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class DialogueMemoryTest @Autowired constructor(private val memory: DialogueMemory, private val jdbc: JdbcClient) {
    @Test fun `only the ten most recent normalized question and answer pairs survive`() {
        val turns = (1..13).map { Dialogue(setOf(Topic.QUOTE, Topic.POSITION), "TEST$it TQBR", setOf(Signal.DATED)) }
        turns.forEach(memory::append)
        memory.recent() shouldBe turns.takeLast(10)
        jdbc.sql("select count(*) from assistant_dialogue").query(Int::class.java).single() shouldBe 10
    }
}
