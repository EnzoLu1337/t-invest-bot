package ru.enzolu.invest.digest.policy

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PolicyParserTest {

    @Test
    fun `parses decimal scalars as exact values and builds all four asset classes`() {
        val result = PolicyParser.parse(VALID)
        result.shouldBeInstanceOf<PolicyLoad.Loaded>().policy.let { policy ->
            policy.status.name shouldBe "DRAFT"
            policy.strategic.allocation.keys shouldBe ru.enzolu.invest.domain.policy.AssetClass.entries.toSet()
            policy.limits.commissionRate.value.toPlainString() shouldBe "0.000400000000"
            policy.limits.positionShare.soft.value.toPlainString() shouldBe "0.080000000000"
            policy.rules shouldBe listOf("Не усреднять без нового повода")
        }
    }

    @Test
    fun `collects path errors and rejects unknown keys`() {
        val invalid = PolicyParser.parse(VALID.replace("soft: 0.08", "soft: 0.15")
            .replace("risk_profile: moderate", "risk_profile: moderate\n  typo: true"))
        val errors = invalid.shouldBeInstanceOf<PolicyLoad.Invalid>().errors
        errors.any { it.contains("strategic.typo") } shouldBe true
        errors.any { it.contains("limits.position_share") } shouldBe true
    }

    @Test
    fun `file source re-reads changes and reports missing path`(@TempDir directory: Path) {
        val path = directory.resolve("policy.yaml")
        FilePolicySource(path).load() shouldBe PolicyLoad.Missing(path.toString())
        Files.writeString(path, VALID)
        (FilePolicySource(path).load() as PolicyLoad.Loaded).policy.status.name shouldBe "DRAFT"
        Files.writeString(path, VALID.replace("status: draft", "status: approved"))
        (FilePolicySource(path).load() as PolicyLoad.Loaded).policy.status.name shouldBe "APPROVED"
    }

    companion object {
        private val VALID = """
            status: draft
            strategic:
              horizon_years: 5
              risk_profile: moderate
              contributions: { monthly_rub: 10000, day_of_month: 10 }
              allocation:
                shares: { target: 0.50, band: 0.10 }
                bonds: { target: 0.30, band: 0.10 }
                funds: { target: 0.10, band: 0.05 }
                cash: { target: 0.10, band: 0.05 }
              max_drawdown_alert: 0.15
              rebalancing: { method: contributions_first, trigger: band_breach }
            limits:
              position_share: { soft: 0.08, hard: 0.12 }
              issuer_share: { soft: 0.12, hard: 0.18 }
              sector_share: { soft: 0.25, hard: 0.35 }
              factor_share: { banks: { soft: 0.20, hard: 0.30 } }
              tranche_share_of_cash: { soft: 0.10, hard: 0.20 }
              min_cash_share_after_plan: 0.05
              liquidity: { shares_min_avg_daily_value_rub: 10000000, bonds_min_avg_daily_value_rub: 1000000 }
              credit:
                corporate_min_rating: A-
                forbidden: [subordinated, perpetual, structured, defaulted]
                max_floater_share_of_bonds: 0.30
                max_corporate_issuer_share: 0.05
              commission_rate: 0.0004
            tactical:
              min_confidence: { BUY: medium, SELL: medium }
              staged_buying: { tranches: 3, min_days_between_buys: 5 }
              buy_on_dips: { drawdown_from_20d_high: 0.05 }
              pre_catalyst_buy: { allowed: true, min_confidence: high }
              averaging_down:
                allowed: true
                min_loss_from_avg_price: 0.10
                thesis_confirmed_within_days: 30
                max_times_per_position: 2
              thesis_review: { on: [report, dividend_change, invalidation, review_due] }
            universe:
              qualified_investor: false
              shares: MOEXBMI
              bonds: [ofz, corporate]
              funds: true
              currencies: [RUB]
              max_new_candidates_per_week: 5
              max_new_ideas_per_digest: 2
              candidate_cooldown_days: 60
              exclude: []
            rules: ["Не усреднять без нового повода"]
        """.trimIndent()
    }
}
