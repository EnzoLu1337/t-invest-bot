package ru.enzolu.invest.digest.decision

import io.kotest.matchers.shouldBe
import ru.enzolu.invest.domain.review.ValidationFailure
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicyParser
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

class DecisionValidatorTest {
    private val today = LocalDate.parse("2026-12-08")
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val policy = (PolicyParser.parse(Files.readString(Path.of("../config/policy.example.yaml"))) as PolicyLoad.Loaded).policy

    private fun inputSheet(facts: List<Fact>) = FactSheet(
        today, now,
        listOf(DigestAccount("A1", BrokerAccountType.BROKERAGE, today, now, emptyList(), emptyList(), emptySet())),
        emptyList(), facts, emptySet(), emptyList(), PolicyStatus.APPROVED, true,
    )

    private fun fact(
        id: String,
        metric: FactMetric = FactMetric.MARKET_VALUE,
        date: LocalDate = today,
        source: FactSource = FactSource.TINVEST,
        dimension: String? = null,
        accountRef: String? = "A1",
        instrumentRef: String? = "I1",
        value: FactValue = FactValue.Decimal(BigDecimal("1000"), FactUnit.MONEY, ru.enzolu.invest.domain.money.CurrencyCode.RUB),
    ) = Fact(id, metric, value, source, date, accountRef = accountRef, instrumentRef = instrumentRef, dimension = dimension)

    private fun request() = DecisionRequest(
        facts = listOf(fact("F1"), fact("F2", accountRef = null, instrumentRef = null, source = FactSource.CBR)),
        instrumentCodes = mapOf("I1" to "RU000A1"),
        policy = PolicyContext(
            policy.status,
            policy.strategic.allocation,
            policy.strategic.maxDrawdownAlert,
        ),
    )

    private fun candidate(
        headline: List<EvidenceStatement> = listOf(EvidenceStatement("Наблюдение [F1]", listOf("F1"))),
        changes: List<EvidenceStatement> = emptyList(),
        watch: List<WatchEntry> = emptyList(),
        noMaterialChange: Boolean = false,
    ) = DecisionSet(noMaterialChange, headline, changes, watch)

    @Test
    fun `each headline and each watch entry stays within one account`() {
        val scoped = request().copy(facts = listOf(fact("F1"), fact("F2", accountRef = "A2")))
        val first = EvidenceStatement("Стоимость [F1]", listOf("F1"))
        val second = EvidenceStatement("Оценка [F2]", listOf("F2"))
        val combined = EvidenceStatement("Общая оценка [F1] и [F2]", listOf("F1", "F2"))
        DecisionValidator.validate(scoped, candidate(headline = listOf(combined))) shouldBe null
        val cross = WatchEntry("I1", first, second, first)
        DecisionValidator.validate(scoped, candidate(watch = listOf(cross))) shouldBe null
        val separate = candidate(headline = listOf(first, second))
        DecisionValidator.validate(scoped, separate) shouldBe separate
    }

    @Test
    fun `provider never sees orphan bond dates or expired session facts`() {
        val event = fact("F1", FactMetric.EVENT_DATE, source = FactSource.MOEX_ISS, value = FactValue.Day(today.plusDays(2)))
        val stale = fact("F2", FactMetric.CLOSE_TO, date = today.minusDays(10), source = FactSource.MOEX_ISS,
            instrumentRef = null, value = FactValue.Day(today.minusDays(10)))
        val sheet = inputSheet(emptyList()).copy(facts = listOf(event, stale), instruments = listOf(DigestInstrument("I1", "TEST", "private")))
        DigestInput(sheet, policy, emptyMap()).modelRequest()!!.facts shouldBe emptyList()
    }

    @Test
    fun `model request exposes codes for screened candidates`() {
        val screened = ReviewCandidate(
            instrumentRef = "I2",
            code = "RU000A2",
            accountRef = "A1",
            held = false,
            evidence = listOf(ReviewEvidence("F3", ReviewEvidenceSource.CANDIDATE_SCREEN, today,
                accountRef = "A1", instrumentRef = "I2", metric = "SCREEN_SCORE")),
            coverage = ReviewCoverage.PARTIAL,
        )
        val request = DigestInput(inputSheet(emptyList()), policy, emptyMap())
            .withReviewCandidates(listOf(screened))
            .modelRequest(includeScreenedCandidates = true)!!

        request.instrumentCodes["I2"] shouldBe "RU000A2"
        request.screenedCandidates.single().instrumentRef shouldBe "I2"
    }

