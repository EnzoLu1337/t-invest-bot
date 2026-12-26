package ru.enzolu.invest.config

import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.Optional
import ru.enzolu.invest.digest.analysis.IncomeAnalysis
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.evaluation.RecommendationEvaluationReport
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.digest.analysis.IncomeView
import ru.enzolu.invest.digest.analysis.IncomeAccount
import ru.enzolu.invest.analytics.portfolio.FinancialPeriod
import ru.enzolu.invest.digest.render.explain
import ru.enzolu.invest.digest.render.coverage
import ru.enzolu.invest.digest.render.movementWarnings
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.digest.evaluation.RecommendationFactReport
import ru.enzolu.invest.digest.evaluation.RecommendationReport
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.CorporateEventsSync
import ru.enzolu.invest.digest.check.CheckService
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.domain.port.LastIssue

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebAppConfig {
    @Bean
    fun telegramWebAppAuth(telegram: TelegramProperties, web: WebAppProperties, clock: Clock) =
        TelegramWebAppAuth(telegram.botToken, telegram.chatId, clock,
            Duration.ofSeconds(web.initDataMaxAgeSeconds))

    @Bean
    fun webPortfolioSource(sync: PortfolioSync): WebPortfolioSource = WebPortfolioSource(sync::latestStored)

    @Bean
    fun webCorporateCalendarSource(sync: PortfolioSync, calendar: Optional<CorporateCalendar>, clock: Clock): WebCorporateCalendarSource =
        WebCorporateCalendarSource(sync, calendar.orElse(null), clock)

    @Bean
    fun webIdeasService(watchlist: Watchlist, sync: PortfolioSync, broker: BrokerPort, clock: Clock,
        ideas: org.springframework.beans.factory.ObjectProvider<ru.enzolu.invest.digest.render.ShareIdeas>): WebIdeasService =
        WebIdeasService(watchlist, sync::storedAccounts, broker, clock) { ideas.getIfAvailable()?.lastScreen() }

    @Bean
    fun webPositionService(sync: PortfolioSync, clock: Clock): WebPositionService =
        WebPositionService(sync::storedAccounts, clock)

    @Bean
    fun webRefreshService(portfolio: PortfolioSync, market: MarketDataSync, corporate: Optional<CorporateEventsSync>, clock: Clock): WebRefreshService =
        WebRefreshService(portfolio, market, corporate.orElse(null), clock)

    @Bean
    fun webCostService(ledger: Optional<LlmLedger>, clock: Clock, properties: OmniRouteProperties): WebCostService =
        WebCostService(ledger.orElse(null), clock, properties.maxCallsPerDay)

    @Bean
    fun webDigestSource(store: Optional<DigestRunStore>, clock: Clock): WebDigestSource =
        WebDigestSource(store.orElse(null), clock)

    @Bean
    fun webWhySource(observations: ObservationHistory, issue: LastIssue) = observationWebWhySource(observations, issue)

    @Bean
    fun webCheckSuggestionsSource(service: CheckService): WebCheckSuggestionsSource = checkWebSuggestionsSource(service)

    @Bean
    fun webCheckExecutionSource(service: CheckService): WebCheckExecutionSource = checkWebExecutionSource(service)

    @Bean
    fun webReviewAccountResolver(sync: PortfolioSync,
        review: org.springframework.beans.factory.ObjectProvider<ru.enzolu.invest.digest.review.PortfolioReviewService>,
    ): WebReviewAccountResolver = WebReviewAccountResolver { runId, ref, instrumentRef ->
        review.getIfAvailable()?.let { resolveReviewAccount(sync, it, runId, ref, instrumentRef) }
    }

    @Bean
    fun webResearchActionSource(command: Optional<ResearchCommand>): WebResearchActionSource = researchWebActionSource(command.orElse(null))

    @Bean
    fun webIncomeSource(sync: PortfolioSync, snapshots: ru.enzolu.invest.domain.port.PortfolioSnapshotRepository,
        operations: ru.enzolu.invest.domain.port.OperationRepository,
        instruments: ru.enzolu.invest.domain.port.InstrumentRepository,
        bars: ru.enzolu.invest.domain.port.MarketBarRepository,
        actions: ru.enzolu.invest.digest.analysis.InstrumentActionsSource,
        clock: Clock,
    ): WebIncomeSource {
        val analysis = IncomeAnalysis(snapshots, operations, instruments, bars, actions)
        return WebIncomeSource { from, through ->
            analysis.read(sync.storedAccounts(), clock.instant(), from, through).toWeb()
        }
    }

    @Bean
    fun webEvaluationSource(report: RecommendationEvaluationReport, clock: Clock): WebEvaluationSource =
        WebEvaluationSource { days ->
            val through = clock.instant().moscowDate()
            val from = through.minusDays(days - 1)
            val (snapshot, summary) = report.report(from, through)
            WebEvaluationResponse(
                from = from.toString(), through = through.toString(), total = summary.total, ready = summary.ready,
                pending = summary.pending, insufficientData = summary.insufficientData, triggered = summary.triggered,
                forecastExcess = summary.forecastExcess?.toPlainString(), signalExcess = summary.signalExcess?.toPlainString(),
                forecastReturn = summary.forecastReturn?.toPlainString(), benchmarkReturn = summary.benchmarkReturn?.toPlainString(),
                hitRate = summary.hitRate?.toPlainString(), hits = summary.hits, hitSamples = summary.hitSamples, priceOnly = summary.priceOnly,
                averageDrawdown = summary.averageDrawdown?.toPlainString(),
                benchmarkHits = summary.benchmarkHits, benchmarkSamples = summary.benchmarkSamples,
                benchmarkHitRate = summary.benchmarkHitRate?.toPlainString(), noEntry = summary.noEntry,
                unverifiedUnits = snapshot.unverifiedUnits,
                sandboxPriceSamples = summary.sandboxPriceSamples,
                sandboxPriceAdvantageRub = summary.sandboxPriceAdvantageRub?.toPlainString(),
                byAction = summary.byAction.map { it.toWeb() }, byAssetClass = summary.byAssetClass.map { it.toWeb() },
                missingInstruments = snapshot.missingInstruments, missingBars = snapshot.missingBars,
                shadowOrders = WebShadowExecution(
                    orders = snapshot.execution.orders, planned = snapshot.execution.planned,
                    filled = snapshot.execution.filled, partial = snapshot.execution.partial,
                    rejected = snapshot.execution.rejected, unknown = snapshot.execution.unknown,
                    averageFillRatio = snapshot.execution.averageFillRatio?.toPlainString(),
                    averageAdverseSlippage = snapshot.execution.averageAdverseSlippage?.toPlainString(),
                ),
                recommendations = snapshot.recommendations.map(RecommendationReport::toWeb),
            )
        }

    @Bean
    fun webStatusSource(service: OperationalStatusService): WebStatusSource = WebStatusSource {
        service.read().toWeb()
    }

    @Bean
    fun webResearchSource(news: ru.enzolu.invest.domain.port.NewsSource, clock: Clock): WebResearchSource =
        createWebResearchSource(news, clock)

    @Bean
    fun webMarketSource(overview: ru.enzolu.invest.digest.analysis.MarketOverview): WebMarketSource =
        createWebMarketSource(overview)

    @Bean
    fun webShadowSource(
        accounts: ru.enzolu.invest.domain.port.AccountRepository,
        orders: ru.enzolu.invest.domain.port.ShadowOrderRepository,
        properties: TinvestProperties,
        shadow: Optional<ShadowOrderService>,
        sandboxPortfolio: Optional<SandboxPortfolioReader>,
        instruments: InstrumentRepository,
        clock: Clock,
    ): WebShadowSource = shadowStatusSource(accounts, orders, properties, shadow, sandboxPortfolio, instruments, clock)
}

