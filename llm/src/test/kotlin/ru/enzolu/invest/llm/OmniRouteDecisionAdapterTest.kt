package ru.enzolu.invest.llm

import ru.enzolu.invest.domain.review.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.time.Clock
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.port.LlmCall
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.Explanation
import ru.enzolu.invest.domain.port.ExplanationResult
import ru.enzolu.invest.domain.port.Signal
import ru.enzolu.invest.domain.port.Topic
import ru.enzolu.invest.domain.port.IdeaAdvisor
import ru.enzolu.invest.domain.port.IdeaCase
import ru.enzolu.invest.domain.port.IdeaThesis
import ru.enzolu.invest.domain.port.IdeaKind
import ru.enzolu.invest.domain.port.IdeaRisk
import ru.enzolu.invest.domain.port.IdeaAction
import ru.enzolu.invest.domain.port.IdeaSupport
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.CorporateEventContext
import ru.enzolu.invest.domain.digest.IssuerReportContext
import ru.enzolu.invest.domain.digest.LiquidityContext
import ru.enzolu.invest.domain.digest.PolicyBlockContext
import ru.enzolu.invest.domain.digest.RecommendationOutcomeContext
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.digest.ContextAvailability
import ru.enzolu.invest.domain.digest.ContextMoney
import ru.enzolu.invest.domain.digest.RecommendationContext
import ru.enzolu.invest.domain.digest.SandboxExecutionContext
import ru.enzolu.invest.domain.digest.SandboxRecommendationContext
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.price.PriceBasis
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.PolicyStatus

class OmniRouteDecisionAdapterTest {
    private val servers = mutableListOf<HttpServer>()

    @AfterEach
    fun stopServers() {
        servers.forEach { it.stop(0) }
    }

