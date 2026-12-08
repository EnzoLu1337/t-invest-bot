package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckResult

class CheckCommandTest {
    @Test
    fun `invalid arguments return complete Russian usage`() {
        CheckCommand({ error("service must not run") }, CheckRenderer()).run("buy SBER 0") shouldBe
            "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }

    @Test
    fun `valid request passes parsed request to service and renders reply`() {
        var called = ""
        val command = CheckCommand({ request ->
            called = "${request.side}:${request.ticker}:${request.lots}"
            CheckResult.Rejected("рейтинг неизвестен")
        }, CheckRenderer())

        command.run("купить sber 1") shouldBe "<b>Проверка плана</b>\n⚠️ рейтинг неизвестен"
        called shouldBe "BUY:SBER:1"
    }
}