fun interface WebPortfolioSource {
    fun latestStored(): List<AccountSync>
}

internal fun IncomeView.toWeb(): WebIncomeResponse {
    val webAccounts = accounts.map { it.toWeb(from, through) }
    return WebIncomeResponse(
        from = from.toString(),
        through = through.toString(),
        accounts = webAccounts,
        periods = accounts.flatMap { it.toWebPeriods(from, through) },
    )
}

private fun IncomeAccount.toWeb(from: LocalDate, through: LocalDate): WebIncomeAccount {
    val coverage = coverage(from, through, suggest = true)
    val period = coverage.period
    val whole = coverage.end == through
    return WebIncomeAccount(
        name = name,
        accountRef = accountRef,
        label = label,
        takenAt = takenAt?.toString(),
        availableThrough = coverage.end?.toString(),
        complete = coverage.complete,
        currencies = period?.currencies.orEmpty().sortedBy { it.code }.mapNotNull { currency ->
            period?.currency(currency, whole)
        },
        warning = coverage.warning,
        gaps = coverage.gaps,
        suggested = coverage.suggested,
        securities = period?.securities.orEmpty().map { row ->
            val instrument = instruments[row.uid]
            WebIncomeSecurity(
                ticker = instrument?.ticker,
                name = instrument?.name,
                assetClass = instrument?.type?.name,
                currency = row.currency.code,
                quantity = row.quantity?.toPlainString(),
                opening = row.opening?.amount?.toPlainString(),
                closing = row.closing?.amount?.toPlainString(),
                realized = row.realized?.amount?.toPlainString(),
                unrealized = row.unrealizedChange?.amount?.toPlainString(),
                total = row.net?.takeIf { whole }?.amount?.toPlainString(),
                gap = row.gap?.explain() ?: coverage.warning?.takeUnless { whole },
                account = label,
                accountRef = accountRef,
                dividends = row.cash.dividends.amount.toPlainString(),
                coupons = row.cash.coupons.amount.toPlainString(),
                taxes = (row.cash.withheld + row.cash.refunded).amount.toPlainString(),
                fees = row.cash.fees.amount.toPlainString(),
            )
        },
    )
}

