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
import ru.enzolu.invest.domain.instrument.InstrumentType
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
        candidateInstrumentRefs = setOf("I-CANDIDATE"),
        policy = PolicyContext(ru.enzolu.invest.domain.policy.PolicyStatus.APPROVED,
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
            CandidateBuyAdmission.Result.Rejected("benchmark-required")
        val index = Fact("F3", FactMetric.INDEX_CLOSE, FactValue.Decimal(BigDecimal("600"), FactUnit.POINTS),
            FactSource.MOEX_ISS, day, dimension = "MCFTR")
        CandidateBuyAdmission.admit(request.copy(facts = request.facts + index), binding, complete, idea) shouldBe
            CandidateBuyAdmission.Result.Accepted(binding, idea)
    }

    @Test
    fun `binding rejects mismatched account or uncited evidence`() {
        CandidateBuyAdmission.admit(request, binding.copy(accountRef = "other"), complete, idea) shouldBe
            CandidateBuyAdmission.Result.Rejected("account-mismatch")
        CandidateBuyAdmission.admit(request, binding.copy(evidenceIds = setOf("F1", "MISSING")), complete, idea) shouldBe
            CandidateBuyAdmission.Result.Rejected("binding-evidence-missing")
    }

    @Test
    fun `bond buy requires issue and curve yield evidence`() {
        CandidateBuyAdmission.admit(request, binding, complete, idea, InstrumentType.BOND) shouldBe
            CandidateBuyAdmission.Result.Rejected("bond-yield-evidence-required")
    }

    @Test
    fun `bond buy accepts cited issue yield curve and dirty price`() {
        val bondRequest = request.copy(facts = request.facts + listOf(
            Fact("F3", FactMetric.BOND_YIELD, FactValue.Decimal(BigDecimal("15"), FactUnit.PERCENT),
                FactSource.MOEX_ISS, day, accountRef = "main", instrumentRef = "I-CANDIDATE"),
            Fact("F4", FactMetric.CURVE_YIELD, FactValue.Decimal(BigDecimal("13"), FactUnit.PERCENT),
                FactSource.MOEX_ISS, day, accountRef = "main", instrumentRef = "I-CANDIDATE"),
            Fact("F5", FactMetric.CLOSE_TO, FactValue.Decimal(BigDecimal("1002"), FactUnit.RUB_PER_UNIT,
                CurrencyCode.RUB), FactSource.MOEX_ISS, day, accountRef = "main", instrumentRef = "I-CANDIDATE"),
        ))
        val bondBinding = binding.copy(evidenceIds = setOf("F3", "F4", "F5"))
        val bondIdea = idea.copy(
            business = EvidenceStatement("Выпуск проверен [F3]", listOf("F3")),
            valuation = EvidenceStatement("Доходность выше кривой [F3] [F4]", listOf("F3", "F4")),
            reason = EvidenceStatement("Доходность подтверждена [F3] [F4]", listOf("F3", "F4")),
            counterArgument = EvidenceStatement("Цена подтверждена [F5]", listOf("F5")),
            uncertainty = EvidenceStatement("НКД учтён [F5]", listOf("F5")),
        )
        fun admit(vararg indices: Fact) = CandidateBuyAdmission.admit(
            bondRequest.copy(facts = bondRequest.facts + indices), bondBinding, complete, bondIdea, InstrumentType.BOND)
        val index = Fact("F6", FactMetric.INDEX_CLOSE, FactValue.Decimal(BigDecimal("600"), FactUnit.POINTS),
            FactSource.MOEX_ISS, day, dimension = "RGBITR")
        val rejected = CandidateBuyAdmission.Result.Rejected("benchmark-required")
        admit() shouldBe rejected
        admit(index.copy(metric = FactMetric.CURVE_YIELD)) shouldBe rejected
        admit(index.copy(dimension = "MCFTR")) shouldBe rejected
        admit(index.copy(value = FactValue.Decimal(BigDecimal.TEN, FactUnit.PERCENT))) shouldBe rejected
        admit(index.copy(source = FactSource.TINVEST)) shouldBe rejected
        admit(index.copy(date = day.minusDays(1))) shouldBe rejected
        admit(index, index.copy(id = "F7")) shouldBe rejected
        admit(index) shouldBe CandidateBuyAdmission.Result.Accepted(bondBinding, bondIdea)
    }

    @Test
    fun `fund buy requires exact local rub close evidence`() {
        val fundBinding = binding.copy(instrumentRef = "I-FUND", code = "FUND")
        val fundIdea = idea.copy(
            instrumentRef = "I-FUND",
            business = EvidenceStatement("Фонд соответствует цели [F1]", listOf("F1")),
            valuation = EvidenceStatement("Цена фонда подтверждена [F2]", listOf("F2")),
            reason = EvidenceStatement("Ликвидность подтверждена [F2]", listOf("F2")),
        )
        val badRequest = request.copy(instrumentCodes = mapOf("I-FUND" to "FUND"),
            candidateInstrumentRefs = setOf("I-FUND"), facts = request.facts.map {
            if (it.id == "F2") it.copy(value = FactValue.Decimal(BigDecimal("250"), FactUnit.RATIO),
                source = FactSource.TINVEST, instrumentRef = "I-FUND")
            else it.copy(instrumentRef = "I-FUND")
        })
        CandidateBuyAdmission.admit(badRequest, fundBinding, complete, fundIdea, InstrumentType.ETF) shouldBe
            CandidateBuyAdmission.Result.Rejected("fund-close-evidence-required")
        val fundRequest = badRequest.copy(facts = badRequest.facts.map {
            if (it.id == "F2") it.copy(value = FactValue.Decimal(BigDecimal("250"), FactUnit.RUB_PER_UNIT,
                CurrencyCode.RUB), source = FactSource.MOEX_ISS) else it
        })
        CandidateBuyAdmission.admit(fundRequest, fundBinding, complete, fundIdea, InstrumentType.ETF) shouldBe
            CandidateBuyAdmission.Result.Rejected("benchmark-required")
        val index = Fact("F3", FactMetric.INDEX_CLOSE, FactValue.Decimal(BigDecimal("600"), FactUnit.POINTS),
            FactSource.MOEX_ISS, day, dimension = "MCFTR")
        CandidateBuyAdmission.admit(fundRequest.copy(facts = fundRequest.facts + index), fundBinding, complete,
            fundIdea, InstrumentType.ETF) shouldBe CandidateBuyAdmission.Result.Accepted(fundBinding, fundIdea)
    }

    @Test
    fun `draft policy and watch-only contexts cannot authorize a buy`() {
        val draft = request.copy(policy = request.policy.copy(status = ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT))
        listOf(draft, request.copy(candidateInstrumentRefs = emptySet())).forEach {
            CandidateBuyAdmission.admit(it, binding, complete, idea) shouldBe
                CandidateBuyAdmission.Result.Rejected("buy-not-admitted")
        }
    }
}