    @Test
    fun `headline cannot use a level to claim no change or contradict an available comparison`() {
        fun headline(text: String) = candidate(headline = listOf(EvidenceStatement(text, listOf("F1"))))
        DecisionValidator.validate(request(), headline("Существенных изменений не выявлено. Стоимость [F1].")) shouldBe null
        val facts = listOf(fact("F1", FactMetric.TOTAL, instrumentRef = null),
            fact("F2", FactMetric.FLOW_ADJUSTED_CHANGE, instrumentRef = null))
        val compared = request().copy(facts = facts, instrumentCodes = emptyMap())
        DecisionValidator.validate(compared, headline("Предыдущего сопоставимого среза портфеля нет. Сейчас [F1].")) shouldBe null
        val supported = headline("Текущая стоимость [F1]").copy(noMaterialChange = true)
        DecisionValidator.validate(compared, supported) shouldBe supported
    }

    @Test
    fun `change needs a cited comparison and cannot repeat headline or infer stability from a level`() {
        val change = EvidenceStatement("Стоимость изменилась на [F1]", listOf("F1"))
        val result = candidate(changes = listOf(change))
        DecisionValidator.validate(request(), result) shouldBe null
        DecisionValidator.validate(request(), candidate(noMaterialChange = true)) shouldBe null
        val comparison = request().copy(facts = listOf(fact("F1", FactMetric.VALUE_CHANGE, instrumentRef = null)), instrumentCodes = emptyMap())
        DecisionValidator.validate(comparison, result) shouldBe result
        val mixed = comparison.copy(facts = comparison.facts + fact("F2", FactMetric.TOTAL, accountRef = "A2", instrumentRef = null))
        DecisionValidator.validate(mixed, candidate(noMaterialChange = true)) shouldBe null
        val wrongValue = EvidenceStatement("Изменение [F2]", listOf("F1", "F2"))
        DecisionValidator.validate(mixed, candidate(changes = listOf(wrongValue))) shouldBe null
        DecisionValidator.validate(comparison, result.copy(headline = listOf(change))) shouldBe null
    }

    @Test
    fun `change may describe unchanged account when comparison metrics are cited`() {
        val comparison = request().copy(
            facts = listOf(
                fact("F1", FactMetric.TOTAL, instrumentRef = null),
                fact("F2", FactMetric.VALUE_CHANGE, instrumentRef = null),
                fact("F3", FactMetric.FLOW_ADJUSTED_CHANGE, instrumentRef = null),
            ),
            instrumentCodes = emptyMap(),
        )
        val unchanged = candidate(
            changes = listOf(EvidenceStatement("Счёт A1: показатели не изменились [F2] и [F3]", listOf("F2", "F3"))),
        )

        DecisionValidator.validate(comparison, unchanged) shouldBe unchanged
    }

    @Test
    fun `watch reason must cite evidence scoped to watched instrument`() {
        val validHeadline = EvidenceStatement("Общий факт [F2]", listOf("F2"))
        val watch = WatchEntry(
            "I1",
            EvidenceStatement("Причина [F2]", listOf("F2")),
            EvidenceStatement("Возражение [F1]", listOf("F1")),
            EvidenceStatement("Неопределённость [F1]", listOf("F1")),
        )

        DecisionValidator.validate(request(), candidate(headline = listOf(validHeadline), watch = listOf(watch))) shouldBe null
    }

