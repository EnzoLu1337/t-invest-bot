package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.check.*
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.telegram.api.Markup

class CheckResultActionsTest {
    private var now = Instant.EPOCH
    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = Clock.fixed(now, zone)
    }
    private val calls = mutableListOf<CheckRequest>()
    private val uid = InstrumentUid("internal-uid")
    private val instrument = Instrument(uid, "figi", "TEST", "TQBR", null, InstrumentType.SHARE, "Test", null,
        1, CurrencyCode.RUB, null, emptySet(), null, now)
    private val policyCap = Ratio.ofPercent("100")
    private val cap = LimitLevels(policyCap, policyCap)
    private val limits = Limits(cap, cap, cap, emptyMap(), cap, Ratio.ZERO, LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
        CreditLimits(CreditRating.parse("AAA")!!, emptySet(), policyCap, policyCap), Ratio.ZERO)
    private val profile = InstrumentProfile(uid, ProfileField("group", ProfileSource.CALC, now), true, null,
        emptySet(), null, true, false, false, null, null, null)
    private val account = Account(1, "private-account", AccountKind.REAL, "Тест", true)
    private val before = PortfolioState(emptyList(), BigDecimal("100"))
    private val dialog = CheckDialog(CheckCommand({ request ->
        calls += request
        val price = request.price ?: BigDecimal.TEN
        fun result(lots: Int): ProFormaResult {
            val trade = ProposedTrade(uid, TradeSide.BUY, lots, 1, price, 1)
            val value = price * lots.toBigDecimal()
            val holding = Holding(uid, instrument.type, lots.toBigDecimal(), value, profile)
            val outcome = TradeOutcome(trade, TradeStatus.ACCEPTED, lots, value, emptyList())
            return ProFormaResult(listOf(outcome), PortfolioState(listOf(holding), before.cashRub - value), Ratio.ZERO, null)
        }
        val current = result(request.lots)
        val inspection = TradeInspection(current, result(10))
        CheckResult.Done(account, instrument, price, if (request.price == null) now else null, current, PolicyStatus.DRAFT,
            before, CheckContext(profile, limits, inspection, mapOf(uid to "TEST"), null))
    }, CheckRenderer()), clock) { emptyList() }

    private fun Reply.data(label: String) = (markup as Markup.Inline).rows.flatten().single { it.text == label }.data
    private fun Reply.tap(label: String) = checkNotNull(dialog.resolve(data(label))).invoke()

    @Test
    fun `manual result details and maximum reuse the calculation and expire old buttons`() {
        val report = dialog.manual("buy TEST 2 10")
        report.html shouldNotContain "Облигации:"
        report.data("Максимум по политике") shouldNotContain "TEST"
        val details = report.tap("Подробности")
        details.html shouldContain "Облигации:"
        dialog.resolve(report.data("Изменить цену")) shouldBe null
        val max = details.tap("Кратко").tap("Максимум по политике")
        max.html shouldContain "Запрошено: 10 лотов"
        max.html shouldContain "К списанию: 100,00 ₽"
        max.tap("К запросу").html shouldContain "Запрошено: 2 лота"
        calls.size shouldBe 1
    }

    @Test
    fun `guided edits preserve the other field and bind account and instrument`() {
        dialog.start().tap("Покупка")
        dialog.text("test")!!.tap("5").tap("Указать цену")
        val result = dialog.text("10,123456789")!!
        result.tap("Изменить количество")
        dialog.text("0")!!.html shouldContain "лотов"
        val updated = dialog.text("3")!!
        calls.last().lots shouldBe 3
        calls.last().price shouldBe BigDecimal("10.123456789")
        calls.last().expected?.uid shouldBe uid
        calls.last().expectedAccount shouldBe "private-account"
        updated.tap("Изменить цену").tap("Указать цену")
        val fresh = dialog.text("9,75")!!
        calls.last().lots shouldBe 3
        calls.last().price shouldBe BigDecimal("9.75")
        fresh.tap("Изменить цену").tap("Последняя цена")
        calls.last().price shouldBe null
        calls.size shouldBe 4
    }

    @Test
    fun `latest price mode survives editing quantity and returning from preview does not fetch again`() {
        val result = dialog.manual("buy TEST 2")
        val fresh = result.tap("Изменить количество").tap("5")
        calls.last().lots shouldBe 5
        calls.last().price shouldBe null
        val preview = fresh.tap("Максимум по политике")
        preview.tap("Изменить цену").tap("Назад").tap("К запросу").html shouldContain "Запрошено: 5 лотов"
        calls.size shouldBe 2
    }

    @Test
    fun `new check invalidates previous details and an identical maximum is not offered`() {
        val first = dialog.manual("buy TEST 10")
        (first.markup as Markup.Inline).rows.flatten().any { it.text == "Максимум по политике" } shouldBe false
        first.tap("Новая проверка").html shouldContain "операцию"
        dialog.resolve(first.data("Подробности")) shouldBe null
        calls.size shouldBe 1
    }

    @Test
    fun `long details page through a single report without losing markup or calculating twice`() {
        val many = (1..80).map { index ->
            val id = InstrumentUid("held-$index")
            Holding(id, InstrumentType.SHARE, BigDecimal.ONE, BigDecimal.ONE, profile.copy(uid = id))
        }
        val portfolio = PortfolioState(many, BigDecimal("100"))
        val names = many.associate { it.uid to "A&${it.uid.value.substringAfter('-')}" } + (uid to "TEST")
        val long = CheckDialog(CheckCommand({ request ->
            calls += request
            val trade = ProposedTrade(uid, TradeSide.BUY, 2, 1, BigDecimal.TEN, 1)
            val policy = InvestmentPolicy(PolicyStatus.DRAFT,
                Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal.TEN, 1),
                    AssetClass.entries.associateWith { Band(Ratio.ofPercent("25"), policyCap) }, Ratio.ofPercent("15"),
                    Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)), limits,
                Tactical(TradeSide.entries.associateWith { Confidence.MEDIUM }, StagedBuying(3, 5), Ratio.ofPercent("5"),
                    PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, Ratio.ofPercent("10"), 30, 2),
                    setOf(ThesisReviewEvent.REPORT)),
                Universe(false, "TEST", setOf("ofz"), true, emptySet(), 5, 2, 60, emptySet()), emptyList())
            val inspection = ProForma.inspect(policy, portfolio, profile, trade)
            CheckResult.Done(account, instrument, BigDecimal.TEN, now, inspection.result, PolicyStatus.DRAFT,
                portfolio, CheckContext(profile, limits, inspection, names, null))
        }, CheckRenderer()), clock) { emptyList() }
        fun Reply.next(label: String) = long.resolve(data(label))!!.invoke()
        val first = long.manual("buy TEST 2 10").next("Подробности")
        first.html shouldContain "Страница 1 из"
        first.html shouldContain "A&amp;1"
        var page = first
        while ((page.markup as Markup.Inline).rows.flatten().any { it.text == "Далее →" }) {
            (page.html.length <= TELEGRAM_MESSAGE_LIMIT) shouldBe true
            page = page.next("Далее →")
        }
        page.html shouldContain "Заявка не выставлялась"
        page.next("← Ранее").next("Кратко").html shouldContain "К списанию"
        long.resolve(first.data("Далее →")) shouldBe null
        calls.size shouldBe 1
    }

    @Test
    fun `finished check does not consume normal text and cannot be reopened after timeout`() {
        val report = dialog.manual("buy TEST 2")
        dialog.text("99") shouldBe null
        now = now.plusSeconds(600)
        dialog.resolve(report.data("Изменить цену")) shouldBe null
        calls.size shouldBe 1
    }
}
