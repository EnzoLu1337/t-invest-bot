package ru.enzolu.invest.domain.port

/** Only fixed vocabulary crosses the provider boundary. References follow input order (I1..I5). */
fun interface IdeaAdvisor {
    fun review(candidates: List<IdeaCase>): List<IdeaThesis>?
}

enum class IdeaKind { SHARE, SOVEREIGN_BOND, CORPORATE_BOND, FUND }
enum class IdeaSupport { PE_DISCOUNT, TTM_PROFIT, POSITIVE_FCF, PROFIT_GROWTH, YIELD_PREMIUM, DURATION_FITS, LIQUIDITY, LOW_FEE }
enum class IdeaRisk { EARNINGS_CYCLE, NO_ISSUER_REPORT, PROFIT_DECLINE, DRAWDOWN, RATE_CHANGE, CREDIT, REINVESTMENT, TRACKING, TOTAL_COST }
enum class IdeaAction { WATCH, DEFER }

data class IdeaCase(val kind: IdeaKind, val supports: Set<IdeaSupport>, val risks: Set<IdeaRisk>)
data class IdeaThesis(val ref: String, val action: IdeaAction, val support: IdeaSupport, val risk: IdeaRisk)
