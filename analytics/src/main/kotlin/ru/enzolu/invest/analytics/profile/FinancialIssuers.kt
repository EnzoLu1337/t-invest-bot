package ru.enzolu.invest.analytics.profile

import java.math.RoundingMode
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.money.Ratio

enum class FinancialIssuer { BANK, EXCHANGE, INSURANCE, LEASING, HOLDING, UNKNOWN }

data class FinancialExposure(val kind: FinancialIssuer, val weight: Ratio?, val members: List<InstrumentUid>)

object FinancialIssuers {
    // MOEX ISS /iss/securities/{ticker}.json description EMITTER_ID, checked 2026-12-15.
    // Legal issuers only. Never infer a subsidiary's activity from its parent or vice versa.
    private fun classify(id: String?) = when (id) {
        "484", "269", "277", "449", "784" -> FinancialIssuer.BANK // SBER, VTBR, BSPB, CBOM, SVCB
        "3455" -> FinancialIssuer.EXCHANGE // MOEX
        "9767" -> FinancialIssuer.INSURANCE // RENI
        "9474" -> FinancialIssuer.LEASING // LEAS
        "10763", "3667" -> FinancialIssuer.HOLDING // T, SFIN
        else -> null
    }

    fun exposures(state: PortfolioState, complete: Boolean): List<FinancialExposure> {
        val total = state.totalRub.takeIf { complete && it.signum() > 0 }
        return state.holdings.mapNotNull { holding ->
            val profile = holding.profile
            if (holding.type !in setOf(InstrumentType.SHARE, InstrumentType.BOND) || profile.governmentBond) return@mapNotNull null
            val issuer = profile.issuerGroup.takeIf { it.source == ProfileSource.MOEX_ISS }?.value
            val kind = classify(issuer) ?: if (profile.sector == "financial") FinancialIssuer.UNKNOWN else return@mapNotNull null
            kind to holding
        }.groupBy({ it.first }, { it.second }).map { (kind, rows) ->
            val weight = total?.let { Ratio(rows.sumOf { row -> row.valueRub }.divide(it, Ratio.SCALE, RoundingMode.HALF_EVEN)) }
            FinancialExposure(kind, weight, rows.sortedByDescending { it.valueRub }.map { it.uid })
        }.sortedByDescending { it.weight }
    }
}
