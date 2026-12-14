package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Clock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.policy.ProForma
import ru.enzolu.invest.analytics.policy.ProposedTrade
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.analytics.profile.ProfileOverride
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.analysis.PortfolioStates
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.time.moscowDate

class CheckService(
    private val broker: BrokerPort,
    private val sync: PortfolioSync,
    private val marketSync: MarketDataSync,
    private val analysis: PortfolioAnalysis,
    private val policySource: PolicySource,
    private val overridesSource: OverridesSource,
    private val store: MarketStore,
    private val clock: Clock,
    private val ratings: IssueRatingSync? = null,
) {
    private fun List<AccountSync>.largestEligible() = filter(PortfolioStates::isEligible)
        .maxByOrNull { it.snapshot.totalValue.amount }

    /** Suggestions are input shortcuts, not a binding account or security selection. */
    fun suggestedTickers(): List<String> {
        val stored = sync.latestStored().largestEligible() ?: return emptyList()
        return stored.snapshot.positions.mapNotNull { position ->
            val ticker = stored.instruments[position.instrumentUid]?.ticker?.let(CheckParser::ticker) ?: return@mapNotNull null
            ticker to position
        }.groupBy({ it.first }, { it.second })
            .filterValues { positions -> positions.singleOrNull()?.quantity?.signum() == 1 }
            .keys.sorted().take(6)
    }

    fun check(request: CheckRequest): CheckResult = try {
        evaluate(request)
    } catch (e: BrokerException) {
        CheckResult.Rejected(e.message ?: "Ошибка T-Invest")
    } catch (e: Exception) {
        log.error("Policy check failed", e)
        CheckResult.Rejected("внутренняя ошибка, подробности в логах.")
    }

    private fun evaluate(request: CheckRequest): CheckResult {
        if (request.lots <= 0 || request.price?.signum()?.let { it <= 0 } == true) {
            return CheckResult.Rejected("Число лотов и цена должны быть положительными")
        }
        val policyLoad = when (val load = policySource.load()) {
            is PolicyLoad.Loaded -> load
            is PolicyLoad.Missing -> return CheckResult.Rejected("Политика не загружена: ${load.path}")
            is PolicyLoad.Invalid -> return CheckResult.Rejected("Ошибка в файле инвестиционной политики")
        }
        val overridesLoad = when (val load = overridesSource.load()) {
            is OverridesLoad.Loaded -> load
            is OverridesLoad.Invalid -> return CheckResult.Rejected("Ошибка в файле ручных уточнений")
        }
        val accountSync = sync.syncAll().largestEligible()
            ?: return CheckResult.Rejected("Нет подходящего брокерского счёта или ИИС")
        val heldInstrument = accountSync.snapshot.positions.firstNotNullOfOrNull { position ->
            accountSync.instruments[position.instrumentUid]?.takeIf { it.ticker.equals(request.ticker, ignoreCase = true) }
        }
        val instrument = heldInstrument ?: broker.findInstrument(request.ticker)
            ?: return CheckResult.Rejected("Инструмент не найден: ${request.ticker}")
        val heldPosition = accountSync.snapshot.positions.firstOrNull { it.instrumentUid == instrument.uid }
        if (heldPosition == null) marketSync.syncInstrument(instrument) // Warnings are logged, never rendered.

        val today = clock.instant().moscowDate()
        val fxDate = accountSync.snapshot.tradingDate
        val fx = store.fxRates.findRange(fxDate.minusDays(PortfolioAnalysis.FX_LOOKBACK_DAYS), fxDate)
            .sortedBy { it.date }.associate { it.currency to it.toFxRate() }
        fun toRub(amount: BigDecimal, currency: CurrencyCode): BigDecimal? =
            if (currency == CurrencyCode.RUB) amount else fx[currency]?.let { amount * it.rate }
        val cash = accountSync.snapshot.cash
        if (toRub(cash.amount, cash.currency) == null) return CheckResult.Rejected("Не удалось оценить деньги в рублях")
        val series = MarketDataSync.seriesOf(instrument)
        val bars = series?.let {
            store.bars.findRange(it.secid, it.board, today.minusDays(PortfolioAnalysis.HISTORY_DAYS), today)
        }.orEmpty()
        val last = if (request.price == null) broker.lastPrice(instrument.uid) else null
        val price = (request.price ?: last?.price)?.takeIf { it.signum() > 0 }
            ?: return CheckResult.Rejected("Нет цены инструмента")
        fun noFx(currency: CurrencyCode) = CheckResult.Rejected("Нет курса ЦБ для ${currency.code}")
        val unitPriceRub = if (instrument.type == InstrumentType.BOND) {
            val nominal = requireNotNull(instrument.nominal) // Instrument invariant.
            val accruedRub = if (heldPosition != null) {
                val accrued = heldPosition.accruedInterest ?: return CheckResult.Rejected("нет НКД")
                if (heldPosition.quantity.signum() <= 0) return CheckResult.Rejected("нет НКД")
                val perBond = accrued.amount.divide(heldPosition.quantity, BigMath.MC)
                toRub(perBond, accrued.currency) ?: return noFx(accrued.currency)
            } else {
                val accrued = bars.maxByOrNull { it.date }?.accruedInterest ?: return CheckResult.Rejected("нет НКД")
                val currency = series?.let { store.bondSchedules.findBySecids(listOf(it.secid)).singleOrNull()?.faceUnit }
                    ?: nominal.currency
                toRub(accrued, currency) ?: return noFx(currency)
            }
            val cleanRub = toRub((nominal.amount * price).movePointLeft(2), nominal.currency)
                ?: return noFx(nominal.currency)
            cleanRub + accruedRub
        } else {
            toRub(price, instrument.currency) ?: return noFx(instrument.currency)
        }
        if (unitPriceRub.signum() <= 0) return CheckResult.Rejected("Некорректная рублёвая цена")
        val override = (overridesLoad.overrides[instrument.ticker.uppercase()]
            ?: instrument.isin?.uppercase()?.let(overridesLoad.overrides::get))?.let {
            ProfileOverride(it.issuerGroup, it.tags, it.rating, it.bondFeatures)
        }
        if (request.side == TradeSide.BUY && instrument.type == InstrumentType.BOND && override?.rating == null) {
            ratings?.refreshCandidate(instrument)
        }
        val now = clock.instant()
        val heldProfiles = analysis.analyze(accountSync, policyLoad, overridesLoad, now).profiles
        val (before, unvalued) = PortfolioStates.of(accountSync, heldProfiles, fx::get)
        if (unvalued.isNotEmpty()) return CheckResult.Rejected("Не удалось оценить все позиции в рублях")

        val profiles = if (instrument.uid in heldProfiles) heldProfiles else {
            val info = series?.let { store.securityInfo.findBySecids(listOf(it.secid)).singleOrNull() }
            heldProfiles + (instrument.uid to ProfileBuilder.build(instrument, info, InstrumentStats.of(bars), override, now,
                analysis.candidateRating(instrument, now)))
        }
        val policy = policyLoad.policy
        val trade = ProposedTrade(instrument.uid, request.side, request.lots, instrument.lot, unitPriceRub,
            priority = 1, instrumentType = instrument.type)
        val result = ProForma.run(policy, before, profiles, listOf(trade), tranchePlanOverride = false)
        return CheckResult.Done(accountSync.account, instrument, price, last?.time, result, policy.status, before)
    }

    private companion object {
        val log = LoggerFactory.getLogger(CheckService::class.java)
    }
}
