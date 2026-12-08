package ru.enzolu.invest.analytics.returns

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band

class PolicyBenchmarkTest {
    private fun r(text: String) = Ratio(BigDecimal(text))
    private fun date(text: String) = LocalDate.parse(text)

    @Test
    fun `key rate accrues simple ACT 365 on every calendar day with rate in effect`() {
        val rates = listOf(KeyRate(date("2026-01-01"), BigDecimal("14")),
            KeyRate(date("2026-01-06"), BigDecimal("15")))

        val accrual = KeyRateAccrual.of(rates, date("2026-01-01"), date("2026-01-11"))

        // Five days at 14% plus five at 15%: (5×0.14 + 5×0.15) / 365 = 1.45 / 365.
        accrual shouldBe Ratio(BigDecimal("0.003972602740"))
    }

    @Test
    fun `key rate needs a rate in effect at start and empty period accrues zero`() {
        KeyRateAccrual.of(listOf(KeyRate(date("2026-01-02"), BigDecimal("14"))),
            date("2026-01-01"), date("2026-01-03")) shouldBe null
        KeyRateAccrual.of(listOf(KeyRate(date("2026-01-01"), BigDecimal("14"))),
            date("2026-01-01"), date("2026-01-01")) shouldBe Ratio.ZERO
    }

    @Test
    fun `benchmark weights share and fund return equally and uses bond and cash series`() {
        val allocation = mapOf(
            AssetClass.SHARES to Band(r("0.50"), r("0.10")),
            AssetClass.BONDS to Band(r("0.30"), r("0.10")),
            AssetClass.FUNDS to Band(r("0.10"), r("0.10")),
            AssetClass.CASH to Band(r("0.10"), r("0.10")),
        )

        // 0.50×0.10 + 0.30×0.20 + 0.10×0.10 + 0.10×0.001 = 0.1201.
        PolicyBenchmark.of(allocation, r("0.10"), r("0.20"), r("0.001")) shouldBe r("0.1201")
        PolicyBenchmark.of(allocation, r("0.10"), null, r("0.001")) shouldBe null
    }
}
