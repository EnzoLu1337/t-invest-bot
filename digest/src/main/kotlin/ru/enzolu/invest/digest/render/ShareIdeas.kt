package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.profile.FactorTags
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.digest.analysis.PortfolioStates
import ru.enzolu.invest.digest.analysis.ShareScreener
import ru.enzolu.invest.digest.analysis.shareNeed
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.policy.InstrumentOverride
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

class ShareIdeas(
    private val accounts: () -> List<StoredAccount>,
    private val watch: () -> List<Watched>,
    private val analyze: (AccountSync) -> PolicyView?,
    private val history: ShareScreens,
    private val screen: ShareScreener,
    private val clock: Clock,
    private val worker: Executor,
    private val corrections: OverridesSource,
) {
    private val running = AtomicBoolean()
    @Volatile private var retryAfter = Instant.MIN

    fun report(start: Boolean): String {
        val now = clock.instant()
        val week = FinancialObservation.weekOf(now)
        val day = now.moscowDate()
        val previous = MarketCalendar.previousTradingDay(day)
        val stored = accounts().filter { it.account.brokerType != BrokerAccountType.DFA }
        val syncs = stored.mapNotNull { it.sync }
        val incomplete = "Нужен свежий полный снимок портфеля. Обновите через /portfolio."
        if (syncs.size != stored.size || syncs.any { account ->
                val snapshot = account.snapshot
                snapshot.takenAt > now || snapshot.takenAt.moscowDate() < previous ||
                    !snapshot.cashObserved || !snapshot.totalValueObserved || !account.consistency.ok
            }) return incomplete
        val main = syncs.filter(PortfolioStates::isEligible).maxByOrNull { it.snapshot.totalValue.amount }
            ?: return incomplete
        val view = analyze(main) ?: return incomplete
        val policy = (view.load as? PolicyLoad.Loaded)?.policy ?: return "Политика недоступна."
        val overrides = (corrections.load() as? OverridesLoad.Loaded)?.overrides ?: return incomplete
        val state = view.state ?: return incomplete
        if (!view.cashValued || view.unvalued.isNotEmpty() || view.overridesErrors.isNotEmpty() ||
            state.totalRub.signum() <= 0 || state.cashRub.signum() < 0 ||
            state.holdings.any { it.pieces.signum() <= 0 || it.valueRub.signum() <= 0 }) return incomplete
        val header = "<b>Отбор акций · MOEXBMI</b>" +
            (if (policy.status == PolicyStatus.DRAFT) "\nЧерновик политики." else "") +
            "\nПо крупнейшему брокерскому счёту или ИИС."
        val universe = policy.universe
        if (universe.shares != "MOEXBMI" || CurrencyCode.RUB !in universe.currencies)
            return "$header\nПолитика не предусматривает отбор MOEXBMI в рублях."
        val band = policy.strategic.allocation.getValue(AssetClass.SHARES)
        val shares = state.holdings.filter { it.type == InstrumentType.SHARE }.sumOf { it.valueRub }
        val need = shareNeed(shares, state.cashRub, state.totalRub, band.target.value, band.band.value,
            policy.strategic.allocation.getValue(AssetClass.CASH).target.value)
            ?: return "$header\nПо политике сейчас нет потребности в новых акциях."
        val reason = when (need) {
            ShareNeed.UNDERWEIGHT -> "Доля акций ниже нижней границы."
            ShareNeed.EXCESS_CASH -> "Денег больше цели, доля акций ниже цели."
        }
        val prefix = "$header\n$reason"
        val blocked = buildSet {
            for (account in syncs) for (position in account.snapshot.positions) {
                add(position.instrumentUid.value)
                account.instruments[position.instrumentUid]?.let { add(it.ticker.uppercase()); it.isin?.let(::add) }
            }
            for (entry in watch()) { add(entry.uid.value); add(entry.ticker.uppercase()); entry.isin?.let(::add) }
            addAll(universe.exclude.map { it.uppercase() })
        }
        val eligible: (ScreenCandidate) -> Boolean = {
            it.uid.value !in blocked && it.ticker !in blocked && it.isin !in blocked &&
                allowed(it, policy, state, overrides[it.ticker] ?: overrides[it.isin])
        }
        val saved = history.find(week)
        if (saved != null) return "$prefix\n" + render(saved, saved.candidates.filter(eligible).take(universe.maxNewCandidatesPerWeek))
        if (running.get()) return "$prefix\nОтбор запущен. Результат появится в /ideas."
        if (now < retryAfter) return "$prefix\nНе удалось завершить отбор. Повтор возможен через час."
        if (!MarketCalendar.isTradingDay(day)) return "$prefix\nБлижайший отбор в торговый день."
        if (!start) return "$prefix\nЗа неделю ещё нет отбора."
        if (running.compareAndSet(false, true)) {
            worker.execute {
                try {
                    if (history.find(week) == null) {
                        val result = screen.select(week, previous, need, policy.limits.liquidity.sharesMinAvgDailyValueRub,
                            universe.maxNewCandidatesPerWeek, eligible)
                        history.save(result)
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (_: Exception) {
                    retryAfter = clock.instant().plusSeconds(3600)
                } finally {
                    running.set(false)
                }
            }
        }
        return "$prefix\nОтбор запущен. Результат появится в /ideas."
    }

    private fun allowed(item: ScreenCandidate, policy: InvestmentPolicy, state: PortfolioState,
        override: InstrumentOverride?): Boolean {
        if (item.qualifiedOnly && !policy.universe.qualifiedInvestor) return false
        val limits = policy.limits
        if (item.turnover < limits.liquidity.sharesMinAvgDailyValueRub) return false
        val sectors = state.holdings.filter { it.profile.sector == item.sector &&
            (it.type == InstrumentType.SHARE || it.type == InstrumentType.BOND && !it.profile.governmentBond) }
        if (sectors.sumOf { it.valueRub } >= state.totalRub * limits.sectorShare.hard.value) return false
        val issuer = PolicyCheck.issuerGroups(state)[override?.issuerGroup ?: item.issuer].orEmpty()
        if (issuer.sumOf { it.valueRub } >= state.totalRub * limits.issuerShare.hard.value) return false
        val factors = PolicyCheck.factorExposure(state)
        return (override?.tags ?: FactorTags.forSector(item.sector)).none { tag ->
            val limit = limits.factorShare[tag]
            limit != null && (factors[tag] ?: Ratio.ZERO) >= limit.hard
        }
    }

    private fun render(saved: ShareScreen, items: List<ScreenCandidate>) = buildString {
        append("Индекс и торги на ${RuFormat.date(saved.asOf)}. Положительные прибыль и P/E у ${saved.priced} из ${saved.members}.")
        append("\nВ углублённой проверке · ${saved.checked}. Кандидатов · ${items.size}.")
        if (items.isEmpty()) append("\nПодходящих новых бумаг нет.")
        for (row in items.take(5)) {
            append("\n\n<b>${safeText(row.ticker)}</b> · ${row.reasons.size} из 6 баллов")
            append("\nP/E ${RuFormat.number(row.pe, 2)} · медиана сектора ${RuFormat.number(row.median, 2)}")
            append("\nСредний оборот за 20 сессий · ${RuFormat.number(row.turnover, 0)} ₽")
            if ("ROE" in row.reasons) append("\nROE не ниже медианы сектора")
            if ("YIELD" in row.reasons) append("\nДивдоходность выше медианы сектора")
            if ("DEBT" in row.reasons) append("\nЧистый долг / EBITDA выше 0 и до 2 включительно")
            if ("LIQUID" in row.reasons) append("\nОборот минимум вдвое выше порога")
            row.drawdown?.let { append("\nОт максимума за 250 сессий · ${RuFormat.change(Ratio(it))}") }
        }
        if (items.size > 5) append("\nПоказаны первые пять.")
        append("\n\nДля изучения. Перед сделкой нужна отдельная проверка /check.")
    }
}
