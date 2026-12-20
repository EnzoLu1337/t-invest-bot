package ru.enzolu.invest.digest.decision

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.digest.TradeIdea
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence

class CandidateBuyAdmissionTest {
    private val day = LocalDate.parse("2026-12-20")
    private val binding = CandidateBuyBinding(
        InstrumentUid("uid-share"), 42, "main", "SBER", setOf("F1", "F2"), "I-CANDIDATE",
    )
    private val request = DecisionRequest(
        facts = listOf(
            Fact("F1", FactMetric.PE_RATIO, FactValue.Decimal(BigDecimal("8"), FactUnit.RATIO),
                FactSource.TINVEST, day, accountRef = "main", instrumentRef = "I-CANDIDATE"),
            Fact("F2", FactMetric.CLOSE_TO, FactValue.Decimal(BigDecimal("250"), FactUnit.RUB_PER_UNIT,
                CurrencyCode.RUB), FactSource.MOEX_ISS, day, accountRef = "main", instrumentRef = "I-CANDIDATE"),
        ),
        instrumentCodes = mapOf("I-CANDIDATE" to "SBER"),
        policy = PolicyContext(ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT,
            AssetClass.entries.associateWith { Band(Ratio(BigDecimal("0.10")), Ratio(BigDecimal("0.05"))) },
            Ratio(BigDecimal("0.20"))),
    )
    private val idea = TradeIdea(
        "main", "I-CANDIDATE", TradeSide.BUY, 1, BigDecimal("30000"), Confidence.HIGH, day.plusDays(30), 180,
        EvidenceStatement("Сильная компания [F1]", listOf("F1")),
        EvidenceStatement("Оценка ниже порога [F1]", listOf("F1")),
        EvidenceStatement("Цена подтверждена [F2]", listOf("F2")),
        EvidenceStatement("Риск снижения [F2]", listOf("F2")),
        EvidenceStatement("Данные ограничены [F1]", listOf("F1")),
    )
    private val complete = CandidatePromotionEvidence(true, true, true, true, true, false)

    @Test
    fun `accepted buy keeps candidate identity and model idea`() {
        CandidateBuyAdmission.admit(request, binding, complete, idea) shouldBe
            CandidateBuyAdmission.Result.Accepted(binding, idea)
    }

    @Test
    fun `binding rejects mismatched account or uncited evidence`() {
        CandidateBuyAdmission.admit(request, binding.copy(accountRef = "other"), complete, idea) shouldBe
            CandidateBuyAdmission.Result.Rejected("account-mismatch")
        CandidateBuyAdmission.admit(request, binding.copy(evidenceIds = setOf("F1", "MISSING")), complete, idea) shouldBe
            CandidateBuyAdmission.Result.Rejected("binding-evidence-missing")
    }
}