    @Test
    fun `review accepts supported sell and replacement while rejecting uncited cross account input`() {
        val sell = ReviewDecision(
            ReviewAction.SELL, "A1", "I1", null,
            EvidenceStatement("Тезис по бумаге ухудшился [F1]", listOf("F1")),
            EvidenceStatement("Сигнал может восстановиться [F1]", listOf("F1")),
            EvidenceStatement("Нужна новая проверка [F1]", listOf("F1")),
        )
        val replacement = ReviewDecision(
            ReviewAction.REPLACE, "A1", "I1", "I2",
            EvidenceStatement("Замена снижает риск [F1] [F3]", listOf("F1", "F3")),
            EvidenceStatement("У новой бумаги есть собственные риски [F3]", listOf("F3")),
            EvidenceStatement("Сопоставить цены перед действием [F3]", listOf("F3")),
        )
        val scoped = request().copy(
            facts = request().facts + fact("F3", instrumentRef = "I2") + fact("F4", accountRef = "A2", instrumentRef = "I2"),
            instrumentCodes = mapOf("I1" to "RU000A1", "I2" to "RU000A2"),
            heldInstrumentRefs = setOf("I1"), candidateInstrumentRefs = setOf("I2"),
        )
        val result = DecisionValidator.validate(scoped, candidate().copy(review = listOf(sell, replacement)))
        result?.review shouldBe listOf(sell, replacement)
        val invalid = replacement.copy(replacementInstrumentRef = "I1")
        DecisionValidator.validateDetailed(scoped, candidate().copy(review = listOf(sell, invalid))).failure shouldBe
            ValidationFailure("INVALID_REPLACEMENT", "review", 2)

        val crossAccount = replacement.copy(reason = EvidenceStatement("Замена [F4]", listOf("F4")))
        DecisionValidator.validate(scoped, candidate().copy(review = listOf(crossAccount))) shouldBe null
    }

    @Test
    fun `review buy is accepted only for an admitted outside candidate`() {
        val scoped = request().copy(
            facts = request().facts + fact("F3", instrumentRef = "I2"),
            instrumentCodes = mapOf("I1" to "RU000A1", "I2" to "RU000A2"),
            heldInstrumentRefs = setOf("I1"), candidateInstrumentRefs = setOf("I2"),
        )
        val buy = ReviewDecision(
            ReviewAction.BUY, "A1", "I2", null,
            EvidenceStatement("Новая бумага соответствует цели [F3]", listOf("F3")),
            EvidenceStatement("Цена может измениться [F3]", listOf("F3")),
            EvidenceStatement("Нужна локальная проверка [F3]", listOf("F3")),
        )

        DecisionValidator.validate(scoped, candidate().copy(review = listOf(buy)))?.review shouldBe listOf(buy)
        DecisionValidator.validate(scoped, candidate().copy(review = listOf(buy.copy(instrumentRef = "I3")))) shouldBe null
        DecisionValidator.validate(scoped, candidate().copy(review = listOf(buy.copy(accountRef = "A2")))) shouldBe null
    }

    @Test
    fun `review buy cannot promote a partial screened candidate`() {
        val screened = ReviewCandidate(
            instrumentRef = "I2",
            code = "RU000A2",
            accountRef = "A1",
            held = false,
            evidence = listOf(ReviewEvidence("F3", ReviewEvidenceSource.CANDIDATE_SCREEN, today,
                accountRef = "A1", instrumentRef = "I2", metric = FactMetric.MARKET_VALUE.name)),
            coverage = ReviewCoverage.PARTIAL,
        )
        val scoped = request().copy(
            facts = request().facts + fact("F3", instrumentRef = "I2"),
            instrumentCodes = mapOf("I1" to "RU000A1", "I2" to "RU000A2"),
            heldInstrumentRefs = setOf("I1"), candidateInstrumentRefs = setOf("I2"),
            screenedCandidates = listOf(screened),
        )
        val buy = ReviewDecision(
            ReviewAction.BUY, "A1", "I2", null,
            EvidenceStatement("Новая бумага соответствует цели [F3]", listOf("F3")),
            EvidenceStatement("Цена может измениться [F3]", listOf("F3")),
            EvidenceStatement("Нужна локальная проверка [F3]", listOf("F3")),
        )

        DecisionValidator.validate(scoped, candidate().copy(review = listOf(buy))) shouldBe null
        DecisionValidator.validate(scoped.copy(screenedCandidates = listOf(screened.copy(coverage = ReviewCoverage.VERIFIED))),
            candidate().copy(review = listOf(buy)))?.review shouldBe listOf(buy)
    }