private fun IncomeAccount.toWebPeriods(from: LocalDate, through: LocalDate): List<WebIncomePeriod> {
    val source = history ?: return emptyList()
    val end = takenAt?.moscowDate()?.let { minOf(it, through) } ?: return emptyList()
    val first = maxOf(from, source.firstDay)
    if (first > end) return emptyList()

    fun mapPeriod(start: LocalDate, finish: LocalDate, granularity: String): WebIncomePeriod {
        val coverage = coverage(start, finish)
        val period = coverage.period
        return WebIncomePeriod(
            account = label,
            accountRef = accountRef,
            from = start.toString(),
            through = finish.toString(),
            granularity = granularity,
            complete = coverage.complete,
            warning = coverage.warning,
            gaps = coverage.gaps,
            currencies = period?.currencies.orEmpty().sortedBy { it.code }.mapNotNull {
                period?.currency(it, coverage.end == finish)
            },
        )
    }

    val daily = generateSequence(first) { day -> day.plusDays(1).takeIf { it <= end } }
        .map { day -> mapPeriod(day, day, "day") }
        .toList()
    val monthly = generateSequence(YearMonth.from(first)) { month -> month.plusMonths(1).takeIf { it.atDay(1) <= end } }
        .map { month ->
            val start = maxOf(from, month.atDay(1))
            val finish = minOf(through, month.atEndOfMonth())
            mapPeriod(start, finish, "month")
        }
        .toList()
    return daily + monthly
}

private fun FinancialPeriod.currency(currency: CurrencyCode, wholeRange: Boolean): WebIncomeCurrency {
    val cash = cash[currency]
    val securities = securities.filter { it.currency == currency }
    val measured = snapshotResult?.takeIf { it.currency == currency }
    val total = this.total(currency).takeIf { wholeRange }
    val absentPayment = "0".takeIf { total != null }
    fun total(values: List<Money?>) = values.filterNotNull().takeIf { it.isNotEmpty() }?.let { values ->
        values.reduce(Money::plus).amount.toPlainString()
    }
    return WebIncomeCurrency(
        currency = currency.code,
        dividends = cash?.dividends?.amount?.toPlainString() ?: absentPayment,
        coupons = cash?.coupons?.amount?.toPlainString() ?: absentPayment,
        taxes = cash?.let { (it.withheld + it.refunded).amount.toPlainString() } ?: absentPayment,
        fees = cash?.fees?.amount?.toPlainString() ?: absentPayment,
        realized = total(securities.map { it.realized }),
        unrealized = total(securities.map { it.unrealizedChange }),
        total = total?.amount?.toPlainString(),
        knownSubtotal = if (total == null) knownSubtotal(currency)?.amount?.toPlainString() else null,
        variationMargin = variationMargin[currency]?.amount?.toPlainString(),
        snapshotResult = measured?.amount?.toPlainString(),
        openingAt = measured?.let { openingAt?.toString() },
        closingAt = measured?.let { closingAt?.toString() },
        unresolved = movementWarnings(currency),
        realizedPartial = securities.any { it.realized == null },
        unrealizedPartial = securities.any { it.unrealizedChange == null },
    )
}

