package ru.enzolu.invest.digest.analysis

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ResearchBudgetTest {
    @Test
    fun `candidate queries count against both limits without blocking ordinary work`() {
        val run = ResearchBudget()
        repeat(2) { requireNotNull(run.query(candidate = true)) }
        run.query(candidate = true) shouldBe null
        repeat(8) { requireNotNull(run.query()) }
        run.query() shouldBe null
        requireNotNull(ResearchBudget().query())
    }

    @Test
    fun `failed searches pages and extractions consume attempts before IO`() {
        val run = ResearchBudget(maxPages = 4, maxExtractions = 1)
        val first = requireNotNull(run.query())
        val second = requireNotNull(run.query())
        shouldThrow<IllegalStateException> { first.search<Boolean> { error("offline") } }
        first.search { true } shouldBe null
        second.search { true } shouldBe true
        shouldThrow<IllegalStateException> { first.page<String> { error("offline") } }
        first.page<String> { null } shouldBe null
        first.page { "ok" } shouldBe "ok"
        first.page { error("fourth page") } shouldBe null
        second.page { "ok" } shouldBe "ok"
        second.page { error("fifth page") } shouldBe null
        shouldThrow<IllegalStateException> { first.extract<String> { error("offline") } }
        second.extract { error("second extraction") } shouldBe null
    }

    @Test
    fun `one extraction per query with up to thirty pages and ten extractions per run`() {
        val run = ResearchBudget()
        var pages = 0
        var extractions = 0
        repeat(10) {
            val query = requireNotNull(run.query())
            repeat(4) { query.page { ++pages } }
            repeat(2) { query.extract { ++extractions } }
        }
        pages shouldBe 30
        extractions shouldBe 10
        run.query() shouldBe null
    }
}
