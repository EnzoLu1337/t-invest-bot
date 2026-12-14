package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.telegram.api.Markup

class CheckDialogTest {
    private var now = Instant.EPOCH
    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = Clock.fixed(now, zone)
    }
    private val calls = mutableListOf<CheckRequest>()
    private val check = CheckCommand({ calls += it; CheckResult.Rejected("<отказ>") }, CheckRenderer())
    private val share = CheckSuggestion(InstrumentUid("fixture"), "TEST", InstrumentType.SHARE, 10, CurrencyCode.RUB)
    private val bond = share.copy(uid = InstrumentUid("bond"), ticker = "TESTB", type = InstrumentType.BOND, lot = 1)
    private val dialog = CheckDialog(check, clock) { listOf(share, bond) }
    private fun Reply.data(label: String) = (markup as Markup.Inline).rows.flatten().single { it.text == label }.data
    private fun Reply.tap(label: String) = checkNotNull(dialog.resolve(data(label))).invoke()

    @Test
    fun `all pages are reachable and lot metadata survives paging and typed selection`() {
        var reads = 0
        val many = CheckDialog(check, clock) {
            reads++
            (1..13).map { share.copy(ticker = "T$it", uid = InstrumentUid("id-$it")) }
        }
        fun Reply.next(label: String) = many.resolve(data(label))!!.invoke()
        val first = many.start().next("Покупка")
        first.html shouldContain "1 из 3"
        val second = first.next("Далее →")
        many.resolve(first.data("T1")) shouldBe null
        val last = second.next("Далее →")
        last.html shouldContain "3 из 3"
        last.next("← Ранее").next("Далее →").next("T13").next("Назад").html shouldContain "3 из 3"
        many.text("T1")!!.html shouldContain "1 лот = 10 шт."
        reads shouldBe 1
        calls shouldBe emptyList()
    }

    @Test
    fun `typed held bond uses percent hints and unknown input does not assume a security type`() {
        dialog.start().tap("Продажа")
        dialog.text("testb")!!.tap("1").html shouldContain "от номинала"
        dialog.start().tap("Покупка")
        val unknown = dialog.text("OTHER")!!
        unknown.html shouldNotContain "1 лот ="
        unknown.tap("1").html shouldContain "облигаций"
    }

    @Test
    fun `issued choices are single step and final evaluation happens once`() {
        val first = dialog.start()
        val ticker = first.tap("Покупка")
        dialog.resolve(first.data("Продажа")) shouldBe null
        ticker.data("TEST") shouldNotContain "TEST"
        val price = ticker.tap("TEST").tap("5")
        price.html shouldNotContain "номинала"
        price.html shouldContain "50 шт."
        price.html shouldContain "RUB"
        calls shouldBe emptyList()
        val result = price.tap("Последняя цена")
        result.html shouldContain "&lt;отказ&gt;"
        dialog.resolve(price.data("Последняя цена")) shouldBe null
        dialog.text("200") shouldBe null
        calls shouldBe listOf(CheckRequest(TradeSide.BUY, "TEST", 5, null, share))
    }

    @Test
    fun `manual fields reject injected arguments and preserve decimal precision`() {
        dialog.start().tap("Продажа").tap("Другой тикер")
        dialog.text("<bad>")!!.html shouldNotContain "<bad>"
        dialog.text("TEST 3")!!.html shouldContain "тикер"
        val lots = dialog.text("abc")!!
        lots.tap("Другое количество")
        for (invalid in listOf("0", "3 5", "1.1", "2147483648")) dialog.text(invalid)!!.html shouldContain "лотов"
        dialog.text("3")!!.tap("Указать цену")
        for (invalid in listOf("0", "1,2.3", "1e3", "-1")) dialog.text(invalid)!!.html shouldContain "цену"
        calls shouldBe emptyList()
        val guided = dialog.text("12,345678901")!!
        guided.html shouldBe check.run("sell ABC 3 12.345678901")
        val expected = CheckRequest(TradeSide.SELL, "ABC", 3, BigDecimal("12.345678901"))
        calls shouldBe listOf(expected, expected)
    }

    @Test
    fun `back and correction rotate choices and cancel ends the draft`() {
        val lots = dialog.start().tap("Покупка").tap("TEST")
        val retry = dialog.text("-1")!!
        dialog.resolve(lots.data("5")) shouldBe null
        val price = retry.tap("10")
        val again = price.tap("Указать цену").tap("Назад")
        dialog.resolve(price.data("Последняя цена")) shouldBe null
        again.tap("Назад").tap("Назад").tap("Назад").tap("Отмена")
        dialog.text("TEST") shouldBe null
        calls shouldBe emptyList()
    }

    @Test
    fun `expired and pre-restart buttons cannot affect another check`() {
        val old = dialog.start().data("Продажа")
        now = now.plusSeconds(600)
        dialog.resolve(old) shouldBe null
        val active = dialog.start()
        dialog.resolve(old) shouldBe null
        CheckDialog(check, clock) { emptyList() }.resolve(active.data("Покупка")) shouldBe null
        active.tap("Продажа")
        now = now.plusSeconds(600)
        dialog.text("TEST")!!.html shouldContain "/check"
        dialog.text("5") shouldBe null
    }

    @Test
    fun `unavailable stored suggestions do not prevent typed input`() {
        val fallback = CheckDialog(check, clock) { error("storage error") }
        val prompt = fallback.resolve(fallback.start().data("Покупка"))!!.invoke()
        prompt.html shouldContain "тикер"
        prompt.html shouldNotContain "storage error"
        fallback.text("TEST")!!.html shouldContain "лотов"
        calls shouldBe emptyList()
    }
}
