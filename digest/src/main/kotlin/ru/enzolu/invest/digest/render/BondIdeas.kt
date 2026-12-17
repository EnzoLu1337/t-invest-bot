package ru.enzolu.invest.digest.render

import java.time.Instant
import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.profile.FactorTags
import ru.enzolu.invest.digest.analysis.BondScreener
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.policy.InstrumentOverride
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.BondNeed
import ru.enzolu.invest.domain.port.BondScreen
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

internal class BondIdeas(
    private val policy: InvestmentPolicy,
    private val state: PortfolioState,
    private val main: AccountSync,
    private val now: Instant,
    private val screener: BondScreener,
) {
    private val today = now.moscowDate()
    private val universe = policy.universe
    private val limits = policy.limits
    val enabled = "ofz" in universe.bonds || "corporate" in universe.bonds && screener.ratingsEnabled

    fun need(schedules: (Collection<String>) -> List<BondSchedule>): BondNeed? {
        val held = state.holdings.filter { it.type == InstrumentType.BOND }
        val value = held.sumOf { it.valueRub }
        val allocation = policy.strategic.allocation
        val band = allocation.getValue(AssetClass.BONDS)
        if (value < state.totalRub * (band.target.value - band.band.value)) return BondNeed.UNDERWEIGHT
        if (value < state.totalRub * band.target.value &&
            state.cashRub > state.totalRub * allocation.getValue(AssetClass.CASH).target.value) return BondNeed.EXCESS_CASH
        val codes = held.mapNotNull { main.instruments[it.uid]?.takeIf { issue ->
            issue.currency == CurrencyCode.RUB && issue.type == InstrumentType.BOND
        }?.ticker }.toSet()
        if (codes.isEmpty()) return null
        return BondNeed.REPLACEMENT.takeIf {
            schedules(codes).any { schedule ->
                schedule.secid in codes && schedule.faceUnit == CurrencyCode.RUB &&
                    schedule.fetchedAt <= now && schedule.fetchedAt > now.minus(MarketDataSync.REFERENCE_MAX_AGE) &&
                    schedule.amortizations.any { it.maturity && it.value.signum() > 0 &&
                        it.date > today && it.date <= today.plusDays(60) }
            }
        }
    }

    fun allowed(item: BondCandidate, override: InstrumentOverride?, cached: Boolean): Boolean {
        if (item.maturity <= today || item.qualifiedOnly && !universe.qualifiedInvestor ||
            main.account.brokerType == BrokerAccountType.IIS && !item.forIis ||
            item.turnover < limits.liquidity.bondsMinAvgDailyValueRub || !override?.bondFeatures.isNullOrEmpty()) return false
        val factors = PolicyCheck.factorExposure(state)
        val tags = override?.tags ?: (FactorTags.forSector(item.sector) + FactorTag.RATE_SENSITIVE)
        if (tags.any { tag -> limits.factorShare[tag]?.let { (factors[tag] ?: Ratio.ZERO) >= it.hard } == true }) return false
        if (item.government) return "ofz" in universe.bonds
        if ("corporate" !in universe.bonds || item.board != "TQCB" || !screener.ratingsEnabled) return false
        val grade = item.rating?.let(CreditRating::parse) ?: return false
        if (grade < limits.credit.corporateMinRating || cached && screener.grade(item.isin) != grade) return false
        val issuer = PolicyCheck.issuerGroups(state)[override?.issuerGroup ?: item.issuer].orEmpty()
        if (issuer.sumOf { it.valueRub } >= state.totalRub * limits.issuerShare.hard.value ||
            issuer.filter { it.type == InstrumentType.BOND }.sumOf { it.valueRub } >=
                state.totalRub * limits.credit.maxCorporateIssuerShare.value) return false
        val sector = state.holdings.filter { it.profile.sector == item.sector &&
            (it.type == InstrumentType.SHARE || it.type == InstrumentType.BOND && !it.profile.governmentBond) }
        return sector.sumOf { it.valueRub } < state.totalRub * limits.sectorShare.hard.value
    }

    fun render(need: BondNeed?, saved: BondScreen?, items: List<BondCandidate>) = buildString {
        append("<b>Облигации</b> · ")
        append(when (need) {
            BondNeed.UNDERWEIGHT -> "Доля ниже нижней границы."
            BondNeed.EXCESS_CASH -> "Денег больше цели, доля облигаций ниже цели."
            BondNeed.REPLACEMENT -> "Погашение в ближайшие 60 дней."
            null -> "Сейчас нет потребности в новых выпусках."
        })
        if ("corporate" in universe.bonds && !screener.ratingsEnabled)
            append("\nКорпоративные выпуски пропущены, проверка рейтингов отключена.")
        if (need == null || saved == null) return@buildString
        append("\nТорги на ${RuFormat.date(saved.asOf)} · проверено ${saved.checked} · кандидатов ${items.size}.")
        if (saved.ratingChecks > 0) append("\nПроверок рейтинга выпуска · ${saved.ratingChecks}.")
        if (items.isEmpty()) append("\nПодходящих новых выпусков нет.")
        for (row in items) {
            append("\n\n<b>${safeText(row.ticker)}</b> · ")
            append(if (row.government) "ОФЗ" else "рейтинг ${safeText(requireNotNull(row.rating))}")
            append(" · ${row.score} из 3 баллов")
            append("\nДоходность к погашению ${RuFormat.percentValue(row.yieldPercent)}")
            append("\nРазница с кривой ОФЗ ${RuFormat.pp(Pp(row.spread))}")
            append("\nДюрация Маколея ${row.durationDays} дн. · погашение ${RuFormat.date(row.maturity)}")
            append("\nСредний оборот за 20 сессий · ${RuFormat.number(row.turnover, 0)} ₽")
        }
    }
}
