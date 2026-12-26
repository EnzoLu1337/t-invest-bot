package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Test
import org.xml.sax.InputSource
import java.io.StringReader
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.CorporateEvidence
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.MarketGap
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.digest.TradeReview
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.analytics.policy.BreachLevel
import ru.enzolu.invest.analytics.policy.CorporateIssuerBreach
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.LimitKey
import ru.enzolu.invest.analytics.policy.LimitRef
import ru.enzolu.invest.domain.policy.LimitLevels
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.digest.analysis.Returns
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

class DailyDigestRendererTest {
    private val date = LocalDate.parse("2026-12-08")
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val rub = CurrencyCode.RUB
    private val cny = CurrencyCode.CNY

    @Test
    fun `official failure distinguishes missing analysis from no new trades`() {
        val rendered = DailyDigestRenderer().render(
            input(), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.HTTP_ERROR),
        ).joinToString("\n")

        rendered shouldContain "Оценка покупок и продаж недоступна."
        rendered shouldContain "ошибка HTTP"
        rendered shouldNotContain "/digest debug"
        rendered shouldNotContain "Новых проверенных рекомендаций нет."
    }

    @Test
    fun `model metric names are rendered as Russian explanations`() {
        val statement = EvidenceStatement(
            "FLOW_ADJUSTED_CHANGE совпал с VALUE_CHANGE при нулевом NET_EXTERNAL_FLOW [F1]",
            listOf("F1"),
        )

        val rendered = renderer.render(
            input(), DigestRole.OFFICIAL,
            Commentary.Valid(DecisionSet(false, listOf(statement), emptyList(), emptyList())),
        ).joinToString("\n")

        rendered shouldContain "изменение стоимости без переводов"
        rendered shouldContain "изменение стоимости"
        rendered shouldContain "чистый поток переводов"
        rendered shouldNotContain "FLOW_ADJUSTED_CHANGE"
        rendered shouldNotContain "VALUE_CHANGE"
        rendered shouldNotContain "NET_EXTERNAL_FLOW"
    }

    @Test
    fun `digest explicitly reports when no checked recommendations exist`() {
        val fact = EvidenceStatement("Ситуация подтверждена [F1]", listOf("F1"))

        val rendered = renderer.render(
            input(), DigestRole.OFFICIAL,
            Commentary.Valid(DecisionSet(false, listOf(fact), emptyList(), emptyList())),
        ).joinToString("\n")

        rendered shouldContain "<b>Рекомендации</b>"
        rendered shouldContain "Новых проверенных рекомендаций нет."
        rendered shouldNotContain "/review"
        rendered shouldNotContain "/portfolio"
        (rendered.indexOf("<b>Рекомендации</b>") < rendered.indexOf("Брокерский счёт")) shouldBe true
    }

    @Test
    fun `a blocked trade and a bond reminder cannot hide the absence of an approved trade`() {
        val reminder = RecommendationDraft(InstrumentUid("uid"), "FUND", Advice.WATCH,
            InvestmentThesis(Stance.NEUTRAL, "Событие", null, 2), date.plusDays(2), listOf("F1"),
            "Событие", "Риск", "Срок")
        val blocked = reminder.copy(uid = InstrumentUid("uid2"), code = "OTHER", action = Advice.BUY,
            blocks = setOf("CONFIDENCE"))
        val outcome = Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Показатель [F1]", listOf("F1"))),
            emptyList(), emptyList()))
        val rendered = renderer.render(input().copy(recommendations = listOf(reminder, blocked)),
            DigestRole.OFFICIAL, outcome).joinToString("\n")
        rendered.substringBefore("Брокерский счёт") shouldContain "Предложения не прошли проверку"
        rendered shouldContain "Недостаточная уверенность"
        rendered shouldNotContain "Покупка · OTHER"
        rendered shouldNotContain "/review"
    }

    private fun decimalFact(
        id: String,
        metric: FactMetric,
        value: String,
        unit: FactUnit = FactUnit.MONEY,
        currency: CurrencyCode? = rub,
        accountRef: String? = "A1",
        instrumentRef: String? = null,
        source: FactSource = FactSource.TINVEST,
        date: LocalDate = this.date,
        dimension: String? = null,
    ) = Fact(
        id, metric, FactValue.Decimal(BigDecimal(value), unit, currency), source, date,
        accountRef = accountRef, instrumentRef = instrumentRef, dimension = dimension,
    )

    private fun input(
        facts: List<Fact> = listOf(
            decimalFact("F1", FactMetric.TOTAL, "1000"),
            decimalFact("F2", FactMetric.CASH, "100"),
        ),
        issues: Set<InputIssue> = emptySet(),
        holdings: List<DigestHolding> = listOf(DigestHolding("I1", "RU000A1 Акция", emptyList(),
            displayValue = Money.of("900", rub), displayAccrued = Money.of("2", cny))),
        accountDate: LocalDate? = date,
        takenAt: Instant = now,
        marketGaps: List<MarketGap> = emptyList(),
        label: String = "Брокерский счёт",
        analyses: Map<String, AccountAnalysis> = emptyMap(),
    ): DigestInput {
        val account = DigestAccount(
            "A1", BrokerAccountType.BROKERAGE, accountDate, takenAt,
            facts.filter { it.accountRef == "A1" && it.instrumentRef == null }.map { it.id },
            holdings, issues,
        )
        val instruments = if (holdings.any { it.instrumentRef == "I1" }) {
            listOf(DigestInstrument("I1", "RU000A1", label))
        } else emptyList()
        return DigestInput(
            FactSheet(date, now, listOf(account), instruments, facts, issues, marketGaps, PolicyStatus.APPROVED, false),
            null,
            analyses,
        )
    }

    private val renderer = DailyDigestRenderer()

    private fun assertBalancedXml(parts: List<String>) {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        parts.forEach { part ->
            factory.newDocumentBuilder().parse(InputSource(StringReader("<root>$part</root>")))
        }
    }

    @Test
    fun `explanation renders escaped archived evidence and prior date without advice`() {
        val fact = decimalFact("F3", FactMetric.MARKET_VALUE, "150", instrumentRef = "I1")
        val reason = EvidenceStatement("Наблюдаем <позицию> [F3]", listOf("F3"))
        val watch = ru.enzolu.invest.domain.digest.WatchEntry("I1", reason, reason, reason)
        val item = ru.enzolu.invest.domain.port.DigestObservation(date, "A&B", watch, listOf(fact), date.minusDays(1))
        val html = renderer.explain(item)
        html shouldContain "A&amp;B"
        html shouldContain "&lt;позицию&gt; 150,00 ₽"
        html shouldContain "T-Invest"
        html shouldContain "07.12.2026"
        html shouldNotContain "[F3]"
        assertBalancedXml(listOf(html))
    }

    @Test
    fun `PE facts render as multiples instead of percentages`() {
        val fact = decimalFact("F3", FactMetric.PE_RATIO, "8.5", FactUnit.RATIO, currency = null, instrumentRef = "I1")
        val reason = EvidenceStatement("P/E [F3]", listOf("F3"))
        val watch = WatchEntry("I1", reason, reason, reason)
        val item = ru.enzolu.invest.domain.port.DigestObservation(date, "TEST", watch, listOf(fact), null)

        val html = renderer.explain(item)

        html shouldContain "P/E T-Invest"
        html shouldContain "8,50"
        html shouldNotContain "850,00 %"
    }

    @Test
    fun `dividend yield facts render as percentage points`() {
        val fact = decimalFact("F3", FactMetric.DIVIDEND_YIELD, "6.25", FactUnit.PERCENT,
            currency = null, instrumentRef = "I1")
        val reason = EvidenceStatement("Дивидендная доходность [F3]", listOf("F3"))
        val watch = WatchEntry("I1", reason, reason, reason)
        val item = ru.enzolu.invest.domain.port.DigestObservation(date, "TEST", watch, listOf(fact), null)

        val html = renderer.explain(item)

        html shouldContain "Дивидендная доходность T-Invest"
        html shouldContain "6,25 %"
    }

    @Test
    fun `consensus facts render as estimates with typed values`() {
        val target = decimalFact("F3", FactMetric.CONSENSUS_TARGET_PRICE, "125.5", FactUnit.MONEY,
            currency = rub, instrumentRef = "I1")
        val buys = decimalFact("F4", FactMetric.CONSENSUS_BUY_COUNT, "3", FactUnit.PIECES,
            currency = null, instrumentRef = "I1")
        val reason = EvidenceStatement("Цель [F3], покупки [F4]", listOf("F3", "F4"))
        val watch = WatchEntry("I1", reason, reason, reason)
        val item = ru.enzolu.invest.domain.port.DigestObservation(date, "TEST", watch, listOf(target, buys), null)

        val html = renderer.explain(item)

        html shouldContain "Целевая цена консенсуса (оценка)"
        html shouldContain "125,50 ₽"
        html shouldContain "Покупать по консенсусу (оценка)"
        html shouldContain "3"
    }

    @Test
    fun `only official observations link to their dated explanation`() {
        val fact = decimalFact("F3", FactMetric.MARKET_VALUE, "150", instrumentRef = "I1")
        val reason = EvidenceStatement("Наблюдаем позицию [F3]", listOf("F3"))
        val watch = ru.enzolu.invest.domain.digest.WatchEntry("I1", reason, reason, reason)
        val valid = Commentary.Valid(DecisionSet(false, listOf(reason), emptyList(), listOf(watch)))
        val data = input(facts = listOf(fact))
        renderer.render(data, DigestRole.OFFICIAL, valid).joinToString() shouldContain "/why 1 08.12.2026"
        renderer.render(data, DigestRole.PREVIEW, valid).joinToString() shouldNotContain "/why"
    }

    @Test
    fun `conditional comparison follows ranked raw close and escapes its label`() {
        val previous = date.minusDays(1)
        val move = Fact("F5", FactMetric.CLOSE_CHANGE, FactValue.Decimal(BigDecimal("-0.11"), FactUnit.RATIO),
            FactSource.CALC, date, accountRef = "A1", instrumentRef = "I1", formula = "end / start - 1", inputs = listOf("F3", "F4"))
        val local = CorporateEvidence("A1", "I1", "TEST <&>\n" + "Л".repeat(5000), "ADJUSTED_CLOSE", date, 1L, now,
            mapOf("perShare" to "10.000000000", "currency" to "RUB", "adjustedRatio" to "-0.01"),
            "(P1 + D - P0) / P0", listOf("F5", "F3", "F4"))
        val base = input(
            facts = listOf(decimalFact("F3", FactMetric.INPUT_CLOSE, "100", date = previous, instrumentRef = "I1"),
                decimalFact("F4", FactMetric.INPUT_CLOSE, "89", instrumentRef = "I1"), move,
                Fact("F6", FactMetric.CLOSE_FROM, FactValue.Day(previous), FactSource.MOEX_ISS, previous, accountRef = "A1")),
            analyses = mapOf("A1" to analysis(date, now, CorporateIssuerBreach("issuer", Ratio.ZERO, Ratio.ZERO)).copy(policy = null)),
        )

        val parts = renderer.render(base.copy(sheet = base.sheet.copy(corporate = listOf(local))),
            DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
        val lines = parts.flatMap { it.lines() }
        val afterMove = lines[lines.indexOfFirst { it.startsWith("Закрытия MOEX") } + 1]
        afterMove shouldContain "TEST &lt;&amp;&gt;"
        afterMove shouldContain "После последнего дня покупки: дивиденд 10,00 ₽ на акцию по данным Т-Банка. " +
            "С учётом дивиденда: −1,00 % до налогов, если было право на выплату."
        lines.single { it.startsWith("Закрытия MOEX") } shouldContain "RU000A1 -11,0 %"
        parts.all { it.length <= 4096 } shouldBe true
        assertBalancedXml(parts)
    }

    @Test
    fun `an oversized adjusted comparison cannot block digest rendering`() {
        val previous = date.minusDays(1)
        val move = Fact("F5", FactMetric.CLOSE_CHANGE, FactValue.Decimal(BigDecimal("-0.99"), FactUnit.RATIO),
            FactSource.CALC, date, accountRef = "A1", instrumentRef = "I1", formula = "end / start - 1", inputs = listOf("F3", "F4"))
        val local = CorporateEvidence("A1", "I1", "TEST", "ADJUSTED_CLOSE", date, 1L, now,
            mapOf("perShare" to "10.000000000", "currency" to "RUB", "adjustedRatio" to "1".repeat(4096)),
            "(P1 + D - P0) / P0", listOf("F5", "F3", "F4"))
        val base = input(
            facts = listOf(decimalFact("F3", FactMetric.INPUT_CLOSE, "100", date = previous, instrumentRef = "I1"),
                decimalFact("F4", FactMetric.INPUT_CLOSE, "1", instrumentRef = "I1"), move,
                Fact("F6", FactMetric.CLOSE_FROM, FactValue.Day(previous), FactSource.MOEX_ISS, previous, accountRef = "A1")),
            analyses = mapOf("A1" to analysis(date, now, CorporateIssuerBreach("issuer", Ratio.ZERO, Ratio.ZERO)).copy(policy = null)),
        )

        val parts = renderer.render(base.copy(sheet = base.sheet.copy(corporate = listOf(local))),
            DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))

        parts.all { it.length <= 4096 } shouldBe true
        parts.joinToString("\n") shouldContain "RU000A1 -99,0 %"
        assertBalancedXml(parts)
    }

    @Test
    fun `reports already displayed do not consume another account slot or count as overflow`() {
        val base = input()
        val first = base.sheet.accounts.single()
        val accounts = listOf(first, first.copy(ref = "A2", factIds = emptyList(), holdings = emptyList()),
            first.copy(ref = "A3", factIds = emptyList(), holdings = emptyList()))
        fun report(day: Int) = CorporateEvidence("A1", "I1", "REPORT-$day", "REPORT", date.plusDays(day.toLong()), 1L, now,
            mapOf("reportPeriod" to "PERIOD_TYPE_QUARTER:2026:4"))
        fun record(day: Int) = CorporateEvidence("A2", "I1", "RECORD-$day", "RECORD", date.plusDays(day.toLong()), 2L, now)
        val hidden = report(10)
        val evidence = ((1..5).map(::report) + hidden) +
            (listOf(report(1).copy(accountRef = "A2")) + (2..5).map(::record) +
                listOf(report(5).copy(accountRef = "A2"), hidden.copy(accountRef = "A2"), record(12))) +
            hidden.copy(accountRef = "A3")
        val sheet = base.sheet.copy(accounts = accounts, corporate = evidence)

        val parts = renderer.render(base.copy(sheet = sheet), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
        val text = parts.joinToString("\n")
        val lines = text.lines()

        lines.count { "REPORT-1 ·" in it } shouldBe 1
        lines.count { "REPORT-5 ·" in it } shouldBe 1
        val second = text.substringAfter("(A2)</b>").substringBefore("(A3)</b>")
        second.lineSequence().count { it.startsWith("• ") } shouldBe 5
        second shouldContain "REPORT-10"
        second shouldContain "Ещё 1: /calendar"
        second shouldNotContain "RECORD-12"
        lines.count { "REPORT-10 ·" in it } shouldBe 1
        text.substringAfter("(A3)</b>") shouldNotContain "REPORT-10"
    }

    @Test
    fun `supported placeholder is formatted before HTML escaping`() {
        val outcome = Commentary.Valid(
            DecisionSet(
                false,
                listOf(EvidenceStatement("Позиция & <волатильность>: [F1]", listOf("F1"))),
                emptyList(), emptyList(),
            ),
        )
        val parts = renderer.render(input(), DigestRole.PREVIEW, outcome)

        parts.joinToString("\n") shouldContain "Позиция &amp; &lt;волатильность&gt;: 1 000,00 ₽"
        parts.first() shouldContain "Предварительная сводка"
        parts.first() shouldContain "08.12.2026 19:15 МСК"
        parts.all { it.length <= 4096 } shouldBe true
        assertBalancedXml(parts)
    }

    @Test
    fun `adjacent fact placeholders are separated after expansion`() {
        val outcome = Commentary.Valid(
            DecisionSet(
                false,
                listOf(EvidenceStatement("Значения [F1][F2]", listOf("F1", "F2"))),
                emptyList(), emptyList(),
            ),
        )

        renderer.render(input(), DigestRole.PREVIEW, outcome).joinToString("\n") shouldContain
            "Значения 1 000,00 ₽ · 100,00 ₽"
    }

    @Test
    fun `positions follow descending base currency value including compatible accrued interest`() {
        val holdings = listOf(
            DigestHolding(null, "SMALL", emptyList(), Money.of("100", rub), Money.of("900", cny)),
            DigestHolding(null, "FOREIGN", emptyList(), Money.of("5000", cny)),
            DigestHolding(null, "LARGE", emptyList(), Money.of("200", rub)),
            DigestHolding(null, "BOND", emptyList(), Money.of("195", rub), Money.of("10", rub)),
        )
        val lines = renderer.render(input(holdings = holdings), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
            .flatMap { it.lines() }.filter { it.startsWith("• ") }
        lines.map { it.substringAfter("• ").substringBefore(" ·") } shouldBe listOf("BOND", "LARGE", "SMALL", "FOREIGN")
    }

    @Test
    fun `an observed empty DFA account is compact but missing cash is not treated as zero`() {
        val empty = analysis(date, now, CorporateIssuerBreach("issuer", Ratio.ZERO, Ratio.ZERO)).copy(policy = null)
        val base = input(holdings = emptyList())
        val dfa = base.sheet.accounts.single().copy(type = BrokerAccountType.DFA, factIds = emptyList())
        fun render(analysis: AccountAnalysis) = renderer.render(
            base.copy(sheet = base.sheet.copy(accounts = listOf(dfa)), analyses = mapOf("A1" to analysis)),
            DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED),
        ).joinToString("\n")

        render(empty) shouldContain "<b>ЦФА (A1)</b> · счёт пуст"
        render(empty.copy(sync = empty.sync.copy(snapshot = empty.sync.snapshot.copy(cashObserved = false)))) shouldNotContain "счёт пуст"
    }

    @Test
    fun `compact DFA keeps unknown balances and original stale timestamp on one line`() {
        val base = input(holdings = emptyList(), facts = emptyList())
        val empty = analysis(date, now, CorporateIssuerBreach("issuer", Ratio.ZERO, Ratio.ZERO)).copy(policy = null)
        val snapshot = empty.sync.snapshot.copy(cashObserved = false, totalValueObserved = false)
        fun render(day: LocalDate): String {
            val dfa = base.sheet.accounts.single().copy(type = BrokerAccountType.DFA, snapshotDate = day,
                takenAt = if (day == date) now else now.minusSeconds(86400))
            val local = empty.copy(sync = empty.sync.copy(snapshot = snapshot.copy(tradingDate = day)))
            return renderer.render(base.copy(sheet = base.sheet.copy(accounts = listOf(dfa)), analyses = mapOf("A1" to local)),
                DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        }
        val current = render(date)
        current shouldContain "<b>ЦФА (A1)</b> · позиций нет · остатки неизвестны"
        current shouldNotContain "Снимок:"
        current shouldNotContain "счёт пуст"
        val stale = render(date.minusDays(1))
        stale shouldContain "<b>ЦФА (A1)</b> · позиций нет · остатки неизвестны · последний сохранённый снимок: 07.12.2026 19:15 МСК"
        stale shouldNotContain "счёт пуст"
    }

    @Test
    fun `current curve stays in market report and gaps retain numeric order`() {
        val tenors = listOf("10", "3", "1", "5")
        val market = tenors.mapIndexed { index, tenor ->
            decimalFact("F${index + 5}", FactMetric.CURVE_YIELD, "14.18", FactUnit.PERCENT, null, null, null,
                FactSource.MOEX_ISS, date, tenor)
        }
        val gaps = listOf("20", "7").map { MarketGap(FactMetric.CURVE_YIELD, it, InputIssue.NO_MARKET_OBSERVATION) }
        val lines = renderer.render(input(facts = market, marketGaps = gaps), DigestRole.PREVIEW,
            Commentary.Absent(NoCommentary.DISABLED)).flatMap { it.lines() }
        lines.none { it.startsWith("Кривая ОФЗ") } shouldBe true
        lines.filter { it.startsWith("Нет рыночных данных:") }.map { it.substringAfter("ОФЗ ").substringBefore(" (") } shouldBe
            listOf("7", "20")
    }

    @Test
    fun `facts show clean rub value separately from cny accrued`() {
        val rendered = renderer.render(input(), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")

        rendered shouldContain "900,00 ₽"
        rendered shouldContain "НКД 2,00 CNY"
        rendered shouldNotContain "902,00"
    }

    @Test
    fun `fallbacks stale snapshot no holdings and no material change stay explicit`() {
        NoCommentary.entries.forEach { reason ->
            val parts = renderer.render(input(issues = setOf(InputIssue.PARTIAL_POLICY)), DigestRole.OFFICIAL, Commentary.Absent(reason))
            parts.joinToString("\n") shouldContain "Комментарий модели"
        }

        val stale = renderer.render(
            input(accountDate = date.minusDays(1), issues = setOf(InputIssue.STALE_PORTFOLIO)),
            DigestRole.OFFICIAL,
            Commentary.Absent(NoCommentary.DATA_OR_POLICY),
        ).joinToString("\n")
        stale shouldContain "Последний сохранённый снимок"
        stale shouldNotContain "Обновите снимок"
        stale.substringAfter("<b>Комментарий модели</b>") shouldContain "Нет актуального снимка портфеля"

        val empty = renderer.render(
            input(facts = emptyList(), holdings = emptyList(), issues = setOf(InputIssue.NO_CURRENT_HOLDINGS)),
            DigestRole.OFFICIAL,
            Commentary.Absent(NoCommentary.DATA_OR_POLICY),
        ).joinToString("\n")
        empty shouldContain "Нет текущих"

        val noChange = renderer.render(
            input(), DigestRole.OFFICIAL,
            Commentary.Valid(DecisionSet(true, listOf(EvidenceStatement("Наблюдение [F1]", listOf("F1"))), emptyList(), emptyList())),
        ).joinToString("\n")
        noChange shouldNotContain "Существенных изменений не выявлено"
        noChange shouldNotContain "сохранённая рекомендация"
    }

    @Test
    fun `each absent reason has fixed non-sensitive text`() {
        val expected = mapOf(
            NoCommentary.DISABLED to "отключён",
            NoCommentary.DATA_OR_POLICY to "недоступен для этих данных или политики",
            NoCommentary.INPUT_TOO_LARGE to "превышает допустимый предел",
            NoCommentary.PROVIDER_FAILED to "Не удалось получить комментарий модели",
            NoCommentary.INVALID_RESPONSE to "ответ не прошёл проверку формата",
            NoCommentary.TIMEOUT to "истекло время ожидания",
            NoCommentary.NETWORK_ERROR to "ошибка соединения",
            NoCommentary.DAILY_LIMIT to "суточный лимит",
            NoCommentary.LEDGER_UNAVAILABLE to "учёт запросов недоступен",
            NoCommentary.RATE_LIMITED to "сервис ограничил частоту запросов",
            NoCommentary.SERVER_ERROR to "ошибка на стороне сервиса",
            NoCommentary.HTTP_ERROR to "ошибка HTTP",
            NoCommentary.RESPONSE_TOO_LARGE to "слишком большой ответ",
            NoCommentary.INVALID_ENVELOPE to "неожиданный формат ответа сервиса",
            NoCommentary.VALIDATION_FAILED to "не прошёл проверку содержания и ссылок на факты",
        )
        expected.keys shouldBe NoCommentary.entries.toSet()
        expected.forEach { (reason, phrase) ->
            val rendered = renderer.render(input(issues = emptySet()), DigestRole.OFFICIAL, Commentary.Absent(reason)).joinToString("\n")
            rendered shouldContain phrase
            rendered shouldNotContain "policy.yaml"
        }
    }

    @Test
    fun `bad policy and override diagnostics never appear in output`() {
        val noisy = input(issues = setOf(InputIssue.INVALID_POLICY, InputIssue.INVALID_OVERRIDES))
        val rendered = renderer.render(noisy, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DATA_OR_POLICY)).joinToString("\n")
        rendered shouldContain "Политика недоступна"
        rendered shouldNotContain "unknown-key"
        rendered shouldNotContain "/Users/"
    }

    @Test
    fun `long generated labels and model text split into balanced bounded parts`() {
        val hugeLabel = "Issuer <&> " + "Л".repeat(2400)
        val hugeText = "Комментарий <&> [F1] " + "😀".repeat(180)
        val evidence = EvidenceStatement(hugeText, listOf("F1"))
        val facts = listOf(decimalFact("F1", FactMetric.TOTAL, "1000"))
        val input = input(
            facts = facts,
            holdings = listOf(DigestHolding("I1", hugeLabel, listOf("F1"))),
            issues = setOf(InputIssue.MISSING_PORTFOLIO),
            label = hugeLabel,
        )
        val result = renderer.render(input, DigestRole.PREVIEW, Commentary.Valid(DecisionSet(false, listOf(evidence), emptyList(), emptyList())))

        result.isNotEmpty() shouldBe true
        result.all { it.length <= 4096 } shouldBe true
        result.all { it.isNotBlank() } shouldBe true
        result.joinToString("\n") shouldContain "1 000,00 ₽"
        result.joinToString("\n") shouldNotContain "policy.yaml"
        result.joinToString("\n") shouldNotContain "/Users/"
        result.joinToString("\n").shouldNotContain("broker-account-")
        assertBalancedXml(result)
    }

    @Test
    fun `market gaps and each observation date are rendered independently`() {
        val market = listOf(
            decimalFact("F5", FactMetric.FX, "12.5", FactUnit.RUB_PER_UNIT, cny, null, null, FactSource.CBR,
                date.minusDays(1), "CNY"),
            Fact("F6", FactMetric.EFFECTIVE_DATE, FactValue.Day(date.minusDays(1)), FactSource.CBR,
                date.minusDays(1), dimension = "CNY"),
        )
        val rendered = renderer.render(
            input(facts = input().sheet.facts + market, marketGaps = listOf(MarketGap(FactMetric.KEY_RATE, null, InputIssue.NO_MARKET_OBSERVATION))),
            DigestRole.OFFICIAL,
            Commentary.Absent(NoCommentary.DISABLED),
        ).joinToString("\n")

        rendered shouldContain "Курсы ЦБ: 07.12.2026"
        rendered shouldNotContain "12,5000"
        rendered shouldNotContain "Дата ЦБ CNY:"
        rendered shouldContain "Нет рыночных данных: ключевая ставка (наблюдение отсутствует)."
    }

    @Test
    fun `stale index retains dated close in HTML alongside dated CBR fact`() {
        val yesterday = date.minusDays(1)
        val market = listOf(
            decimalFact("F5", FactMetric.INDEX_CLOSE, "2500", FactUnit.POINTS, null, null, null,
                FactSource.MOEX_ISS, yesterday, "STALE"),
            Fact("F6", FactMetric.EFFECTIVE_DATE, FactValue.Day(yesterday), FactSource.MOEX_ISS, yesterday,
                dimension = "STALE"),
            decimalFact("F7", FactMetric.KEY_RATE, "16", FactUnit.PERCENT, null, null, null,
                FactSource.CBR, yesterday),
            Fact("F8", FactMetric.EFFECTIVE_DATE, FactValue.Day(yesterday), FactSource.CBR, yesterday),
        )
        val rendered = renderer.render(
            input(facts = input().sheet.facts + market), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED),
        ).joinToString("\n")

        rendered shouldContain "Индекс STALE: 2 500,00 · 07.12.2026 · данные устарели"
        rendered shouldContain "Ключевая ставка: 16,00 % · 07.12.2026"
        rendered shouldNotContain "Дата ЦБ:"
        rendered shouldNotContain "Дата MOEX"
    }

    @Test
    fun `curve keeps its publication date and marks only yields older than the previous session`() {
        val market = listOf(
            decimalFact("F5", FactMetric.CURVE_YIELD, "14.18", FactUnit.PERCENT, null, null, null,
                FactSource.MOEX_ISS, LocalDate.parse("2026-11-20"), "1"),
            decimalFact("F6", FactMetric.CURVE_YIELD, "15.65", FactUnit.PERCENT, null, null, null,
                FactSource.MOEX_ISS, date.minusDays(1), "3"),
        )
        val lines = renderer.render(
            input(facts = input().sheet.facts + market), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED),
        ).flatMap { it.lines() }

        lines.single { it.startsWith("Кривая ОФЗ 1 г.") } shouldBe "Кривая ОФЗ 1 г.: 14,18 % · 20.11.2026 · данные устарели"
        lines.none { it.startsWith("Кривая ОФЗ 3 г.") } shouldBe true
    }

    @Test
    fun `policy deviations show their account and actual snapshot time without fallback issuer identity`() {
        val sameDay = Instant.parse("2026-12-08T16:05:00Z")
        val earlier = Instant.parse("2026-12-06T21:30:00Z") // 7 December in Moscow.
        val staleDate = date.minusDays(1)
        val actual = Ratio.ofPercent("31")
        val maximum = Ratio.ofPercent("20")
        val fallbackIssuer = "uid:internal-instrument"
        val base = input(accountDate = staleDate, takenAt = earlier, issues = setOf(InputIssue.STALE_PORTFOLIO))
        val second = base.sheet.accounts.single().copy(ref = "A2", snapshotDate = date, takenAt = sameDay,
            factIds = emptyList(), holdings = emptyList(), issues = emptySet())
        val input = base.copy(
            sheet = base.sheet.copy(accounts = base.sheet.accounts + second),
            analyses = mapOf(
                "A1" to analysis(staleDate, earlier, CorporateIssuerBreach(fallbackIssuer, actual, maximum)),
                "A2" to analysis(date, sameDay, LimitBreach(LimitRef(LimitKey.ISSUER_SHARE), fallbackIssuer, actual,
                    LimitLevels(maximum, maximum), BreachLevel.HARD)),
            ),
        )

        val rendered = renderer.render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DATA_OR_POLICY)).joinToString("\n")

        rendered shouldContain "Последний сохранённый снимок: 07.12.2026 00:30 МСК"
        rendered shouldContain "Снимок: 08.12.2026 19:05 МСК"
        rendered shouldContain "Брокерский счёт (A1) · 07.12.2026 00:30 МСК</b>\n⚠️ Эмитент (не определён):"
        rendered shouldContain "Брокерский счёт (A2) · 08.12.2026 19:05 МСК</b>\n⚠️ эмитент (не определён):"
        rendered shouldNotContain fallbackIssuer
        rendered shouldNotContain "broker-account-1"
    }

    @Test
    fun `registry observations remain separate from policy and show withdrawals failures and stale checks`() {
        val uid = InstrumentUid("private-uid")
        val local = analysis(date, now, ru.enzolu.invest.analytics.policy.RatingUnknownHeld(uid))
        val row = ru.enzolu.invest.domain.market.IssueRating("А & Б", "AAA(ru.sf)", date.minusDays(2), "TMNB", "AF")
        fun render(rows: List<ru.enzolu.invest.domain.market.IssueRating>?, at: Instant = now,
            stage: ru.enzolu.invest.domain.port.RatingStage? = null): String {
            val check = ru.enzolu.invest.domain.market.RatingCheck("RU0000000011", at, rows, stage)
            val result = renderer.render(input(analyses = mapOf("A1" to local.copy(registryRatings = mapOf(uid to check)))),
                DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
            assertBalancedXml(result)
            return result.joinToString("\n")
        }
        val assignment = ru.enzolu.invest.domain.market.IssueRating("НКР", "A+.ru", date, "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-081226/", now.plusSeconds(10))
        render(listOf(assignment), now.plusSeconds(10)) shouldNotContain "подтверждено НКР"
        val current = render(listOf(row))
        current shouldNotContain "Рейтинги выпусков по данным ЦБ"
        render(listOf(row.copy(action = "DG"))) shouldContain "RU0000000011 · А &amp; Б · AAA(ru.sf) · 06.12.2026"
        current shouldNotContain "структурированное финансирование"
        current shouldContain "для политики рейтинг не подтверждён"
        current shouldNotContain "private-uid"
        render(listOf(row.copy(action = "DG"))) shouldContain "структурированное финансирование · понижение"
        val withdrawn = render(listOf(row.copy(action = "WD")))
        withdrawn shouldContain "рейтинг отозван"
        withdrawn shouldNotContain "AAA(ru.sf)"
        render(null) shouldContain "проверка не удалась · причина ошибки не сохранена"
        val error = render(null, stage = ru.enzolu.invest.domain.port.RatingStage.REGISTRY_ERROR)
        error shouldContain "проверка не удалась · реестр ЦБ вернул ошибку поиска"
        error shouldNotContain "выпуск не найден"
        error shouldNotContain "подтверждено НКР"
        render(emptyList()) shouldContain "выпуск не найден"
        render(listOf(row), now.minusSeconds(172800)) shouldContain "данные устарели"
    }

    @Test
    fun `corporate issuer deviation with long multiline profile label is bounded and balanced`() {
        val longIssuer = "Issuer <&>\n" + "И".repeat(5000)
        val deviation = CorporateIssuerBreach(longIssuer, Ratio.ofPercent("31"), Ratio.ofPercent("20"))
        val parts = renderer.render(input(analyses = mapOf("A1" to analysis(date, now, deviation))), DigestRole.OFFICIAL,
            Commentary.Absent(NoCommentary.DATA_OR_POLICY))
        val rendered = parts.joinToString("\n")
        rendered shouldContain "Issuer &lt;&amp;&gt; И"
        rendered shouldNotContain "must not show"
        rendered shouldNotContain "\nИИ"
        parts.all { it.length <= 4096 } shouldBe true
        assertBalancedXml(parts)
    }

    @Test
    fun `modified and cancelled reviews show prior terms while modified shows new terms`() {
        fun terms(lots: Int, reference: String) = TradeTerms(
            ordinal = 4, accountId = 1, accountRef = "A1", requestedLots = lots,
            lots = lots, lotSize = 10, maxBudgetRub = BigDecimal("500"),
            amountRub = BigDecimal("${lots * 100}"), cashAfterRub = BigDecimal("500"),
            referenceRub = BigDecimal(reference), referenceAt = now, benchmark = "TQBR",
            benchmarkValue = BigDecimal("100"), confidence = Confidence.HIGH, draft = false, bond = false,
        )
        fun draft(lots: Int, reference: String) = RecommendationDraft(
            InstrumentUid("UID-1"), "TEST", Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Бизнес", "Цена", 30), date.plusDays(10),
            listOf("F1"), "Причина", "Риск", "Неопределённость", trade = terms(lots, reference),
        )
        val old = draft(1, "100")
        val current = draft(2, "120")
        val previous = Recommendation(old, 7, 7, null, 1, date.plusDays(2), now.minusSeconds(60))
        val review = TradeReview(7, InstrumentUid("UID-1"), ReviewKind.MODIFIED, "Новая причина", listOf("F1"))
        val modified = renderer.render(input().copy(
            previousRecommendations = listOf(previous), recommendations = listOf(current), tradeReviews = listOf(review),
        ), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")

        modified.substringBefore("Брокерский счёт") shouldContain "Покупка · TEST"
        modified shouldNotContain "Новых проверенных рекомендаций нет."
        modified shouldContain "Прежние условия"
        modified shouldContain "1 лот."
        modified shouldContain "100,00 ₽ за шт."
        modified shouldContain "Новые условия"
        modified shouldContain "2 лот."
        modified shouldContain "120,00 ₽ за шт."
        modified shouldContain "Новая причина"

        val cancelled = renderer.render(input().copy(
            previousRecommendations = listOf(previous),
            tradeReviews = listOf(review.copy(kind = ReviewKind.CANCELLED)),
        ), DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")

        cancelled.substringBefore("Брокерский счёт") shouldContain "Рекомендация отменена"
        cancelled shouldContain "Прежние условия"
        cancelled shouldContain "100,00 ₽ за шт."
        cancelled shouldNotContain "Новые условия"
        cancelled shouldContain "Рекомендация отменена"
    }

    @Test
    fun `why explanation includes prior terms and review reason`() {
        val fact = decimalFact("F1", FactMetric.TOTAL, "1000")
        val old = RecommendationDraft(
            InstrumentUid("UID-1"), "TEST", Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Бизнес", "Цена", 30), date.plusDays(10),
            listOf("F1"), "Старая причина", "Риск", "Неопределённость",
            trade = TradeTerms(4, 1, "A1", 1, 1, 10, BigDecimal("500"), BigDecimal("100"),
                BigDecimal("500"), BigDecimal("100"), now, "TQBR", BigDecimal("100"),
                Confidence.HIGH, false, false),
        )
        val current = old.copy(
            reason = "Новая причина",
            trade = old.trade!!.copy(lots = 2, requestedLots = 2, referenceRub = BigDecimal("120")),
        )
        val observation = ru.enzolu.invest.domain.port.DigestObservation(
            date, "TEST", WatchEntry("I1", EvidenceStatement("Причина", listOf("F1")),
                EvidenceStatement("Риск", listOf("F1")), EvidenceStatement("Неопределённость", listOf("F1"))),
            listOf(fact), null, current, old, ReviewKind.MODIFIED, EvidenceStatement("Изменился рынок", listOf("F1")),
        )

        val rendered = renderer.explain(observation)
        rendered shouldContain "Прежние условия"
        rendered shouldContain "100,00 ₽ за шт."
        rendered shouldContain "120,00 ₽ за шт."
        rendered shouldContain "Изменился рынок"
        assertBalancedXml(listOf(rendered))
    }

    private fun analysis(date: LocalDate, at: Instant, deviation: ru.enzolu.invest.analytics.policy.PolicyDeviation): AccountAnalysis {
        val account = Account(1, "broker-account-1", AccountKind.REAL, "label", true, BrokerAccountType.BROKERAGE)
        val zero = Money.of("0", rub)
        val snapshot = PortfolioSnapshot(1, date, at, zero, zero, emptyList())
        val sync = AccountSync(account, snapshot, ru.enzolu.invest.analytics.consistency.PortfolioConsistency.check(snapshot, emptyMap()), emptyMap(), 0)
        val cashFlows = CashFlowSummary(zero, zero, zero, zero, zero, zero, zero, zero, 0)
        val policyView = PolicyView(
            PolicyLoad.Invalid(listOf("must not show")), emptyList(), listOf(deviation),
            emptyMap(), null, null, emptyList(),
        )
        return AccountAnalysis(
            sync, emptyList(), null, null, cashFlows, cashFlows, RealizedReport(zero, emptyList(), emptyList()),
            Returns(null, null, null), emptyList(), RateSensitivity(zero, emptyMap(), emptyList()), null, policy = policyView,
        )
    }

    @Test
    fun `many unvalued holdings cannot break the Telegram line limit`() {
        val base = analysis(date, now, CorporateIssuerBreach("issuer", Ratio.ZERO, Ratio.ZERO))
        val unvalued = (1..200).map { InstrumentUid("private-$it") }
        val partial = base.copy(policy = base.policy!!.copy(unvalued = unvalued))
        val parts = renderer.render(input(analyses = mapOf("A1" to partial), issues = setOf(InputIssue.PARTIAL_POLICY)),
            DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
        parts.all { it.length <= 4096 } shouldBe true
        parts.joinToString("\n") shouldContain "Без оценки"
        parts.joinToString("\n") shouldNotContain "private-"
        assertBalancedXml(parts)
    }

    @Test
    fun `parts are packed without cutting long facts and keep markup balanced`() {
        val label = "Account " + "A".repeat(3000)
        val input = input(
            facts = listOf(decimalFact("F1", FactMetric.TOTAL, "1000")),
            holdings = emptyList(), issues = setOf(InputIssue.MISSING_PORTFOLIO), label = label,
        )
        val parts = renderer.render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DATA_OR_POLICY))

        parts.all { it.length <= 4096 } shouldBe true
        parts.all { it.isNotBlank() } shouldBe true
        parts.map(String::length) shouldBe parts.map(String::length).sorted()
        assertBalancedXml(parts)
    }
}