    @Test
    fun `screen-only candidate may be watched but cannot become a buy`() {
        val screened = ReviewCandidate(
            instrumentRef = "I2",
            code = "RU000A2",
            accountRef = "A1",
            held = false,
            evidence = listOf(ReviewEvidence("F3", ReviewEvidenceSource.CANDIDATE_SCREEN, today,
                accountRef = "A1", instrumentRef = "I2", metric = "SCREEN_SCORE")),
            coverage = ReviewCoverage.PARTIAL,
        )
        val scoped = request().copy(
            instrumentCodes = mapOf("I1" to "RU000A1", "I2" to "RU000A2"),
            heldInstrumentRefs = setOf("I1"),
            screenedCandidates = listOf(screened),
        )
        val watch = ReviewDecision(
            ReviewAction.WATCH, "A1", "I2", null,
            EvidenceStatement("Кандидат требует проверки [F3]", listOf("F3")),
            EvidenceStatement("Покрытие пока неполное [F3]", listOf("F3")),
            EvidenceStatement("Проверить цену и профиль [F3]", listOf("F3")),
        )
        val buy = watch.copy(action = ReviewAction.BUY)
        DecisionValidator.validateDetailed(scoped, candidate().copy(review = listOf(buy))).failure shouldBe
            ValidationFailure("UNADMITTED_ACTION", "review", 1)

        DecisionValidator.validate(scoped, candidate().copy(review = listOf(watch)))?.review shouldBe listOf(watch)
        DecisionValidator.validate(scoped, candidate().copy(review = listOf(buy))) shouldBe null
        DecisionValidator.validate(
            scoped.copy(screenedCandidates = listOf(screened.copy(coverage = ReviewCoverage.UNAVAILABLE))),
            candidate().copy(review = listOf(watch)),
        ) shouldBe null
    }

    @Test
    fun `rejects English-only commentary and accepts Russian prose with Latin term`() {
        val english = candidate(headline = listOf(EvidenceStatement("Market rose [F1]", listOf("F1"))))
        val oneRussianLetter = candidate(headline = listOf(EvidenceStatement("I [F1]", listOf("F1"))))
        val russian = candidate(headline = listOf(EvidenceStatement("Рынок вырос после earnings [F1]", listOf("F1"))))

        DecisionValidator.validate(request(), english) shouldBe null
        DecisionValidator.validate(request(), oneRussianLetter) shouldBe null
        DecisionValidator.validate(request(), russian)?.headline?.single()?.text shouldBe russian.headline.single().text
    }

    @Test
    fun `instrument code is allowed only as exact token and matching evidence permits it`() {
        val valid = candidate(headline = listOf(EvidenceStatement("Код RU000A1 [F1]", listOf("F1"))))
        val prefixed = candidate(headline = listOf(EvidenceStatement("Код XRU000A1 [F1]", listOf("F1"))))

        DecisionValidator.validate(request(), valid) shouldBe valid
        DecisionValidator.validate(request(), prefixed) shouldBe null
    }

    @Test
    fun `sentence punctuation after a cited code does not allow suffixes or unrelated numbers`() {
        val scoped = request().copy(heldInstrumentRefs = setOf("I1"), portfolioReview = true)
        fun check(text: String) = DecisionValidator.validateDetailed(scoped, candidate().copy(review = listOf(
            ReviewDecision(ReviewAction.WATCH, "A1", "I1",
                reason = EvidenceStatement(text, listOf("F1")),
                counterArgument = EvidenceStatement("Оценка может измениться", listOf("F1")),
                uncertainty = EvidenceStatement("Проверить цену", listOf("F1"))),
        )))
        check("Проверить счёт A1. Пересмотреть позицию RU000A1.").failure shouldBe null
        for (invalid in listOf("RU000A1.OTHER", "XRU000A1.", "RU000A1/NEW", "RU000A1-OLD", "A1.2",
            "A1. Доходность 5%", "A2.", "I1.", "F1.", "RU000A2.")) {
            check("Проверить $invalid").failure shouldBe ValidationFailure("UNSUPPORTED_NUMBER", "review", 1)
        }
    }

