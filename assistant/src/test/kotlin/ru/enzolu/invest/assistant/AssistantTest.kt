package ru.enzolu.invest.assistant

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.*

class AssistantTest {
    private val saved = mutableListOf<Dialogue>()
    private val memory = object : DialogueMemory {
        override fun recent() = saved.takeLast(10)
        override fun append(turn: Dialogue) { saved += turn }
    }
    private val calls = mutableListOf<Query>()
    private val requests = mutableListOf<Explanation>()
    private fun assistant() = Assistant(memory, { query ->
        calls += query
        Finding("данные", setOf(Signal.DATED))
    }, { request ->
        requests += request
        ExplanationResult.Text("<b>риск</b> & срок")
    })

    @Test fun `local questions and follow ups reuse only normalized context across restarts`() {
        assistant().ask("Какая цена SBER TQBR?", false) shouldContain "данные"
        assistant().ask("А позиция по нему?", false)
        calls.map { it.topic } shouldBe listOf(Topic.QUOTE, Topic.POSITION)
        calls.map { it.instrument } shouldBe List(2) { "SBER TQBR" }
        requests.size shouldBe 0
        assistant().ask("Что в портфеле?", false)
        assistant().ask("А его цена?", false) shouldContain "тикер"
        calls.size shouldBe 3
    }

    @Test fun `one deep explanation sees only enums and the rendered model text is escaped`() {
        val html = assistant().ask("Объясни риски облигации SU1234, счёт 12345678", true)
        html shouldContain "&lt;b&gt;риск&lt;/b&gt; &amp; срок"
        requests.single().deep shouldBe true
        requests.single().topics shouldBe setOf(Topic.BOND)
        requests.single().signals shouldBe setOf(Signal.DATED)
        saved.single().instrument shouldBe "SU1234"
        assistant().ask("Объясни риск портфеля", false)
        requests.last().deep shouldBe false
    }

    @Test fun `twelve distinct calls including partial results with no extra provider attempts`() {
        val text = "Сравни цены " + (1..15).joinToString(", ") { "TEST$it" }
        assistant().ask(text, true) shouldContain "12"
        calls.distinct().size shouldBe 12
        requests.size shouldBe 1
        saved.last().instrument shouldBe null
    }

    @Test fun `only identical successful explanations are reused while snapshots are always read again`() {
        val bot = assistant()
        repeat(2) { bot.ask("Объясни риски портфеля", false) }
        requests.size shouldBe 1
        calls.size shouldBe 2
        bot.ask("Объясни риски портфеля", true)
        requests.size shouldBe 2
        bot.ask("Сравни цены SBER и YDEX", true)
        requests.size shouldBe 3
    }

    @Test fun `failed provider neither retries nor hides current facts and failures do not enter cache`() {
        var attempts = 0
        val bot = Assistant(memory, { Finding("источник", setOf(Signal.DATED)) }, {
            attempts++
            ExplanationResult.Failure.REFUSED
        })
        repeat(2) {
            val result = bot.ask("Портфель", true)
            result shouldContain "источник"
            result shouldContain "отклонил"
            attempts shouldBe it + 1
        }
    }

    @Test fun `missing subjects and ambiguous feeds do not broaden queries or call providers`() {
        val bot = assistant()
        bot.ask("Новости SBER YDEX", true) shouldContain "один тикер"
        bot.ask("События на 1.5 дня", true) shouldContain "от 1 до 30"
        calls.size shouldBe 0
        requests.size shouldBe 0
    }

    @Test fun `bad queries never spend or widen access`() {
        listOf("Купи SBER", "https://example.org", "события на 100 дней", "x".repeat(1500)).forEach {
            assistant().ask(it, true)
        }
        calls.size shouldBe 0
        requests.size shouldBe 0
        saved.size shouldBe 0
    }

    @Test fun `candidate lifecycle questions use the local candidate topic`() {
        assistant().ask("Какие изменения в отборе?", false)

        calls.single().topic shouldBe Topic.CANDIDATES
    }

    @Test fun `policy limit questions use the stored portfolio topic`() {
        assistant().ask("Какие лимиты нарушены?", false)

        calls.single().topic shouldBe Topic.PORTFOLIO
    }

    @Test fun `dividend questions use the stored events topic`() {
        assistant().ask("Какие дивиденды впереди?", false)

        calls.single().topic shouldBe Topic.EVENTS
    }

    @Test fun `portfolio yield questions do not require a bond ticker`() {
        assistant().ask("Какая доходность портфеля?", false)

        calls.single().topic shouldBe Topic.PORTFOLIO
    }

    @Test fun `purchase questions use portfolio and candidate data instead of quote lookup`() {
        val result = assistant().ask("Что происходит с портфелем, что стоит приобрести?", true)

        result.contains("Уточните тикер") shouldBe false
        calls.map { it.topic } shouldBe listOf(Topic.PORTFOLIO, Topic.CANDIDATES)
    }

    @Test fun `change questions use portfolio and candidate data`() {
        assistant().ask("Что происходит с портфелем, что стоит изменить?", true)

        calls.map { it.topic } shouldBe listOf(Topic.PORTFOLIO, Topic.CANDIDATES)
    }

    @Test fun `router supplies a read-only topic for a semantic question`() {
        val routed = mutableListOf<Pair<String, Set<Topic>>>()
        val bot = Assistant(memory, { query ->
            calls += query
            Finding("данные", setOf(Signal.DATED))
        }, router = ToolRouter { question, localTopics ->
            routed += question to localTopics
            ToolRoute(ToolRouteStatus.SELECTED, setOf(Topic.CANDIDATES))
        })

        bot.ask("Как перераспределить структуру?", false) shouldContain "данные"
        calls.single().topic shouldBe Topic.CANDIDATES
        routed.single() shouldBe ("Как перераспределить структуру?" to emptySet())
    }

    @Test fun `uncertain router result asks for clarification without broadening access`() {
        val bot = Assistant(memory, { query ->
            calls += query
            Finding("данные", setOf(Signal.DATED))
        }, router = ToolRouter { _, _ -> ToolRoute(ToolRouteStatus.UNCERTAIN) })

        bot.ask("Что с этим?", false) shouldBe
            "Уточните, что показать: портфель, рынок, календарь, рекомендации или конкретный тикер."
        calls shouldBe emptyList()
    }

    @Test fun `router failure keeps the deterministic local route`() {
        var routerCalls = 0
        val bot = Assistant(memory, { query ->
            calls += query
            Finding("данные", setOf(Signal.DATED))
        }, router = ToolRouter { _, _ ->
            routerCalls++
            ToolRoute(ToolRouteStatus.UNAVAILABLE)
        })

        bot.ask("Что в портфеле?", false) shouldContain "данные"
        calls.single().topic shouldBe Topic.PORTFOLIO
        routerCalls shouldBe 0
    }
}