private fun RecommendationFactReport.toWeb() = WebRecommendationFact(
    id, metric, value, unit, date.toString(), source, label, displayValue, sourceLabel, instrumentCode,
)

private fun RecommendationReport.toWeb() = WebRecommendationReport(
    issuedDate = issuedDate.toString(),
    runId = runId,
    version = version,
    previousRunId = previousRunId,
    code = code,
    action = action.name,
    stance = stance.name,
    thesis = thesis,
    valuation = valuation,
    supportingFacts = supportingFacts.map(RecommendationFactReport::toWeb),
    contextFacts = contextFacts.map(RecommendationFactReport::toWeb),
    comparisonFacts = comparisonFacts.map(RecommendationFactReport::toWeb),
    sourceFactIds = sourceFactIds,
    counterArgument = counterArgument,
    uncertainty = uncertainty,
    horizonDays = horizonDays,
    validUntil = validUntil.toString(),
    entryConditions = entryConditions,
    cancellationConditions = cancellationConditions,
    requestedLots = requestedLots,
    positionLots = positionLots,
    lotSize = lotSize,
    amountRub = amountRub?.toPlainString(),
    maxBudgetRub = maxBudgetRub?.toPlainString(),
    policyBlocks = policyBlocks,
    policyConstraints = policyConstraints,
    policyDraft = policyDraft,
    currentStatus = currentStatus,
    sandboxExecutions = sandboxExecutions.map { execution ->
        WebRecommendationExecution(
            recommendationRunId = execution.recommendationRunId,
            status = execution.status,
            requestedLots = execution.requestedLots,
            executedLots = execution.executedLots,
            fillRatio = execution.fillRatio.toPlainString(),
            adverseSlippage = execution.adverseSlippage?.toPlainString(),
            referencePrice = execution.referencePrice.toPlainString(),
            executedPrice = execution.executedPrice?.toPlainString(),
        )
    },
    forecastReturn = forecastReturn?.toPlainString(), priceOnly = priceOnly, officialOrdinal = officialOrdinal,
    benchmarkReturn = benchmarkReturn?.toPlainString(),
    forecastExcess = forecastExcess?.toPlainString(),
    hit = hit,
    benchmarkHit = benchmarkHit, noEntry = noEntry, unverifiedUnits = unverifiedUnits,
    sandboxPriceAdvantageRub = sandboxPriceAdvantageRub?.toPlainString(),
    maxDrawdown = maxDrawdown?.toPlainString(),
    evaluationStatus = evaluationStatus,
    history = history.map { version ->
        WebRecommendationVersion(version.issuedDate.toString(), version.runId, version.version, version.action.name, version.thesis)
    },
)

internal fun OperationalStatus.toWeb() = WebOperationalStatus(
    generatedAt = generatedAt.toString(),
    overall = overall,
    portfolio = portfolio.toWeb(),
    marketData = marketData.toWeb(),
    digest = digest.toWeb(),
    synchronization = synchronization.toWeb(),
    research = research.toWeb(),
    sandboxExecutor = sandboxExecutor.toWeb(),
    ai = ai.toWeb(),
    warnings = warnings,
    review = review.toWeb(),
    weeklySelection = weeklySelection,
    ratings = ratings?.toWeb(),
)

private fun OperationalComponent.toWeb() = WebOperationalComponent(
    state = state,
    observedAt = observedAt?.toString(),
    ageSeconds = ageSeconds,
    runId = runId,
    title = title,
    ratingCoverage = ratingCoverage,
    detail = detail,
    warnings = warnings,
)

private fun ru.enzolu.invest.analytics.evaluation.EvaluationSlice.toWeb() = WebEvaluationSlice(
    key = key,
    total = total,
    ready = ready,
    averageReturn = averageReturn?.toPlainString(),
    averageExcess = averageExcess?.toPlainString(),
    hitRate = hitRate?.toPlainString(),
    averageDrawdown = averageDrawdown?.toPlainString(),
    benchmarkHitRate = benchmarkHitRate?.toPlainString(), benchmarkSamples = benchmarkSamples,
)