    @Test
    fun `cited local account reference is allowed in prose`() {
        val account = candidate(headline = listOf(EvidenceStatement("Счёт A1: наблюдение [F1]", listOf("F1"))))

        DecisionValidator.validate(request(), account) shouldBe account
    }

    @Test
    fun `scoped draft commentary with dated comparison and watch event is accepted`() {
        val facts = listOf(
            fact("F224", FactMetric.OUTSIDE_BAND, accountRef = "A1", instrumentRef = null),
            fact("F227", FactMetric.OUTSIDE_BAND, accountRef = "A1", instrumentRef = null),
            fact("F230", FactMetric.OUTSIDE_BAND, accountRef = "A1", instrumentRef = null),
            fact("F438", FactMetric.CASH_SHARE, accountRef = "A3", instrumentRef = null),
            fact("F455", FactMetric.OUTSIDE_BAND, accountRef = "A3", instrumentRef = null),
            fact("F458", FactMetric.OUTSIDE_BAND, accountRef = "A3", instrumentRef = null),
            fact("F461", FactMetric.OUTSIDE_BAND, accountRef = "A3", instrumentRef = null),
            fact("F464", FactMetric.OUTSIDE_BAND, accountRef = "A3", instrumentRef = null),
            fact("F69", FactMetric.COMPARISON_FROM, accountRef = "A1", instrumentRef = null),
            fact("F71", FactMetric.VALUE_CHANGE, accountRef = "A1", instrumentRef = null),
            fact("F72", FactMetric.NET_EXTERNAL_FLOW, accountRef = "A1", instrumentRef = null),
            fact("F73", FactMetric.FLOW_ADJUSTED_CHANGE, accountRef = "A1", instrumentRef = null),
            fact("F439", FactMetric.COMPARISON_FROM, accountRef = "A3", instrumentRef = null),
            fact("F441", FactMetric.VALUE_CHANGE, accountRef = "A3", instrumentRef = null),
            fact("F442", FactMetric.NET_EXTERNAL_FLOW, accountRef = "A3", instrumentRef = null),
            fact("F443", FactMetric.FLOW_ADJUSTED_CHANGE, accountRef = "A3", instrumentRef = null),
            fact("F378", FactMetric.EVENT_DATE, accountRef = "A1", instrumentRef = "I16"),
            fact("F380", FactMetric.EVENT_AMOUNT, accountRef = "A1", instrumentRef = "I16"),
        )
        val scoped = request().copy(facts = facts, instrumentCodes = mapOf("I16" to "SU26250RMFS9"))
        val result = candidate(
            headline = listOf(
                EvidenceStatement("A1: черновые лимиты требуют условной трактовки; CASH выше границы, BONDS и SHARES ниже.",
                    listOf("F224", "F227", "F230")),
                EvidenceStatement("A3: текущая структура полностью денежная и отклонена от границ по всем классам.",
                    listOf("F438", "F455", "F458", "F461", "F464")),
            ),
            changes = listOf(
                EvidenceStatement("A1: изменение за период [F69] полностью отражено FLOW_ADJUSTED_CHANGE; внешних переводов за период нет.",
                    listOf("F69", "F71", "F72", "F73")),
                EvidenceStatement("A3: за период [F439] изменение стоимости отсутствует, внешних переводов также нет.",
                    listOf("F439", "F441", "F442", "F443")),
            ),
            watch = listOf(
                WatchEntry(
                    "I16",
                    EvidenceStatement("По SU26250RMFS9 в A1 есть купонное событие по графику с датой и суммой.", listOf("F378", "F380")),
                    EvidenceStatement("Событие по графику не гарантирует получение выплаты.", listOf("F378", "F380")),
                    EvidenceStatement("Что проверить: зачисление суммы после даты события.", listOf("F378", "F380")),
                ),
            ),
        )

        DecisionValidator.validate(scoped, result) shouldBe result
    }

    @Test
    fun `invalid placeholders numerals controls and empty evidence reject full candidate`() {
        val invalidTexts = listOf("[F3]", "[F01]", "１２", "[-F1]", "строка\n[F1]")

        invalidTexts.forEach { text ->
            DecisionValidator.validate(request(), candidate(headline = listOf(EvidenceStatement(text, listOf("F1"))))) shouldBe null
        }
        DecisionValidator.validate(
            request(), candidate(headline = listOf(EvidenceStatement("Без ссылки", emptyList()))),
        ) shouldBe null
        DecisionValidator.validate(
            request(), candidate(headline = listOf(EvidenceStatement("Факт [F1]", emptyList()))),
        ) shouldBe null
    }