    @Test
    fun `candidate projection filters private attributes and rejects unbound identifiers before transport`() {
        val fact = syntheticRequest.facts.first()
        val row = ReviewCandidate("S1", "SYN", "A1", false,
            listOf(ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN, fact.date,
                "A1", "S1", "SCREEN_SCORE")), ReviewCoverage.PARTIAL,
            mapOf("assetClass" to "SHARE", "raw" to "private-uid", "sector" to "https://private.invalid",
                "issuer" to "broker-secret", "pe" to "1.5"))
        val clean = syntheticRequest.copy(screenedCandidates = listOf(row),
            instrumentCodes = syntheticRequest.instrumentCodes + ("S1" to "SYN"))
        val encoded = DecisionJson.encode(clean)
        encoded shouldNotContain "broker-secret"
        encoded shouldNotContain "private-uid"
        encoded shouldNotContain "https://"
        encoded shouldContain "SCREEN_SCORE"
        encoded shouldContain "1.5"
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val invalid = row.copy(accountRef = "broker-secret", evidence = row.evidence.map { it.copy(accountRef = "broker-secret") })
        listOf(clean.copy(screenedCandidates = listOf(invalid)),
            clean.copy(instrumentCodes = clean.instrumentCodes + ("private-uid" to "TEST")),
            clean.copy(facts = listOf(fact.copy(accountRef = "broker-secret")))).forEach {
            adapter(server).decide(it) shouldBe Commentary.Absent(NoCommentary.DATA_OR_POLICY)
        }
        server.captured.size shouldBe 0
    }

    @Test
    fun `trade intake is exact and rejects forged broker fields`() {
        val fact = """{"text":"Доля велика","evidence":["F1"]}"""
        val trade = """{"accountRef":"A1","instrumentRef":"I1","side":"SELL","lots":2,"maxBudgetRub":"700.01",
            "confidence":"HIGH","validUntil":"2026-12-11","horizonDays":90,"business":$fact,"valuation":null,
            "reason":$fact,"counterArgument":$fact,"uncertainty":$fact,
            "priceMin":"200.01","priceMax":"215","below":"190","above":null,"onEvent":null,"invalidateOn":"CANCELLED","review":"MODIFIED"}"""
        val json = """{"noMaterialChange":false,"headline":[$fact],"changes":[],"watch":[],"trades":[$trade]}"""
        DecisionJson.decode(json).trades.single().maxBudgetRub.toPlainString() shouldBe "700.01"
        DecisionJson.decode(json).trades.single().levels?.min?.toPlainString() shouldBe "200.01"
        DecisionJson.decode(json).trades.single().review?.name shouldBe "MODIFIED"
        DecisionJson.decode(json).trades.single().invalidateOn?.name shouldBe "CANCELLED"
        runCatching { DecisionJson.decode(json.replace("CANCELLED", "MISSING")) }.isFailure shouldBe true
        for (bad in listOf("0", "999", "200E5", "-1", "200.0000000001")) {
            runCatching { DecisionJson.decode(json.replace("200.01", bad)) }.isFailure shouldBe true
        }
        for (invalid in listOf("2.1", "2,\"lotSize\":10", "2,\"acceptedOverrides\":[]")) {
            runCatching { DecisionJson.decode(json.replace("2,", "$invalid,")) }.isFailure shouldBe true
        }
    }

    @Test
    fun `review decisions round trip and reject unknown fields`() {
        val statement = """{"text":"Проверить [F1]","evidence":["F1"]}"""
        val json = """{"noMaterialChange":false,"headline":[],"changes":[],"watch":[],"trades":[],
            "review":[{"action":"REPLACE","accountRef":"A1","instrumentRef":"I1",
            "replacementInstrumentRef":"CAND_1","reason":$statement,"counterArgument":$statement,"uncertainty":$statement}]}"""
        val decision = DecisionJson.decode(json)
        decision.review.single().action.name shouldBe "REPLACE"
        decision.review.single().replacementInstrumentRef shouldBe "CAND_1"
        runCatching { DecisionJson.decode(json.replace("\"review\":", "\"unknown\":{},\"review\":")) }
            .isFailure shouldBe true
    }

    @Test
    fun `one commentary request carries only a flag on the rechecked observation`() {
        val key = Fact("F2", FactMetric.KEY_RATE, FactValue.Decimal(16.toBigDecimal(), FactUnit.PERCENT),
            FactSource.CBR, LocalDate.parse("2026-12-07"))
        val request = syntheticRequest.copy(facts = syntheticRequest.facts + key, rechecked = setOf("F2"))
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        (adapter(server).decide(request) is Commentary.Valid) shouldBe true
        val messages = server.captured.single().body.jsonObject.getValue("messages").jsonArray
        messages[0].jsonObject.getValue("content").jsonPrimitive.content shouldContain "rechecked"
        val payload = messages[1].jsonObject.getValue("content").jsonPrimitive.content
        val facts = Json.parseToJsonElement(payload).jsonObject.getValue("facts").jsonArray
        facts.size shouldBe 2
        facts.first().jsonObject.containsKey("rechecked") shouldBe false
        facts.last().jsonObject.getValue("rechecked").jsonPrimitive.content shouldBe "true"
        payload shouldNotContain "https://"
    }

    @Test
    fun `structured recommendation context is serialized without raw text or broker identifiers`() {
        val request = syntheticRequest.copy(
            context = RecommendationContext(
                sandbox = SandboxRecommendationContext(
                    state = ContextAvailability.STALE,
                    ageDays = 2,
                    total = ContextMoney(java.math.BigDecimal("1200"), CurrencyCode.RUB),
                    executions = listOf(
                        SandboxExecutionContext(17, "I1", TradeSide.BUY, 2, 1, ShadowOrderStatus.PARTIAL,
                            java.math.BigDecimal("0.5"), java.math.BigDecimal("0.01"), 1),
                    ),
                ),
                outcomes = listOf(RecommendationOutcomeContext(
                    instrumentRef = "I1", action = Advice.BUY, status = "EXECUTED", version = 4,
                    horizonDays = 30, confidence = null, validUntil = LocalDate.parse("2026-12-31"),
                    triggered = true, closed = true,
                )),
                riskProfile = ru.enzolu.invest.domain.policy.RiskProfile.MODERATE,
                horizonYears = 5,
                monthlyContributionRub = java.math.BigDecimal("10000"),
                contributionDay = 10,
                liquidity = LiquidityContext(java.math.BigDecimal("1000000"), java.math.BigDecimal("500000")),
                corporateEvents = listOf(CorporateEventContext("A1", "I1", "PAYMENT", LocalDate.parse("2026-12-10"),
                    mapOf("basis" to "RECONSTRUCTED"))),
                issuerReports = listOf(IssuerReportContext("I1", listOf(syntheticRequest.facts.first()))),
                policyBlocks = listOf(PolicyBlockContext("A1", "I1", "IlliquidHeld")),
            ),
        )
        val encoded = DecisionJson.encode(request)
        val context = Json.parseToJsonElement(encoded).jsonObject.getValue("context").jsonObject
        context.getValue("sandbox").jsonObject.getValue("state").jsonPrimitive.content shouldBe "STALE"
        context.getValue("sandbox").jsonObject.getValue("executions").jsonArray.single()
            .jsonObject.getValue("fillRatio").jsonPrimitive.content shouldBe "0.5"
        context.getValue("sandbox").jsonObject.getValue("executions").jsonArray.single()
            .jsonObject.getValue("recommendationRunId").jsonPrimitive.content shouldBe "17"
        context.getValue("outcomes").jsonArray.single().jsonObject.getValue("status").jsonPrimitive.content shouldBe "EXECUTED"
        context.getValue("riskProfile").jsonPrimitive.content shouldBe "MODERATE"
        context.getValue("corporateEvents").jsonArray.single().jsonObject.getValue("role").jsonPrimitive.content shouldBe "PAYMENT"
        context.getValue("issuerReports").jsonArray.single().jsonObject.getValue("facts").jsonArray.size shouldBe 1
        context.getValue("policyBlocks").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content shouldBe "IlliquidHeld"
        encoded shouldNotContain "brokerAccountId"
        encoded shouldNotContain "raw news"
    }

    @Test
    fun `projection with two accounts and twenty holdings fits byte budget without truncation`() {
        val sample = syntheticRequest.facts.single()
        val facts = buildList {
            fun addFact(metric: FactMetric, account: String?, instrument: String? = null) {
                val dateMetric = metric in setOf(FactMetric.EFFECTIVE_DATE, FactMetric.COMPARISON_FROM, FactMetric.TWR_FROM, FactMetric.EVENT_DATE)
                val value = when {
                    dateMetric -> FactValue.Day(sample.date)
                    metric == FactMetric.QUANTITY -> FactValue.Decimal(java.math.BigDecimal("125"), FactUnit.PIECES)
                    else -> sample.value
                }
                add(sample.copy(id = "F${1000 + size}", metric = metric, accountRef = account, instrumentRef = instrument,
                    value = value, dimension = if (account == null) "MCFTR" else null,
                    priceBasis = if (metric == FactMetric.INDEX_CLOSE) PriceBasis.MAIN_SESSION_CLOSE else null,
                    observedAt = sample.observedAt.takeIf { metric in setOf(FactMetric.QUANTITY, FactMetric.CASH, FactMetric.TOTAL) }))
            }
            for (account in listOf("A1", "A2")) {
                for (metric in listOf(FactMetric.TOTAL, FactMetric.CASH, FactMetric.CASH_SHARE, FactMetric.COMPARISON_FROM,
                    FactMetric.TWR, FactMetric.TWR_FROM, FactMetric.CURRENT_DRAWDOWN, FactMetric.MAX_DRAWDOWN,
                    FactMetric.VALUE_CHANGE, FactMetric.NET_EXTERNAL_FLOW, FactMetric.FLOW_ADJUSTED_CHANGE,
                    FactMetric.MCFTR_RETURN, FactMetric.POLICY_RETURN, FactMetric.EFFECTIVE_DATE)) addFact(metric, account)
                repeat(4) { addFact(FactMetric.OUTSIDE_BAND, account) }
            }
            repeat(20) { addFact(FactMetric.QUANTITY, "A1", "I${it + 1}") }
            repeat(3) {
                addFact(FactMetric.PRICE_CONTRIBUTION, "A1", "I${it + 1}")
                addFact(FactMetric.CLOSE_CHANGE, "A1", "I${it + 1}")
                addFact(FactMetric.EVENT_DATE, "A1", "I${it + 1}")
                addFact(FactMetric.EVENT_AMOUNT, "A1", "I${it + 1}")
            }
            repeat(12) { addFact(FactMetric.INDEX_CLOSE, null); addFact(FactMetric.EFFECTIVE_DATE, null) }
        }
        val codes = (1..20).associate { "I$it" to "TEST$it" }
        val request = syntheticRequest.copy(facts = facts, instrumentCodes = codes, heldInstrumentRefs = codes.keys,
            instrumentTypes = codes.keys.associateWith { InstrumentType.SHARE })
        val encoded = DecisionJson.encode(request)
        (encoded.toByteArray(UTF_8).size <= 65_536) shouldBe true
        Json.parseToJsonElement(encoded).jsonObject.getValue("facts").jsonArray.size shouldBe facts.size
    }

    @Test
    fun `review has its own instructions and uses the same restricted evidence envelope`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val model = adapter(server)
        model.decide(syntheticRequest)
        model.decide(syntheticRequest.copy(portfolioReview = true))
        val messages = server.captured.map { it.body.jsonObject.getValue("messages").jsonArray }
        messages.size shouldBe 2
        messages[0][0].toString() shouldNotContain "Портфельное ревью"
        messages[1][0].toString() shouldContain "Портфельное ревью"
        messages[1][0].toString() shouldNotContain "В вечерней сводке оцени"
        messages[1][0].toString() shouldContain "риск"
        messages[1][0].toString() shouldNotContain "Ты комментируешь уже рассчитанную сводку портфеля"
        messages[1][0].toString() shouldContain "Пиши по-русски"
        messages[1][0].toString() shouldContain "без разметки"
        messages[1][0].toString() shouldContain "Внутри review"
        messages[1][0].toString() shouldContain "без цифр"
        messages[0][0].toString() shouldNotContain "Внутри review"
        messages.forEach { message ->
            val prompt = message[0].jsonObject.getValue("content").jsonPrimitive.content
            prompt shouldContain "instrumentTypes"
            prompt shouldContain "PE_RATIO или DIVIDEND_YIELD"
            prompt shouldContain "ETF"
            prompt shouldContain "CLOSE_TO"
            prompt shouldContain "BOND_YIELD и CURVE_YIELD"
            prompt shouldContain "bondCurveRefs"
            prompt shouldContain "SELL требует LIMIT_EXCESS"
            prompt shouldContain "того же счёта и той же бумаги"
            prompt shouldNotContain "LIMIT_EXCESS обязателен только"
            prompt shouldNotContain "BUY требует valuation с BOND_YIELD"
        }
        messages[1][0].toString() shouldContain "без торгового предложения"
        messages[0][1] shouldBe messages[1][1]
    }

    @Test
    fun `model receives only admitted instrument types and existing public curve links`() {
        val issue = syntheticRequest.facts.first().copy(metric = FactMetric.BOND_YIELD, source = FactSource.MOEX_ISS,
            value = FactValue.Decimal("12".toBigDecimal(), FactUnit.PERCENT), dimension = null)
        val curve = issue.copy(id = "F2", metric = FactMetric.CURVE_YIELD, instrumentRef = null,
            accountRef = null, dimension = "1")
        val request = syntheticRequest.copy(
            facts = listOf(issue, curve), heldInstrumentRefs = setOf("I1"), candidateInstrumentRefs = setOf("CAND_1"),
            instrumentCodes = syntheticRequest.instrumentCodes + ("CAND_1" to "FUND"),
            instrumentTypes = mapOf("I1" to InstrumentType.BOND, "CAND_1" to InstrumentType.ETF),
            bondCurveRefs = mapOf("F1" to "F2"),
        )
        val input = Json.parseToJsonElement(DecisionJson.encode(request)).jsonObject
        input.getValue("instrumentTypes").jsonObject.mapValues { it.value.jsonPrimitive.content } shouldBe
            mapOf("I1" to "BOND", "CAND_1" to "ETF")
        input.getValue("bondCurveRefs").jsonObject.getValue("F1").jsonPrimitive.content shouldBe "F2"
        shouldThrow<IllegalArgumentException> {
            DecisionJson.encode(request.copy(instrumentTypes = mapOf("private-uid" to InstrumentType.SHARE)))
        }
        shouldThrow<IllegalArgumentException> {
            DecisionJson.encode(request.copy(bondCurveRefs = mapOf("F1" to "private-uid")))
        }
        shouldThrow<IllegalArgumentException> {
            DecisionJson.encode(request.copy(facts = listOf(issue, curve.copy(instrumentRef = "CAND_1"))))
        }
    }

    @Test
    fun `strict single request contains only scoped data and preserves decimal text`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }

        val result = adapter(server).decide(syntheticRequest)

        (result as Commentary.Valid).value.headline.single().evidence shouldContainExactly listOf("F1")
        server.captured.size shouldBe 1
        val request = server.captured.single()
        request.method shouldBe "POST"
        request.path shouldBe "/v1/chat/completions"
        request.authorization shouldBe "Bearer synthetic-secret"
        request.noCache shouldBe "true"
        request.body.jsonObject.getValue("model").jsonPrimitive.content shouldBe "synthetic-model"
        request.body.jsonObject.getValue("stream").jsonPrimitive.content shouldBe "false"
        request.body.jsonObject.getValue("reasoning_effort").jsonPrimitive.content shouldBe "high"
        val format = request.body.jsonObject.getValue("response_format").jsonObject
        format.getValue("type").jsonPrimitive.content shouldBe "json_schema"
        val schema = format.getValue("json_schema").jsonObject
        schema.getValue("name").jsonPrimitive.content shouldBe "digest_decisions_v10"
        request.body.toString() shouldContain "screenedCandidates"
        request.body.toString() shouldContain "HOLD и WATCH"
        schema.getValue("strict").jsonPrimitive.content shouldBe "true"
        val rootSchema = schema.getValue("schema").jsonObject
        rootSchema.getValue("type").jsonPrimitive.content shouldBe "object"
        rootSchema.getValue("required").jsonArray.map { it.jsonPrimitive.content } shouldContainExactly
            listOf("noMaterialChange", "headline", "changes", "watch", "trades", "review")
        rootSchema.getValue("additionalProperties").jsonPrimitive.content shouldBe "false"
        val schemaProperties = rootSchema.getValue("properties").jsonObject
        schemaProperties.keys shouldContainExactly setOf("noMaterialChange", "headline", "changes", "watch", "trades", "review")
        val watchSchema = schemaProperties.getValue("watch").jsonObject.getValue("items").jsonObject
        watchSchema.getValue("additionalProperties").jsonPrimitive.content shouldBe "false"
        watchSchema.getValue("required").jsonArray.map { it.jsonPrimitive.content } shouldContainExactly
            listOf("instrumentRef", "reason", "counterArgument", "uncertainty")
        rootSchema.getValue("$" + "defs").jsonObject.getValue("statement").jsonObject
            .getValue("required").jsonArray.map { it.jsonPrimitive.content } shouldContainExactly listOf("text", "evidence")
        val instructions = request.body.jsonObject.getValue("messages").jsonArray[0].jsonObject.getValue("content").jsonPrimitive.content
        instructions shouldContain "Не придумывай причины"
        instructions shouldContain "Что проверить"
        instructions shouldContain "Не используй в тексте названия технических метрик"
        instructions shouldContain "Локальные значения instrumentRef"
        val input = Json.parseToJsonElement(request.body.jsonObject.getValue("messages").jsonArray[1].jsonObject.getValue("content").jsonPrimitive.content).jsonObject
        request.body.toString() shouldContain "1000.01"
        request.body.toString() shouldNotContain "brokerAccountId"
        request.body.toString() shouldNotContain "fetchedAt"
        input.getValue("policy").jsonObject.getValue("status").jsonPrimitive.content shouldBe "DRAFT"
        input.getValue("instrumentCodes").jsonObject.getValue("I1").jsonPrimitive.content shouldBe "TEST1"
        val encodedFact = input.getValue("facts").jsonArray.single().jsonObject
        encodedFact.getValue("value").jsonPrimitive.content shouldBe "1000.01"
        encodedFact.getValue("observedAt").jsonPrimitive.content shouldBe "2026-12-07T12:00:00Z"
        encodedFact.getValue("priceBasis").jsonPrimitive.content shouldBe "MAIN_SESSION_CLOSE"
        encodedFact.getValue("accountRef").jsonPrimitive.content shouldBe "A1"
        encodedFact.getValue("instrumentRef").jsonPrimitive.content shouldBe "I1"
        encodedFact.getValue("dimension").jsonPrimitive.content shouldBe "total"
    }

    @Test
    fun `candidate with unknown or missing field returns typed invalid response`() {
        listOf(
            """{"noMaterialChange":true,"headline":[{"text":"Ситуация стабильна [F1]","evidence":["F1"],"lots":[]}],"changes":[],"watch":[]}""",
            """{"noMaterialChange":true,"headline":[{"text":"Ситуация стабильна [F1]"}],"changes":[],"watch":[]}""",
        ).forEach { content ->
            val server = server { exchange -> reply(exchange, 200, envelope(content)) }
            adapter(server).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.INVALID_RESPONSE)
            server.captured.size shouldBe 1
        }
    }

    @Test
    fun `duplicate candidate keys are rejected`() {
        val duplicate = """{"noMaterialChange":true,"noMaterialChange":false,"headline":[{"text":"Ситуация стабильна [F1]","evidence":["F1"]}],"changes":[],"watch":[]}"""
        val server = server { exchange -> reply(exchange, 200, envelope(duplicate)) }

        adapter(server).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.INVALID_RESPONSE)
        server.captured.size shouldBe 1
    }

    @Test
    fun `one request can wait for headers past the inherited read timeout within its call budget`() {
        val server = server { exchange ->
            Thread.sleep(150)
            reply(exchange, 200, envelope(candidate()))
        }
        val builder = OkHttpClient.Builder().readTimeout(40, TimeUnit.MILLISECONDS)
        val outcome = adapter(server, builder = builder).decide(syntheticRequest)
        server.requestCount.get() shouldBe 1
        (outcome is Commentary.Valid) shouldBe true
    }

    @Test
    fun `http failures surface a fixed category only and never retry`() {
        for ((status, reason) in listOf(
            401 to NoCommentary.HTTP_ERROR, 429 to NoCommentary.RATE_LIMITED,
            500 to NoCommentary.SERVER_ERROR, 503 to NoCommentary.SERVER_ERROR,
        )) {
            val server = server { exchange -> reply(exchange, status, "private upstream details", mapOf("Retry-After" to "0")) }
            val result = adapter(server).decide(syntheticRequest) as Commentary.Absent
            server.requestCount.get() shouldBe 1
            result.reason shouldBe reason
            result.toString() shouldNotContain "private"
        }
    }

    @Test
    fun `http failure keeps a safe status diagnostic for owner inspection`() {
        val server = server { exchange -> reply(exchange, 401, "provider details must stay hidden") }
        val port = adapter(server)

        port.decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.HTTP_ERROR)
        (port as ru.enzolu.invest.domain.port.DecisionResponseCapture).consumeLastResponse() shouldBe
            "HTTP status 401"
    }

    @Test
    fun `socket timeout and transport error are classified by type not exception text`() {
        val server = server { error("No request expected") }
        for ((error, expected) in listOf(java.net.SocketTimeoutException("secret") to NoCommentary.TIMEOUT,
            java.io.IOException("timeout private") to NoCommentary.NETWORK_ERROR)) {
            val builder = OkHttpClient.Builder().addInterceptor { throw error }
            val result = adapter(server, builder = builder).decide(syntheticRequest) as Commentary.Absent
            result.reason shouldBe expected
            server.requestCount.get() shouldBe 0
        }
    }

    @Test
    fun `refusal tool calls wrong finish and multiple choices fail closed`() {
        val responses = listOf(
            envelope(candidate(), refusal = "I cannot comply"),
            envelope(candidate(), toolCalls = true),
            envelope(candidate(), finishReason = "length"),
            envelope(candidate(), choices = 2),
            """{"choices":[],"choices":[]}""",
            envelope(candidate()) + " {}",
            "not-json",
        )
        responses.forEach { response ->
            val server = server { exchange -> reply(exchange, 200, response) }
            adapter(server).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.INVALID_ENVELOPE)
            server.captured.size shouldBe 1
        }
    }

    @Test
    fun `responses over decoded limit and provider failures return typed fallback once`() {
        val oversized = gzip(" ".repeat(65_537))
        val responses: List<(HttpExchange) -> Unit> = listOf(
            { exchange -> reply(exchange, 503, "busy", mapOf("Retry-After" to "0")) },
            { exchange -> reply(exchange, 200, "", mapOf("Content-Encoding" to "gzip"), oversized) },
            { exchange -> exchange.close() },
            { exchange -> Thread.sleep(500); runCatching { reply(exchange, 200, envelope(candidate())) }; Unit },
        )
        val reasons = listOf(NoCommentary.SERVER_ERROR, NoCommentary.RESPONSE_TOO_LARGE, NoCommentary.NETWORK_ERROR, NoCommentary.TIMEOUT)
        responses.forEachIndexed { index, respond ->
            val server = server(respond)
            val timeout = if (index == 3) Duration.ofMillis(100) else Duration.ofSeconds(2)
            adapter(server, timeout = timeout).decide(syntheticRequest) shouldBe Commentary.Absent(reasons[index])
            server.requestCount.get() shouldBe 1
        }
    }

    @Test
    fun `caller deadline returns while DNS waits and never sends after DNS resumes`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val dns = BlockedDns(server)
        val adapter = adapter(server, Duration.ofMillis(250), dns.builder)
        val decide = FutureTask { adapter.decide(syntheticRequest) to Thread.currentThread().isInterrupted }
        val caller = thread(isDaemon = true) { decide.run() }
        try {
            dns.entered.await(2, TimeUnit.SECONDS) shouldBe true
            decide.get(2, TimeUnit.SECONDS) shouldBe (Commentary.Absent(NoCommentary.TIMEOUT) to false)
        } finally {
            dns.release.complete(Unit)
            caller.join(2000)
        }
        dns.finished.await(2, TimeUnit.SECONDS) shouldBe true
        dns.attempts.get() shouldBe 0
        server.requestCount.get() shouldBe 0
    }

    @Test
    fun `caller interruption cancels blocked DNS wait and restores interrupt flag`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val dns = BlockedDns(server)
        val adapter = adapter(server, Duration.ofSeconds(5), dns.builder)
        val decide = FutureTask { adapter.decide(syntheticRequest) to Thread.currentThread().isInterrupted }
        val caller = thread(isDaemon = true) { decide.run() }
        try {
            dns.entered.await(2, TimeUnit.SECONDS) shouldBe true
            caller.interrupt()
            decide.get(2, TimeUnit.SECONDS) shouldBe (Commentary.Absent(NoCommentary.PROVIDER_FAILED) to true)
        } finally {
            dns.release.complete(Unit)
            caller.join(2000)
        }
        dns.finished.await(2, TimeUnit.SECONDS) shouldBe true
        dns.attempts.get() shouldBe 0
        server.requestCount.get() shouldBe 0
    }

    @Test
    fun `transport exception text cannot set caller interrupt flag`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val builder = OkHttpClient.Builder().addInterceptor { throw InterruptedIOException("thread interrupted") }
        try {
            adapter(server, builder = builder).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.NETWORK_ERROR)
            Thread.currentThread().isInterrupted shouldBe false
        } finally {
            Thread.interrupted()
        }
        server.requestCount.get() shouldBe 0
    }

    @Test
    fun `invalid retry header does not escape async dispatcher`() {
        val server = server { exchange ->
            reply(exchange, 503, "unavailable", headers = mapOf("Retry-After" to "999999999999"))
        }
        val escaped = CompletableFuture<Boolean>()
        val executor = object : ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(),
            { task -> Thread(task).apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> } } },
        ) {
            override fun afterExecute(task: Runnable, failure: Throwable?) {
                escaped.complete(failure != null)
            }
        }
        try {
            val builder = OkHttpClient.Builder().dispatcher(Dispatcher(executor))

            adapter(server, builder = builder).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.SERVER_ERROR)
            server.requestCount.get() shouldBe 1
            escaped.get(2, TimeUnit.SECONDS) shouldBe false
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `redirect is not followed`() {
        val server = server { exchange ->
            exchange.responseHeaders.add("Location", "/v1/chat/completions/redirect")
            reply(exchange, 302, "redirect")
        }

        adapter(server).decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.HTTP_ERROR)
        server.requestCount.get() shouldBe 1
    }

    @Test
    fun `request exactly at byte limit is sent and multibyte request one byte over skips provider call`() {
        val emptyDimension = syntheticRequest.copy(
            facts = listOf(syntheticRequest.facts.single().copy(dimension = "")),
        )
        val baseSize = DecisionJson.encode(emptyDimension).toByteArray(UTF_8).size
        val exactRequest = emptyDimension.copy(
            facts = listOf(emptyDimension.facts.single().copy(dimension = "x".repeat(65_536 - baseSize))),
        )
        DecisionJson.encode(exactRequest).toByteArray(UTF_8).size shouldBe 65_536
        val tooLargeBytes = 65_537 - baseSize
        val multibyte = "я".repeat(tooLargeBytes / 2) + if (tooLargeBytes % 2 == 1) "x" else ""
        val oversizedRequest = emptyDimension.copy(
            facts = listOf(emptyDimension.facts.single().copy(dimension = multibyte)),
        )
        DecisionJson.encode(oversizedRequest).toByteArray(UTF_8).size shouldBe 65_537

        val acceptedServer = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        adapter(acceptedServer).canIncludeScreen(exactRequest) shouldBe true
        adapter(acceptedServer).canIncludeScreen(oversizedRequest) shouldBe false
        acceptedServer.requestCount.get() shouldBe 0
        (adapter(acceptedServer).decide(exactRequest) as Commentary.Valid).value.headline.size shouldBe 1
        acceptedServer.requestCount.get() shouldBe 1

        val rejectedServer = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        adapter(rejectedServer).decide(oversizedRequest) shouldBe Commentary.Absent(NoCommentary.INPUT_TOO_LARGE)
        rejectedServer.requestCount.get() shouldBe 0
    }

    @Test
    fun `timeout must be at least one millisecond and no greater than two minutes`() {
        val baseUrl = URI("https://example.invalid/v1")
        val invalidTimeouts = listOf(
            Duration.ZERO,
            Duration.ofNanos(-1),
            Duration.ofNanos(999_999),
            Duration.ofMinutes(2).plusNanos(1),
            Duration.ofSeconds(121),
        )

        invalidTimeouts.forEach { timeout ->
            val failure = shouldThrow<IllegalArgumentException> {
                OmniRouteDecisionAdapter(baseUrl, "synthetic-secret", "synthetic-model", timeout)
            }
            failure.message shouldNotContain "synthetic-secret"
            failure.message shouldNotContain "synthetic-model"
        }
        OmniRouteDecisionAdapter(baseUrl, "synthetic-secret", "synthetic-model", Duration.ofMinutes(2))
    }

    @Test
    fun `default request gives both read and call two minutes without retrying`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val readMillis = AtomicInteger()
        val callMillis = AtomicInteger()
        val builder = OkHttpClient.Builder().addInterceptor { chain ->
            readMillis.set(chain.readTimeoutMillis())
            callMillis.set(TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos()).toInt())
            chain.proceed(chain.request())
        }
        val adapter = OmniRouteDecisionAdapter(server.baseUri, "synthetic-secret", "synthetic-model", builder = builder)

        (adapter.decide(syntheticRequest) is Commentary.Valid) shouldBe true
        readMillis.get() shouldBe 120_000
        callMillis.get() shouldBe 120_000
        server.requestCount.get() shouldBe 1
    }

    @Test
    fun `default timeout allows a bounded local request`() {
        val server = server { exchange -> reply(exchange, 200, envelope(candidate())) }
        val adapter = OmniRouteDecisionAdapter(server.baseUri, "synthetic-secret", "synthetic-model")

        (adapter.decide(syntheticRequest) as Commentary.Valid).value.headline.single().text shouldBe "Ситуация стабильна [F1]"
        server.requestCount.get() shouldBe 1
    }

    @Test
    fun `missing credentials model or invalid base URL fails without revealing configuration`() {
        val invalid = listOf(
            { OmniRouteDecisionAdapter(URI("https://example.invalid/v1"), "", "synthetic-model") },
            { OmniRouteDecisionAdapter(URI("https://example.invalid/v1"), "synthetic-secret", " ") },
            { OmniRouteDecisionAdapter(URI("https://example.invalid/v1?token=hidden"), "synthetic-secret", "synthetic-model") },
            { OmniRouteDecisionAdapter(URI("https://example.invalid/v1%2f"), "synthetic-secret", "synthetic-model") },
        )

        invalid.forEach { create ->
            val failure = shouldThrow<IllegalArgumentException>(create)
            failure.message shouldNotContain "synthetic-secret"
            failure.message shouldNotContain "synthetic-model"
            failure.message shouldNotContain "hidden"
        }
    }

    @Test
    fun `all provider routes share reservations and rejected requests never reach HTTP`() {
        val tasks = mutableListOf<LlmTask>()
        val usage = mutableListOf<LlmUsage>()
        val ledger = object : LlmLedger {
            override fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int): Long? {
                if (tasks.size >= limit) return null
                tasks.add(task)
                return tasks.size.toLong()
            }
            override fun finish(id: Long, result: LlmUsage) { usage.add(result) }
            override fun calls(day: LocalDate) = emptyList<LlmCall>()
        }
        val meter = CallMeter(ledger, Clock.systemUTC(), 4)
        val data = envelope(candidate()).dropLast(1) +
            ""","usage":{"prompt_tokens":42,"completion_tokens":9,"prompt_tokens_details":{"cached_tokens":21}}}"""
        val endpoint = server { reply(it, 200, data, mapOf("X-OmniRoute-Response-Cost" to "0.001234567")) }
        val adapter = OmniRouteDecisionAdapter(endpoint.baseUri, "test", "model", meter = meter)
        adapter.decide(syntheticRequest)
        usage.single() shouldBe LlmUsage(true, "0.001234567".toBigDecimal(), 42, 9, 21)
        val denied = server { reply(it, 429, "private-error", mapOf("X-OmniRoute-Response-Cost" to "-1")) }
        val ideas = OmniRouteIdeas(denied.baseUri, "test", "other", meter = meter)
        val item = IdeaCase(IdeaKind.SHARE, setOf(IdeaSupport.TTM_PROFIT), setOf(IdeaRisk.EARNINGS_CYCLE))
        ideas.review(emptyList())
        ideas.review(listOf(item))
        val key = OmniRouteKeyRate(denied.baseUri, "test", "model", meter)
        key.findTable() shouldBe false
        key.extract("test") shouldBe null
        tasks shouldBe listOf(LlmTask.DIGEST, LlmTask.IDEAS, LlmTask.SEARCH, LlmTask.EXTRACTION)
        usage.drop(1) shouldBe List(3) { LlmUsage(false) }
        val chat = OmniRouteAssistant(denied.baseUri, "test", "m", "s", "high", meter)
        val question = Explanation(setOf(Topic.MARKET), setOf(Signal.DATED), false)
        chat.explain(question) shouldBe ExplanationResult.Failure.LIMIT
        chat.explain(question.copy(deep = true)) shouldBe ExplanationResult.Failure.LIMIT
        adapter.decide(syntheticRequest) shouldBe Commentary.Absent(NoCommentary.DAILY_LIMIT)
        ideas.review(listOf(item)) shouldBe null
        key.findTable() shouldBe false
        key.extract("test") shouldBe null
        endpoint.captured.size shouldBe 1
        denied.captured.size shouldBe 2
    }

    private fun adapter(
        server: LocalServer,
        timeout: Duration = Duration.ofSeconds(2),
        builder: OkHttpClient.Builder = OkHttpClient.Builder(),
    ) = OmniRouteDecisionAdapter(server.baseUri, "synthetic-secret", "synthetic-model", timeout, builder)

    // A synthetic proxy hostname forces DNS even though the request and its only possible route are loopback.
    private class BlockedDns(server: LocalServer) {
        val entered = CountDownLatch(1)
        val release = CompletableFuture<Unit>()
        val finished = CountDownLatch(1)
        val attempts = AtomicInteger()
        val builder = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("blocked.invalid", server.baseUri.port)))
            .dns { name ->
                check(name == "blocked.invalid")
                entered.countDown()
                release.join()
                listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            }
            .eventListener(object : EventListener() {
                override fun requestHeadersStart(call: Call) { attempts.incrementAndGet() }
                override fun callEnd(call: Call) { finished.countDown() }
                override fun callFailed(call: Call, ioe: java.io.IOException) { finished.countDown() }
            })
    }

    private fun server(handler: (HttpExchange) -> Unit): LocalServer {
        val captured = mutableListOf<CapturedRequest>()
        val requestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { task -> Thread(task, "omniroute-test").apply { isDaemon = true } }
        server.createContext("/v1/chat/completions") { exchange ->
            requestCount.incrementAndGet()
            val bytes = exchange.requestBody.use { it.readAllBytes() }
            captured += CapturedRequest(
                exchange.requestMethod,
                exchange.requestURI.path,
                exchange.requestHeaders.getFirst("Authorization"),
                exchange.requestHeaders.getFirst("X-OmniRoute-No-Cache"),
                Json.parseToJsonElement(bytes.toString(UTF_8)),
            )
            handler(exchange)
        }
        server.start()
        servers += server
        return LocalServer(URI("http://127.0.0.1:${server.address.port}/v1"), captured, requestCount)
    }

    private fun reply(
        exchange: HttpExchange,
        status: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
        bytes: ByteArray = body.toByteArray(UTF_8),
    ) {
        headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun envelope(
        content: String,
        finishReason: String = "stop",
        choices: Int = 1,
        refusal: String? = null,
        toolCalls: Boolean = false,
    ): String = buildJsonObject {
        putJsonArray("choices") {
            repeat(choices) {
                add(buildJsonObject {
                    put("finish_reason", finishReason)
                    putJsonObject("message") {
                        put("role", "assistant")
                        put("content", content)
                        refusal?.let { put("refusal", it) }
                        if (toolCalls) putJsonArray("tool_calls") { add(buildJsonObject { put("id", "call-1") }) }
                    }
                })
            }
        }
    }.toString()

    private fun candidate() = buildJsonObject {
        put("noMaterialChange", true)
        putJsonArray("headline") {
            add(buildJsonObject {
                put("text", "Ситуация стабильна [F1]")
                putJsonArray("evidence") { add(JsonPrimitive("F1")) }
            })
        }
        putJsonArray("changes") { }
        putJsonArray("watch") { }
        putJsonArray("trades") { }
    }.toString()

    private fun gzip(text: String): ByteArray = ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(text.toByteArray(UTF_8)) }
        output.toByteArray()
    }

    private val syntheticRequest = DecisionRequest(
        facts = listOf(
            Fact(
                id = "F1",
                metric = FactMetric.TOTAL,
                value = FactValue.Decimal(java.math.BigDecimal("1000.01"), FactUnit.MONEY, CurrencyCode.RUB),
                source = FactSource.TINVEST,
                date = LocalDate.parse("2026-12-07"),
                observedAt = Instant.parse("2026-12-07T12:00:00Z"),
                priceBasis = PriceBasis.MAIN_SESSION_CLOSE,
                accountRef = "A1",
                instrumentRef = "I1",
                dimension = "total",
            ),
        ),
        instrumentCodes = mapOf("I1" to "TEST1"),
        policy = PolicyContext(
            status = PolicyStatus.DRAFT,
            allocation = mapOf(AssetClass.SHARES to Band(Ratio.ofPercent("50"), Ratio.ofPercent("5"))),
            maxDrawdownAlert = Ratio.ofPercent("20"),
        ),
    )

    private data class CapturedRequest(
        val method: String,
        val path: String,
        val authorization: String?,
        val noCache: String?,
        val body: JsonElement,
    )

    private data class LocalServer(
        val baseUri: URI,
        val captured: MutableList<CapturedRequest>,
        val requestCount: AtomicInteger,
    )

    @Test fun `assistant tiers use a single enum projection and reject extra output`() {
        val endpoint = server { reply(it, 200, envelope("""{"text":"Сверьте дату снимка."}""")) }
        val model = OmniRouteAssistant(endpoint.baseUri, "test-key", "medium", "strong", "high")
        val request = Explanation(setOf(Topic.QUOTE), setOf(Signal.DATED), false)
        for (deep in listOf(false, true)) {
            model.explain(request.copy(deep = deep)) shouldBe ExplanationResult.Text("Сверьте дату снимка.")
        }
        endpoint.captured.map { it.body.jsonObject["model"] } shouldBe listOf(JsonPrimitive("medium"), JsonPrimitive("strong"))
        endpoint.captured.map { it.body.jsonObject["reasoning_effort"] } shouldBe
            listOf(JsonPrimitive("high"), JsonPrimitive("high"))
        for (post in endpoint.captured) {
            val user = post.body.jsonObject.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
            user shouldBe "INTERPRET|QUOTE|DATED"
        }
        val bad = server { reply(it, 200, envelope("""{"text":"вывод","trade":"BUY"}""")) }
        OmniRouteAssistant(bad.baseUri, "test-key", "m", "s", "").explain(request) shouldBe ExplanationResult.Failure.UNAVAILABLE
        bad.captured.size shouldBe 1
    }

    @Test fun `idea requests carry only fixed signals and decode a separate strict contract`() {
        val content = """{"ideas":[{"ref":"I1","action":"WATCH","support":"TTM_PROFIT","risk":"EARNINGS_CYCLE"}]}"""
        val endpoint = server { reply(it, 200, envelope(content)) }
        val advisor = OmniRouteIdeas(endpoint.baseUri, "test-key", "test-model", reasoningEffort = "high")
        val item = IdeaCase(IdeaKind.SHARE, setOf(IdeaSupport.TTM_PROFIT), setOf(IdeaRisk.EARNINGS_CYCLE))
        advisor.review(listOf(item)) shouldBe listOf(
            IdeaThesis("I1", IdeaAction.WATCH, IdeaSupport.TTM_PROFIT, IdeaRisk.EARNINGS_CYCLE))
        advisor.review(emptyList()) shouldBe null
        advisor.review(List(6) { item }) shouldBe null
        val request = endpoint.captured.single()
        request.noCache shouldBe "true"
        val body = request.body.jsonObject
        body.getValue("model").jsonPrimitive.content shouldBe "test-model"
        body["reasoning_effort"] shouldBe JsonPrimitive("high")
        val input = body.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        Json.parseToJsonElement(input) shouldBe Json.parseToJsonElement(
            """[{"ref":"I1","kind":"SHARE","supports":["TTM_PROFIT"],"risks":["EARNINGS_CYCLE"]}]""")
        val schema = body.getValue("response_format").jsonObject.getValue("json_schema").jsonObject
        schema.getValue("name").jsonPrimitive.content shouldBe "ideas_v1"
        for (bad in listOf(content.replace("WATCH", "BUY"), content.replace("TTM_PROFIT", "unknown"),
            content.replace("\"ref\":", "\"ref\":\"I2\",\"ref\":"), content.replace("\"risk\":", "\"text\":\"buy\",\"risk\":"),
            content + " {}", "not-json")) {
            val broken = server { reply(it, 200, envelope(bad)) }
            OmniRouteIdeas(broken.baseUri, "test-key", "test-model").review(listOf(item)) shouldBe null
            broken.captured.size shouldBe 1
        }
    }

    @Test fun `idea effort defaults to high and invalid options never reach transport`() {
        val endpoint = server { reply(it, 503, "failed") }
        val item = IdeaCase(IdeaKind.FUND, setOf(IdeaSupport.LIQUIDITY), setOf(IdeaRisk.TRACKING))
        OmniRouteIdeas(endpoint.baseUri, "key", "model").review(listOf(item)) shouldBe null
        endpoint.captured.single().body.jsonObject["reasoning_effort"] shouldBe JsonPrimitive("high")
        shouldThrow<IllegalArgumentException> { OmniRouteIdeas(endpoint.baseUri, "key", "model", "unknown") }
        endpoint.captured.size shouldBe 1
    }
}
