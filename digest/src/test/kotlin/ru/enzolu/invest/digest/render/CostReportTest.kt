package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.LlmCall
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.port.ProviderBudget

class CostReportTest {
    @Test
    fun `unknown prices zero prices and reservations are disjoint`() {
        val unknown = LlmCall(LlmTask.REVIEW, "m", LlmUsage(false))
        val free = LlmCall(LlmTask.REVIEW, "m", LlmUsage(true, java.math.BigDecimal.ZERO))
        summarizeCost(listOf(unknown)).knownUsd shouldBe null
        summarizeCost(listOf(free)).knownUsd shouldBe java.math.BigDecimal.ZERO
        val mixed = summarizeCost(listOf(unknown, free, free.copy(usage = null)))
        mixed.unpriced shouldBe 1
        mixed.pending shouldBe 1
        mixed.failed shouldBe 1
        mixed.reviews shouldBe 3
    }

    private val today = LocalDate.parse("2026-12-19")

    @Test
    fun `daily report groups tasks and distinguishes unknown cost and incomplete calls from free calls`() {
        val html = costReport(today, 4, listOf(
            LlmCall(LlmTask.IDEAS, "test<&>", LlmUsage(true, "0.001234567".toBigDecimal(), 30, 20, 10, estimated = true)),
            LlmCall(LlmTask.IDEAS, "test<&>", LlmUsage(false)),
            LlmCall(LlmTask.SEARCH, null, LlmUsage(true, 0.toBigDecimal())),
            LlmCall(LlmTask.EXTRACTION, "model", null),
        ))
        html shouldContain "19.12.2026"
        html shouldContain "4 из 4"
        html shouldContain "лимит исчерпан"
        html shouldContain "Идеи · test&lt;&amp;&gt; · 2"
        html shouldContain "0,001234567 USD"
        html shouldContain "по тарифу"
        html shouldContain "Без цены · 1"
        html shouldContain "Без результата · 1"
        html shouldContain "Ошибки · 1"
        html shouldContain "вход 30"
        html shouldContain "выход 20"
        html shouldContain "кэш 10"
    }

    @Test fun `warn at eighty per cent of the local request cap and separate assistant routes`() {
        val calls = List(3) { LlmCall(LlmTask.ASSISTANT, "m", LlmUsage(true)) } +
            LlmCall(LlmTask.DEEP, "s", LlmUsage(false))
        costReport(today, 5, calls).also {
            it shouldContain "Вопросы · m · 3"
            it shouldContain "Подробный разбор · s · 1"
            it shouldContain "Осталось запросов · 1"
        }
        costReport(today, 6, calls) shouldNotContain "Осталось запросов"
    }

    @Test
    fun `missing prices never become a zero total`() {
        val html = costReport(today, 80, listOf(LlmCall(LlmTask.DIGEST, "test", LlmUsage(true))))
        html shouldContain "Стоимость неизвестна"
        html shouldNotContain "0 USD"
        html shouldNotContain "лимит исчерпан"
    }

    @Test
    fun `provider budget warnings and rejections stay in private cost report`() {
        val html = costReport(today, 80, emptyList(), ProviderBudget(
            usedUsd = "8.5".toBigDecimal(), limitUsd = "10".toBigDecimal(),
            warningThreshold = "0.8".toBigDecimal(), rejection = "budget exceeded",
        ))
        html shouldContain "Бюджет провайдера почти исчерпан"
        html shouldContain "Провайдер отклонил запросы · budget exceeded"
    }

    @Test
    fun `provider budget report reconciles provider spend with known local ledger cost`() {
        val html = costReport(today, 80, listOf(
            LlmCall(LlmTask.DIGEST, "model", LlmUsage(true, "2.25".toBigDecimal())),
            LlmCall(LlmTask.ASSISTANT, "model", LlmUsage(false)),
        ), ProviderBudget(usedUsd = "3.00".toBigDecimal(), limitUsd = "10".toBigDecimal()))

        html shouldContain "Сверка провайдера · 3 USD"
        html shouldContain "локально учтено 2,25 USD"
        html shouldContain "разница 0,75 USD"
    }
}