    @Test
    fun `evidence references must be listed and repeated valid evidence is deduplicated`() {
        val unlisted = candidate(headline = listOf(EvidenceStatement("Факт [F1]", listOf("F2"))))
        DecisionValidator.validate(request(), unlisted) shouldBe null

        val repeated = candidate(headline = listOf(EvidenceStatement("Факт [F1]", listOf("F1", "F1"))))
        val normalized = DecisionValidator.validate(request(), repeated)
        normalized?.headline?.single()?.evidence shouldBe listOf("F1")
    }

    @Test
    fun `rejects arbitrary brackets numbers outside exact code and malformed Unicode`() {
        val rejected = listOf("число 12 [F1]", "код XRU000A1 [F1]", "текст [x] [F1]", "суррогат \uD800[F1]")
        rejected.forEach { text ->
            DecisionValidator.validate(request(), candidate(headline = listOf(EvidenceStatement(text, listOf("F1"))))) shouldBe null
        }
        val allowedCode = candidate(headline = listOf(EvidenceStatement("Код RU000A1 [F1]", listOf("F1"))))
        DecisionValidator.validate(request(), allowedCode)?.headline?.single()?.text shouldBe "Код RU000A1 [F1]"
    }

    @Test
    fun `no material change cannot contain changes or watch entries`() {
        val change = EvidenceStatement("Изменение [F1]", listOf("F1"))
        DecisionValidator.validate(request(), candidate(changes = listOf(change), noMaterialChange = true)) shouldBe null
        DecisionValidator.validate(
            request(), candidate(
                noMaterialChange = true,
                watch = listOf(WatchEntry("I1", change, change, change)),
            ),
        ) shouldBe null
    }

    @Test
    fun `rejects mutable invalid evidence map and returns immutable normalized candidate`() {
        val sourceEvidence = mutableListOf("F1", "F1")
        val candidate = candidate(headline = listOf(EvidenceStatement("Факт [F1]", sourceEvidence)))
        val normalized = DecisionValidator.validate(request(), candidate)!!
        normalized.headline.single().evidence shouldBe listOf("F1")
        sourceEvidence += "F2"
        normalized.headline.single().evidence shouldBe listOf("F1")
    }

    @Test
    fun `rejects duplicate watch references and statements beyond count and length limits`() {
        val statement = EvidenceStatement("Наблюдение [F1]", listOf("F1"))
        val watch = WatchEntry("I1", statement, statement, statement)
        val duplicateWatches = candidate(watch = listOf(watch, watch))
        DecisionValidator.validate(request(), duplicateWatches) shouldBe null
        DecisionValidator.validate(request(), candidate(headline = listOf(statement, statement, statement))) shouldBe null
        DecisionValidator.validate(
            request(), candidate(headline = listOf(EvidenceStatement("я".repeat(301), listOf("F1")))),
        ) shouldBe null
    }

    @Test
    fun `weekend request retains Friday curve but excludes older yields and their effective dates`() {
        val saturday = LocalDate.parse("2026-12-12")
        val friday = saturday.minusDays(1)
        val old = LocalDate.parse("2026-11-20")
        val facts = listOf(
            fact("F1", FactMetric.CURVE_YIELD, old, FactSource.MOEX_ISS, "1", null, null,
                FactValue.Decimal(BigDecimal("14.18"), FactUnit.PERCENT)),
            fact("F2", FactMetric.EFFECTIVE_DATE, old, FactSource.MOEX_ISS, "1", null, null, FactValue.Day(old)),
            fact("F3", FactMetric.CURVE_YIELD, friday, FactSource.MOEX_ISS, "3", null, null,
                FactValue.Decimal(BigDecimal("15.2"), FactUnit.PERCENT)),
            fact("F4", FactMetric.EFFECTIVE_DATE, friday, FactSource.MOEX_ISS, "3", null, null, FactValue.Day(friday)),
        )
        val sheet = inputSheet(facts).copy(date = saturday, capturedAt = Instant.parse("2026-12-12T14:05:00Z"))

        DigestInput(sheet, policy, emptyMap()).modelRequest()?.facts?.map { it.id } shouldBe listOf("F3", "F4")
    }

    @Test
    fun `request excludes stale index and its date but retains same date curve and CBR observations`() {
        val yesterday = today.minusDays(1)
        val facts = listOf(
            fact("F1"),
            fact("F2", FactMetric.INDEX_CLOSE, yesterday, FactSource.MOEX_ISS, "IMOEX", null, null,
                FactValue.Decimal(BigDecimal("2700"), FactUnit.POINTS)),
            fact("F3", FactMetric.EFFECTIVE_DATE, yesterday, FactSource.MOEX_ISS, "IMOEX", null, null,
                FactValue.Day(yesterday)),
            fact("F4", FactMetric.CURVE_YIELD, yesterday, FactSource.MOEX_ISS, "1", null, null,
                FactValue.Decimal(BigDecimal("15.2"), FactUnit.PERCENT)),
            fact("F5", FactMetric.EFFECTIVE_DATE, yesterday, FactSource.MOEX_ISS, "1", null, null,
                FactValue.Day(yesterday)),
            fact("F6", FactMetric.KEY_RATE, yesterday, FactSource.CBR, null, null, null,
                FactValue.Decimal(BigDecimal("16"), FactUnit.PERCENT)),
            fact("F7", FactMetric.EFFECTIVE_DATE, yesterday, FactSource.CBR, null, null, null,
                FactValue.Day(yesterday)),
        )
        val account = DigestAccount(
            "A1", BrokerAccountType.BROKERAGE, today, now, emptyList(),
            listOf(DigestHolding("I1", "do not send", listOf("F1"))), emptySet(),
        )
        val sheet = FactSheet(today, now, listOf(account), listOf(DigestInstrument("I1", "RU000A1", "private label")), facts, emptySet(), emptyList(), PolicyStatus.APPROVED, true)
        val input = DigestInput(sheet, policy, emptyMap())

        input.modelRequest()?.facts?.map { it.id } shouldBe listOf("F1", "F4", "F6", "F5", "F7")
        input.modelRequest()?.instrumentCodes shouldBe mapOf("I1" to "RU000A1")
    }
    @Test
    fun `unknown evidence has a safe section and ordinal`() {
        val bad = candidate(headline = listOf(EvidenceStatement("Оценка [F999]", listOf("F999"))))
        DecisionValidator.validate(request(), bad) shouldBe null
        val result = DecisionValidator.validateDetailed(request(), bad)
        result.failure shouldBe ValidationFailure("UNKNOWN_FACT", "headline", 1)
        result.value shouldBe null
    }

    @Test
    fun `first failure is bounded and cannot leak statement text`() {
        val valid = candidate()
        DecisionValidator.validateDetailed(request(), valid).value shouldBe valid
        val first = valid.headline.single()
        fun check(text: String, code: String) {
            val value = candidate(headline = listOf(first, first.copy(text = text)))
            DecisionValidator.validateDetailed(request(), value).failure shouldBe ValidationFailure(code, "headline", 2)
        }
        check(first.text, "DUPLICATE_TEXT")
        check("Другое [F2]", "UNCITED_REFERENCE")
        check("Значение 4982 [F1]", "UNSUPPORTED_NUMBER")
        val unrelated = EvidenceStatement("Общий факт [F2]", listOf("F2"))
        val watch = WatchEntry("I1", unrelated, first, first)
        DecisionValidator.validateDetailed(request(), candidate(watch = listOf(watch))).failure shouldBe
            ValidationFailure("WRONG_INSTRUMENT", "watch", 1)
        val scoped = request().copy(facts = listOf(fact("F1"), fact("F2", accountRef = "A2")))
        val mixed = candidate(headline = listOf(first.copy(evidence = listOf("F1", "F2"))))
        DecisionValidator.validateDetailed(scoped, mixed).failure shouldBe ValidationFailure("CROSS_ACCOUNT", "headline", 1)
    }
}
