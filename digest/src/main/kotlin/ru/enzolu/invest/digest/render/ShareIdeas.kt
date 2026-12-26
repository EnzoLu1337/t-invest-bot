package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.policy.ProForma
import ru.enzolu.invest.analytics.policy.ProposedTrade
import ru.enzolu.invest.analytics.policy.TradeEvidence
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.analytics.profile.FactorTags
import ru.enzolu.invest.analytics.profile.ProfileOverride
import ru.enzolu.invest.digest.analysis.CandidateInsights
import ru.enzolu.invest.digest.analysis.CandidateResearch
import ru.enzolu.invest.digest.analysis.ReviewState
import ru.enzolu.invest.digest.analysis.ReviewTarget
import ru.enzolu.invest.digest.analysis.targets
import ru.enzolu.invest.digest.analysis.CandidateDecision
import ru.enzolu.invest.digest.analysis.CandidateDecisions
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.digest.analysis.PortfolioStates
import ru.enzolu.invest.digest.analysis.BondScreener
import ru.enzolu.invest.digest.analysis.FundScreener
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.FundScreens
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.port.BoardQuote
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.BondScreens
import ru.enzolu.invest.digest.analysis.ShareScreener
import ru.enzolu.invest.digest.analysis.candidateRead
import ru.enzolu.invest.digest.analysis.shareNeed
import ru.enzolu.invest.digest.analysis.sharePreference
import ru.enzolu.invest.digest.analysis.shareScore
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.policy.InstrumentOverride
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.digest.decision.allowsCandidate
import ru.enzolu.invest.digest.decision.bondQuote
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.IdeaAdvisor
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchStatus
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.CandidateKind
import ru.enzolu.invest.domain.port.CandidateLifecycle
import ru.enzolu.invest.domain.port.CandidateLifecycleEntry
import ru.enzolu.invest.domain.port.CandidateTransition
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence
import ru.enzolu.invest.domain.port.WatchOrigin
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.portfolio.AccountKind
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
    private val bonds: BondScreens,
    private val bondScreen: BondScreener,
    private val schedules: (Collection<String>) -> List<BondSchedule>,
    private val funds: FundScreens,
    private val fundScreen: FundScreener,
    private val research: CandidateResearch,
    private val insights: CandidateInsights,
    advisor: IdeaAdvisor? = null,
    private val lifecycle: CandidateLifecycle? = null,
    private val candidateStore: Watchlist? = null,
    private val storedCurve: (LocalDate) -> List<GCurvePoint> = { emptyList() },
) {
    private val running = AtomicBoolean()
    private val selection = AtomicReference(ScreenOutcome(FinancialObservation.weekOf(clock.instant())))

    fun lastScreen(): ScreenOutcome {
        val week = FinancialObservation.weekOf(clock.instant())
        return selection.get().takeIf { it.week == week } ?: ScreenOutcome(week)
    }

    fun lastScreenState(): String = lastScreen().state.name

    private fun failedSelection(now: Instant, category: ScreenCategory) {
        val end = clock.instant()
        retryAfter = end.plusSeconds(3600)
        selection.set(ScreenOutcome(FinancialObservation.weekOf(now), ScreenState.SOURCE_FAILED,
            now, end, category, failedCategories = 1, nextEligibleAt = retryAfter))
    }

    @Volatile private var retryAfter = Instant.MIN

    @Volatile private var reviewRetryAfter = Instant.MIN

    private val theses = advisor?.let { IdeaTheses(it, worker, clock) }

    fun ai(): String {
        if (theses == null) return "ИИ для идей выключен. Локальный разбор доступен в /ideas."
        return report(start = false, ai = theses)
    }

    @Synchronized
    fun report(start: Boolean): String {
        if (!start) return report(false, null)
        val now = clock.instant()
        return try {
            report(true, null)
        } catch (error: Exception) {
            if (!running.get()) failedSelection(now, ScreenCategory.INPUT)
            if (error is InterruptedException) Thread.currentThread().interrupt()
            "Не удалось подготовить недельный отбор. Повтор возможен через час."
        }
    }

    private fun realAccounts() = accounts().filter {
        it.account.active && it.account.kind == AccountKind.REAL && it.account.brokerType != BrokerAccountType.DFA
    }

    /** Read persisted weekly screens for digest ranking without running selection or research. */
    fun rankingCandidates(now: Instant): List<ResearchCandidate> = rankingCandidates(now, forReview = false)

    private fun rankingCandidates(
        now: Instant,
        forReview: Boolean,
        screenStatus: ((WeeklyScreenStatus) -> Unit)? = null,
    ): List<ResearchCandidate> {
        val week = FinancialObservation.weekOf(now)
        val stored = realAccounts()
        val policy = runCatching {
            val main = stored.mapNotNull { it.sync }
                .filter(PortfolioStates::isEligible)
                .maxByOrNull { it.snapshot.totalValue.amount }
            val load = main?.let { analyze(it)?.load } as? PolicyLoad.Loaded
            load?.policy
        }.getOrNull() ?: run {
            screenStatus?.invoke(WeeklyScreenStatus.INPUT_INCOMPLETE)
            return emptyList()
        }
        val policyExcluded = policy.universe.exclude.map(String::uppercase).toSet()
        val blocked = buildSet {
            addAll(policyExcluded)
            stored.forEach { account ->
                account.sync?.let { sync ->
                    sync.snapshot.positions.forEach { position ->
                        add(position.instrumentUid.value)
                        sync.instruments[position.instrumentUid]?.let { instrument ->
                            add(instrument.ticker.uppercase())
                            instrument.isin?.let(::add)
                        }
                    }
                }
            }
            watch().forEach { entry ->
                add(entry.uid.value)
                add(entry.ticker.uppercase())
                entry.isin?.let(::add)
            }
        }
        val reviews = research.current(now)
        fun allowed(uid: String, ticker: String, isin: String) =
            uid !in blocked && ticker.uppercase() !in blocked && isin !in blocked &&
                !reviews.excluded(ru.enzolu.invest.domain.instrument.InstrumentUid(uid), isin)
        val previousWeek = week.minusDays(7)
        val previousShares = runCatching { history.find(previousWeek) }.getOrNull()
        val previousBonds = runCatching { bonds.find(previousWeek) }.getOrNull()
        val previousFunds = runCatching { funds.find(previousWeek) }.getOrNull()
        val previousStates = buildMap<Pair<CandidateKind, String>, CandidateState> {
            previousShares?.candidates.orEmpty()
                .forEach { put(CandidateKind.SHARE to it.uid.value, candidateState(it.shareScore, CandidateFingerprint.shareParts(it))) }
            previousBonds?.candidates.orEmpty()
                .forEach { put(CandidateKind.BOND to it.uid.value, candidateState(it.score, CandidateFingerprint.bondParts(it))) }
            previousFunds?.candidates.orEmpty()
                .forEach { put(CandidateKind.FUND to it.listing.uid.value, candidateState(it.score, CandidateFingerprint.fundParts(it))) }
            lifecycle?.find(previousWeek).orEmpty().forEach {
                putIfAbsent(it.kind to it.uid.value, CandidateState(it.score, it.fingerprint))
            }
        }
        fun status(kind: CandidateKind, uid: InstrumentUid, score: Int, fingerprint: String): String = when (val previous = previousStates[kind to uid.value]) {
            null -> "новая идея"
            else -> if (previous.score == score &&
                (previous.fingerprint.isEmpty() || previous.fingerprint == fingerprint)) "сохранённый отбор"
            else "изменённый отбор"
        }
        fun attributes(vararg values: Pair<String, String?>): Map<String, String> = values
            .filter { (_, value) -> !value.isNullOrBlank() }
            .associate { (key, value) -> key to requireNotNull(value) }
        val shareScreen = history.find(week)
        val savedBonds = bonds.find(week)
        val savedFunds = funds.find(week)
        val ranked = buildList {
            shareScreen?.let { screen ->
                screen.candidates.sortedWith(sharePreference).forEach { candidate ->
                    if (forReview && !policy.universe.allowsCandidate(InstrumentType.SHARE, "TQBR", candidate.qualifiedOnly))
                        return@forEach
                    if (allowed(candidate.uid.value, candidate.ticker, candidate.isin)) add(
                        candidateState(candidate.shareScore, CandidateFingerprint.shareParts(candidate)).let { current ->
                            val previous = previousStates[CandidateKind.SHARE to candidate.uid.value]
                            val status = status(CandidateKind.SHARE, candidate.uid, candidate.shareScore, current.fingerprint)
                            ResearchCandidate(candidate.uid, candidate.ticker, CandidateCategory.SHARE,
                                candidate.shareScore, screen.asOf, status,
                                current.fingerprint, candidateChanges(previous, current),
                                attributes(
                                    "assetClass" to "SHARE", "sector" to candidate.sector,
                                    "issuer" to candidate.issuer, "pe" to candidate.pe.toPlainString(),
                                    "sectorMedianPe" to candidate.median.toPlainString(),
                                    "turnover20" to candidate.turnover.toPlainString(),
                                    "drawdown" to candidate.drawdown?.toPlainString(),
                                    "dividendYield" to candidate.dividendYield?.toPlainString(),
                                    "screenReasons" to candidate.reasons.sorted().joinToString(","),
                                    "qualifiedOnly" to candidate.qualifiedOnly.toString(),
                                    "screenAsOf" to screen.asOf.toString(), "screenStatus" to status,
                                    "screenChange" to candidateChanges(previous, current),
                                ),
                            )
                        },
                    )
                }
            }
            savedBonds?.let { screen ->
                screen.candidates.forEach { candidate ->
                    if (forReview && !policy.universe.allowsCandidate(InstrumentType.BOND, candidate.board, candidate.qualifiedOnly))
                        return@forEach
                    if (allowed(candidate.uid.value, candidate.ticker, candidate.isin)) add(
                        candidateState(candidate.score, CandidateFingerprint.bondParts(candidate)).let { current ->
                            val previous = previousStates[CandidateKind.BOND to candidate.uid.value]
                            val status = status(CandidateKind.BOND, candidate.uid, candidate.score, current.fingerprint)
                            ResearchCandidate(candidate.uid, candidate.ticker, CandidateCategory.BOND,
                                candidate.score, screen.asOf, status, current.fingerprint, candidateChanges(previous, current),
                                attributes(
                                    "assetClass" to "BOND", "sector" to candidate.sector, "board" to candidate.board,
                                    "issuer" to candidate.issuer, "issueYield" to candidate.yieldPercent.toPlainString(),
                                    "curveYield" to candidate.benchmark.toPlainString(),
                                    "durationDays" to candidate.durationDays.toString(),
                                    "rating" to candidate.rating, "maturity" to candidate.maturity.toString(),
                                    "turnover20" to candidate.turnover.toPlainString(),
                                    "fitsHorizon" to candidate.fitsHorizon.toString(),
                                    "liquid" to candidate.liquid.toString(),
                                    "qualifiedOnly" to candidate.qualifiedOnly.toString(),
                                    "scheduleCoverage" to "UNAVAILABLE",
                                    "screenAsOf" to screen.asOf.toString(), "screenStatus" to status,
                                    "screenChange" to candidateChanges(previous, current),
                                ),
                            )
                        },
                    )
                }
            }
            savedFunds?.let { screen ->
                screen.candidates.forEach { candidate ->
                    val listing = candidate.listing
                    if (forReview && !policy.universe.allowsCandidate(InstrumentType.ETF, "TQBR", listing.qualifiedOnly))
                        return@forEach
                    if (allowed(listing.uid.value, listing.ticker, listing.isin)) add(
                        candidateState(candidate.score, CandidateFingerprint.fundParts(candidate)).let { current ->
                            val previous = previousStates[CandidateKind.FUND to listing.uid.value]
                            val status = status(CandidateKind.FUND, listing.uid, candidate.score, current.fingerprint)
                            ResearchCandidate(listing.uid, listing.ticker, CandidateCategory.FUND,
                                candidate.score, screen.asOf, status, current.fingerprint, candidateChanges(previous, current),
                                attributes(
                                    "assetClass" to "FUND", "sector" to listing.sector,
                                    "focus" to listing.focus, "fee" to listing.fee?.toPlainString(),
                                    "turnover20" to candidate.turnover.toPlainString(),
                                    "lowerFee" to candidate.lowerFee.toString(),
                                    "qualifiedOnly" to listing.qualifiedOnly.toString(),
                                    "trackingCoverage" to "UNAVAILABLE", "priceCoverage" to "UNAVAILABLE",
                                    "screenAsOf" to screen.asOf.toString(), "screenStatus" to status,
                                    "screenChange" to candidateChanges(previous, current),
                                ),
                            )
                        },
                    )
                }
            }
        }.groupBy { it.uid }.values.mapNotNull { rows ->
            rows.singleOrNull()
        }
        if (screenStatus != null) {
            val saved = listOfNotNull(shareScreen?.candidates?.size, savedBonds?.candidates?.size, savedFunds?.candidates?.size)
                .takeIf { it.isNotEmpty() }?.sum()
            val previous = previousShares != null || previousBonds != null || previousFunds != null
            val state = selection.get().takeIf { it.week == week }?.state ?: ScreenState.IDLE
            screenStatus(state.weeklyStatus(saved, previous, ranked.isNotEmpty()))
        }
        return ranked
    }

    /** Exposes newly screened identities with an explicit partial screen-only coverage state. */
    fun reviewCandidates(
        now: Instant,
        accountRefsById: Map<Long, String>,
        admitted: Collection<CandidateBuyContext> = emptyList(),
        screenStatus: (WeeklyScreenStatus) -> Unit = {},
    ): List<ReviewCandidate> {
        val accounts = realAccounts().filter { it.sync?.let(PortfolioStates::isEligible) == true && it.account.id in accountRefsById }
        if (accounts.isEmpty()) {
            screenStatus(WeeklyScreenStatus.INPUT_INCOMPLETE)
            return emptyList()
        }
        return rankingCandidates(now, forReview = true, screenStatus = screenStatus).take(12).flatMapIndexed { index, candidate ->
            accounts.mapIndexedNotNull { accountIndex, account ->
                val accountId = requireNotNull(account.account.id)
                val accountRef = accountRefsById.getValue(accountId)
                // An admitted binding carries stronger evidence. Duplicate screen rows could downgrade it.
                if (admitted.any { it.binding.uid == candidate.uid && it.binding.accountId == accountId })
                    return@mapIndexedNotNull null
                val reference = "S${index + 1}"
                val coverageAttributes = when (candidate.category) {
                    CandidateCategory.SHARE -> mapOf(
                        "profitStatus" to "UNAVAILABLE",
                        "fcfStatus" to "UNAVAILABLE",
                        "newsCoverage" to "UNAVAILABLE",
                        "recentVerifiedEventIds" to "UNAVAILABLE",
                    )
                    CandidateCategory.BOND -> mapOf("scheduleCoverage" to "UNAVAILABLE")
                    CandidateCategory.FUND -> mapOf(
                        "trackingCoverage" to "UNAVAILABLE",
                        "priceCoverage" to "UNAVAILABLE",
                    )
                }
                ReviewCandidate(
                    instrumentRef = reference,
                    code = candidate.ticker,
                    accountRef = accountRef,
                    held = false,
                    evidence = listOf(ReviewEvidence(
                        id = "F${800001 + index * 16 + accountIndex}",
                        source = ReviewEvidenceSource.CANDIDATE_SCREEN,
                        date = candidate.date,
                        accountRef = accountRef,
                        instrumentRef = reference,
                        metric = "SCREEN_SCORE",
                        value = candidate.score.toBigDecimal(),
                        coverage = ReviewCoverage.PARTIAL,
                    )),
                    coverage = ReviewCoverage.PARTIAL,
                    attributes = candidate.attributes + coverageAttributes + mapOf(
                        "assetClass" to candidate.category.name,
                        "screenScore" to candidate.score.toString(),
                        "screenStatus" to candidate.status,
                        "screenChange" to candidate.change,
                        "screenAsOf" to candidate.date.toString(),
                    ).filterValues(String::isNotBlank),
                )
            }
        }
    }

    /** Persist candidate transitions only after an official digest rendered successfully. */
    fun recordOfficialLifecycle(now: Instant) {
        val store = lifecycle ?: return
        val week = FinancialObservation.weekOf(now)
        rankingCandidates(now).forEach { candidate ->
            val kind = when (candidate.category) {
                CandidateCategory.SHARE -> CandidateKind.SHARE
                CandidateCategory.BOND -> CandidateKind.BOND
                CandidateCategory.FUND -> CandidateKind.FUND
            }
            val status = when (candidate.status) {
                "новая идея" -> CandidateTransition.NEW
                "изменённый отбор" -> CandidateTransition.CHANGED
                else -> CandidateTransition.UNCHANGED
            }
            store.save(CandidateLifecycleEntry(week, candidate.uid, kind, candidate.score, status,
                candidate.change.ifBlank { "weekly-screen" }, now,
                candidate.fingerprint))
        }
    }

    /** Exposes only locally decided lifecycle changes for the official digest. */
    fun candidateStatusLines(now: Instant): List<String> = candidateStore?.candidates().orEmpty()
        .filter { it.lastResearchedAt?.let { at -> at <= now && at.moscowDate() == now.moscowDate() } == true &&
            it.status != WatchStatus.CANDIDATE }
        .sortedBy { it.ticker.uppercase() }
        .take(2)
        .map { item ->
            val status = when (item.status) {
                WatchStatus.WATCHED -> "WATCH"
                WatchStatus.REJECTED -> "REJECTED"
                WatchStatus.HELD -> "HELD"
                WatchStatus.CANDIDATE -> "CANDIDATE"
            }
            "${safeText(item.ticker)} · $status · ${safeText(item.reason ?: item.need)}"
        }

    /** Read-only dialogue view of weekly candidate transitions and local diff categories. */
    fun candidateLifecycleLines(now: Instant): List<String> = rankingCandidates(now)
        .filter { it.status != "сохранённый отбор" || it.change.isNotBlank() }
        .take(5)
        .map { candidate ->
            val changes = candidate.change.split(',').filter(String::isNotBlank).map {
                when (it) {
                    "identity" -> "идентичность"
                    "reasons" -> "причины"
                    "policy" -> "политика"
                    "score" -> "балл"
                    else -> it
                }
            }.joinToString(", ")
            buildString {
                append(safeText(candidate.ticker)).append(" · ")
                    .append(candidate.category.label).append(" · ").append(safeText(candidate.status))
                if (changes.isNotBlank()) append(" · изменения: ").append(safeText(changes))
            }
        }

    /** PREVPRICE identifies the prior close. It cannot replace a later session's legal close. */
    private fun BoardQuote.matchesClose(bar: DailyBar, session: LocalDate, unit: QuoteUnit): Boolean =
        currency in setOf("RUB", "SUR") && lot > 0 && price.signum() > 0 && previous <= session &&
            bar.secid == ticker && bar.board == board && bar.date == session && bar.unit == unit &&
            bar.close.signum() > 0 && bar.tradedValue?.signum() == 1 &&
            (previous != session || bar.close.compareTo(price) == 0)

    /** Build only fully researched share, bond and fund contexts for the official recommendation request. */
    fun candidateBuyContexts(now: Instant, accountRefsById: Map<Long, String>): Map<String, CandidateBuyContext> {
        val store = candidateStore ?: return emptyMap()
        val main = realAccounts().filter { it.account.id in accountRefsById }
            .mapNotNull { it.sync?.let { sync -> it to sync } }
            .filter { (_, sync) -> PortfolioStates.isEligible(sync) }
            .maxByOrNull { (_, sync) -> sync.snapshot.totalValue.amount } ?: return emptyMap()
        val account = main.first
        val accountId = account.account.id ?: return emptyMap()
        val accountRef = accountRefsById[accountId] ?: return emptyMap()
        val sync = main.second
        val view = analyze(sync) ?: return emptyMap()
        val policy = (view.load as? PolicyLoad.Loaded)?.policy ?: return emptyMap()
        val state = view.state ?: return emptyMap()
        val today = now.moscowDate()
        val expectedClose = MarketCalendar.expectedCloseDate(now)
        val savedShares = history.find(FinancialObservation.weekOf(now))
            ?.takeIf { it.asOf in today.minusDays(7)..today }
        val screens = savedShares?.candidates.orEmpty()
        val sharePrices = if (savedShares != null && screens.isNotEmpty())
            screen.publicCloses(savedShares.asOf, now) else emptyMap()
        val reviews = research.current(now)
        val shareInsight = insights.current(now, candidates = true, shares = screens.isNotEmpty())
        val shareFacts = shareInsight.facts(
            screens.map { ReviewTarget(it.uid, it.ticker, it.isin, "TQBR") },
            screens.map { it.uid }.toSet(),
        ).associateBy { it.uid }
        val watched = store.candidates().filter { it.status == WatchStatus.WATCHED &&
            it.lastResearchedAt?.moscowDate() == now.moscowDate() }
        val blockedOutsideIds = buildSet {
            addAll(policy.universe.exclude.map(String::uppercase))
            sync.snapshot.positions.forEach { position ->
                add(position.instrumentUid.value)
                sync.instruments[position.instrumentUid]?.let { instrument ->
                    add(instrument.ticker.uppercase())
                    instrument.isin?.let(::add)
                }
            }
            watch().forEach { item ->
                add(item.uid.value)
                add(item.ticker.uppercase())
                item.isin?.let(::add)
            }
            store.candidates().filter { it.status != WatchStatus.CANDIDATE }.forEach { item ->
                add(item.uid.value)
                add(item.ticker.uppercase())
                item.isin?.let(::add)
            }
        }
        fun newScreenAllowed(uid: InstrumentUid, ticker: String, isin: String) =
            uid.value !in blockedOutsideIds && ticker.uppercase() !in blockedOutsideIds && isin !in blockedOutsideIds &&
                !reviews.excluded(uid, isin)
        val screenedShares = screens.filter { newScreenAllowed(it.uid, it.ticker, it.isin) }.map { item ->
            WatchCandidate(item.uid, item.ticker, "TQBR", item.isin, WatchOrigin.SCREEN, "shares",
                "screen", item.shareScore, status = WatchStatus.CANDIDATE,
                lastScreenedAt = now)
        }
        val watchedShares = (watched.filter { it.bucket == "shares" }
            .mapNotNull { candidate -> screens.singleOrNull { it.uid == candidate.uid }?.let { candidate to it } }
            + screenedShares.mapNotNull { candidate -> screens.singleOrNull { it.uid == candidate.uid }?.let { candidate to it } })
            .distinctBy { it.second.uid }
            .sortedBy { it.second.ticker }
        val savedBondScreen = bonds.find(FinancialObservation.weekOf(now))
        val screenedBonds = savedBondScreen?.candidates.orEmpty().filter { newScreenAllowed(it.uid, it.ticker, it.isin) }
            .map { item ->
                WatchCandidate(item.uid, item.ticker, item.board, item.isin, WatchOrigin.SCREEN,
                    "bonds.${savedBondScreen?.need?.name?.lowercase()}", need = "screen", score = item.score,
                    status = WatchStatus.CANDIDATE,
                    lastScreenedAt = now)
            }
        val watchedBonds = (watched.filter { it.bucket.startsWith("bonds.") }
            .mapNotNull { candidate -> savedBondScreen?.candidates?.singleOrNull { it.uid == candidate.uid }?.let { candidate to it } }
            + screenedBonds.mapNotNull { candidate -> savedBondScreen?.candidates?.singleOrNull { it.uid == candidate.uid }?.let { candidate to it } })
            .distinctBy { it.second.uid }
            .sortedBy { it.second.ticker }
        val savedFundScreen = funds.find(FinancialObservation.weekOf(now))
        val screenedFunds = savedFundScreen?.candidates.orEmpty().filter {
            newScreenAllowed(it.listing.uid, it.listing.ticker, it.listing.isin)
        }.map { item ->
            WatchCandidate(item.listing.uid, item.listing.ticker, "TQBR", item.listing.isin, WatchOrigin.SCREEN,
                "funds", need = "screen", score = item.score, status = WatchStatus.CANDIDATE, lastScreenedAt = now)
        }
        val watchedFunds = (watched.filter { it.bucket == "funds" }
            .mapNotNull { candidate -> savedFundScreen?.candidates?.singleOrNull { it.listing.uid == candidate.uid }
                ?.let { candidate to it } }
            + screenedFunds.mapNotNull { candidate -> savedFundScreen?.candidates?.singleOrNull { it.listing.uid == candidate.uid }
                ?.let { candidate to it } })
            .distinctBy { it.second.listing.uid }
            .sortedBy { it.second.listing.ticker }
        return buildMap {
            var ordinal = 0
            watchedShares.forEach { (candidate, item) ->
                val screenDay = savedShares?.asOf ?: return@forEach
                if (!policy.universe.allowsCandidate(InstrumentType.SHARE, "TQBR", item.qualifiedOnly)) return@forEach
                if (candidate.board != "TQBR" || candidate.isin != item.isin || candidate.ticker != item.ticker)
                    return@forEach
                val index = ordinal++
                val target = ReviewTarget(item.uid, item.ticker, item.isin, "TQBR")
                val review = reviews.match(target) ?: return@forEach
                val bar = sharePrices.entries.singleOrNull { (metric, _) ->
                    metric.uid == item.uid && metric.ticker == item.ticker && metric.isin == item.isin &&
                        (!metric.qualifiedOnly || item.qualifiedOnly)
                }?.value ?: return@forEach
                if (review.reason != null || !review.quote.matchesClose(bar, expectedClose, QuoteUnit.CURRENCY) ||
                    item.issuer.isBlank() || item.pe.signum() <= 0) return@forEach
                val instrument = Instrument(item.uid, "candidate:${item.uid.value}", item.ticker, "TQBR", item.isin,
                    InstrumentType.SHARE, item.ticker, item.sector, review.quote.lot, CurrencyCode.RUB, null,
                    emptySet(), item.issuer, review.checkedAt, item.qualifiedOnly)
                val profile = ProfileBuilder.build(instrument, null, null, null, review.checkedAt)
                    .copy(averageTradedValue20 = item.turnover)
                val reference = "CAND_${index + 1}"
                val peId = "F${900001 + index * 10}"
                val yieldId = "F${900002 + index * 10}"
                val quoteId = "F${900003 + index * 10}"
                val pe = ru.enzolu.invest.domain.digest.Fact(peId,
                    ru.enzolu.invest.domain.digest.FactMetric.PE_RATIO,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(item.pe, ru.enzolu.invest.domain.digest.FactUnit.RATIO),
                    ru.enzolu.invest.domain.digest.FactSource.TINVEST, screenDay,
                    accountRef = accountRef, instrumentRef = reference)
                val quote = ru.enzolu.invest.domain.digest.Fact(quoteId,
                    ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(bar.close,
                        ru.enzolu.invest.domain.digest.FactUnit.RUB_PER_UNIT, CurrencyCode.RUB),
                    ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, bar.date,
                    accountRef = accountRef, instrumentRef = reference)
                val dividend = item.dividendYield?.takeIf { it.signum() >= 0 }?.let {
                    ru.enzolu.invest.domain.digest.Fact(yieldId,
                        ru.enzolu.invest.domain.digest.FactMetric.DIVIDEND_YIELD,
                        ru.enzolu.invest.domain.digest.FactValue.Decimal(it,
                            ru.enzolu.invest.domain.digest.FactUnit.PERCENT),
                        ru.enzolu.invest.domain.digest.FactSource.TINVEST, screenDay,
                        accountRef = accountRef, instrumentRef = reference)
                }
                val evidence = buildMap {
                    put(peId, TradeEvidence(screenDay, valuation = true))
                    dividend?.let { put(yieldId, TradeEvidence(screenDay, valuation = true)) }
                    put(quoteId, TradeEvidence(bar.date))
                }
                val oneLot = ProposedTrade(item.uid, ru.enzolu.invest.domain.policy.TradeSide.BUY, 1,
                    review.quote.lot, bar.close, 4, instrumentType = InstrumentType.SHARE)
                val proFormaAccepted = runCatching {
                    ProForma.inspect(policy, state, profile, oneLot).result.outcomes.single().status !=
                        ru.enzolu.invest.analytics.policy.TradeStatus.BLOCKED
                }.getOrDefault(false)
                if (!proFormaAccepted) return@forEach
                val binding = CandidateBuyBinding(item.uid, accountId, accountRef, item.ticker,
                    setOf(peId, quoteId), reference)
                val insight = shareFacts[item.uid]
                fun status(metric: Ttm) = insight?.figures?.amounts?.get(metric)?.amount?.let {
                    if (it.signum() > 0) "POSITIVE" else "NEGATIVE"
                } ?: "UNAVAILABLE"
                val eventIds = insight?.findings?.keys.orEmpty().sorted().joinToString(",")
                put(reference, CandidateBuyContext(binding,
                    CandidatePromotionEvidence(true, item.pe.signum() > 0, true, profile.issuerKnown,
                        proFormaAccepted, false), instrument, profile, bar.close, null,
                    evidence, listOfNotNull(pe, dividend, quote), attributes = mapOf(
                        "assetClass" to "SHARE",
                        "sector" to item.sector,
                        "issuer" to item.issuer,
                        "pe" to item.pe.toPlainString(),
                        "sectorMedianPe" to item.median.toPlainString(),
                        "screenReasons" to item.reasons.sorted().joinToString(","),
                        "drawdown" to item.drawdown?.toPlainString(),
                        "dividendYield" to item.dividendYield?.toPlainString(),
                        "turnover20" to item.turnover.toPlainString(),
                        "profitStatus" to status(Ttm.PROFIT),
                        "fcfStatus" to status(Ttm.FCF),
                        "recentVerifiedEventIds" to eventIds,
                        "recentVerifiedEventCount" to insight?.findings?.size?.toString(),
                        "newsCoverage" to when {
                            shareInsight.news == null -> "UNAVAILABLE"
                            shareInsight.news.page.partial -> "PARTIAL"
                            else -> "VERIFIED"
                        },
                        "financialsAsOf" to insight?.checkedAt?.moscowDate()?.toString(),
                        "issuerReportAsOf" to insight?.report?.checkedAt?.moscowDate()?.toString(),
                        "screenAsOf" to screenDay.toString(),
                        "qualifiedOnly" to item.qualifiedOnly.toString(),
                        "proposedLots" to "1",
                        "checkPrice" to bar.close.toPlainString(),
                    ).filterValues { it != null }.mapValues { it.value!! }))
            }
            val points by lazy(LazyThreadSafetyMode.NONE) {
                candidateRead { storedCurve(expectedClose) }.orEmpty()
            }
            watchedBonds.forEach { (candidate, item) ->
                if (!policy.universe.allowsCandidate(InstrumentType.BOND, item.board, item.qualifiedOnly)) return@forEach
                if (candidate.board != item.board || candidate.isin != item.isin || candidate.ticker != item.ticker)
                    return@forEach
                val index = ordinal++
                val target = ReviewTarget(item.uid, item.ticker, item.isin, item.board, item.maturity)
                val review = reviews.match(target) ?: return@forEach
                val quote = review.quote
                val screenDay = savedBondScreen?.asOf ?: return@forEach
                if (review.reason != null || screenDay > expectedClose || item.maturity <= today) return@forEach
                val instrument = candidateRead { bondScreen.instrument(item.uid) } ?: return@forEach
                if (instrument.uid != item.uid || instrument.ticker != item.ticker || instrument.isin != item.isin ||
                    instrument.classCode != item.board || instrument.type != InstrumentType.BOND ||
                    instrument.currency != CurrencyCode.RUB || instrument.nominal?.currency != CurrencyCode.RUB ||
                    quote.lot != instrument.lot || quote.price.signum() <= 0 ||
                    quote.faceUnit !in setOf("RUB", "SUR") || quote.maturity != item.maturity) return@forEach
                val bar = candidateRead { bondScreen.bar(instrument, expectedClose) } ?: return@forEach
                if (!quote.matchesClose(bar, expectedClose, QuoteUnit.PERCENT_OF_NOMINAL)) return@forEach
                val accrued = bar.accruedInterest?.takeIf { it.signum() >= 0 } ?: return@forEach
                val issueYield = bar.yieldPercent?.takeIf { it.signum() > 0 } ?: return@forEach
                val duration = bar.durationDays?.takeIf { it > 0 } ?: return@forEach
                if (screenDay == bar.date && (issueYield.compareTo(item.yieldPercent) != 0 || duration != item.durationDays))
                    return@forEach
                val benchmark = bondScreen.storedBenchmark(bar.date, points, duration) ?: return@forEach
                val nominal = instrument.nominal?.amount?.takeIf { it.signum() > 0 } ?: return@forEach
                val dirtyPrice = nominal.multiply(bar.close).movePointLeft(2) + accrued
                if (dirtyPrice.signum() <= 0 || item.turnover.signum() <= 0) return@forEach
                val info = candidateRead { bondScreen.securityInfo(instrument) } ?: return@forEach
                if (info.secid != item.ticker || info.hasDefault || info.hasTechnicalDefault ||
                    info.qualifiedOnly == null) return@forEach
                val rating = if (item.government) null else bondScreen.confirmedRating(item.isin) ?: return@forEach
                val profile = ProfileBuilder.build(instrument, info, null,
                    rating?.let { ProfileOverride(null, null, it, null) }, review.checkedAt)
                    .copy(averageTradedValue20 = item.turnover)
                if (!profile.issuerKnown || !profile.bondFeaturesKnown || profile.bondFeatures?.value?.isEmpty() != true ||
                    profile.qualifiedOnly != item.qualifiedOnly || !item.liquid ||
                    item.turnover < policy.limits.liquidity.bondsMinAvgDailyValueRub ||
                    !policy.universe.qualifiedInvestor && profile.qualifiedOnly) return@forEach
                val reference = "CAND_${index + 1}"
                val yieldId = "F${900001 + index * 10}"
                val curveId = "F${900002 + index * 10}"
                val priceId = "F${900003 + index * 10}"
                val yield = ru.enzolu.invest.domain.digest.Fact(yieldId,
                    ru.enzolu.invest.domain.digest.FactMetric.BOND_YIELD,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(issueYield,
                        ru.enzolu.invest.domain.digest.FactUnit.PERCENT),
                    ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, bar.date,
                    accountRef = accountRef, instrumentRef = reference)
                val curve = ru.enzolu.invest.domain.digest.Fact(curveId,
                    ru.enzolu.invest.domain.digest.FactMetric.CURVE_YIELD,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(benchmark,
                        ru.enzolu.invest.domain.digest.FactUnit.PERCENT),
                    ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, bar.date,
                    accountRef = accountRef, instrumentRef = reference,
                    dimension = duration.toString())
                val price = ru.enzolu.invest.domain.digest.Fact(priceId,
                    ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(dirtyPrice,
                        ru.enzolu.invest.domain.digest.FactUnit.RUB_PER_UNIT, CurrencyCode.RUB),
                    ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, bar.date,
                    accountRef = accountRef, instrumentRef = reference)
                val evidence = mapOf(yieldId to TradeEvidence(bar.date, valuation = true),
                    curveId to TradeEvidence(bar.date, valuation = true), priceId to TradeEvidence(bar.date))
                val oneLot = ProposedTrade(item.uid, ru.enzolu.invest.domain.policy.TradeSide.BUY, 1,
                    instrument.lot, dirtyPrice, 4, instrumentType = InstrumentType.BOND)
                val proFormaAccepted = runCatching {
                    ProForma.inspect(policy, state, profile, oneLot).result.outcomes.single().status !=
                        ru.enzolu.invest.analytics.policy.TradeStatus.BLOCKED
                }.getOrDefault(false)
                if (!proFormaAccepted) return@forEach
                val binding = CandidateBuyBinding(item.uid, accountId, accountRef, item.ticker,
                    setOf(yieldId, curveId, priceId), reference)
                val schedule = runCatching { schedules(listOf(item.ticker)).singleOrNull { it.secid == item.ticker } }.getOrNull()
                put(reference, CandidateBuyContext(binding,
                    CandidatePromotionEvidence(true, true, true,
                        profile.issuerKnown && profile.rating != null || profile.governmentBond,
                        proFormaAccepted, false), instrument, profile, dirtyPrice, null, evidence,
                    listOf(yield, curve, price), bondQuote = instrument.bondQuote(bar, schedule, now, dirtyPrice),
                    attributes = mapOf(
                        "assetClass" to "BOND",
                        "sector" to item.sector,
                        "issuer" to item.issuer,
                        "yieldPercent" to issueYield.toPlainString(),
                        "curveYield" to benchmark.toPlainString(),
                        "dirtyPrice" to dirtyPrice.toPlainString(),
                        "durationDays" to duration.toString(),
                        "rating" to item.rating,
                        "maturity" to item.maturity.toString(),
                        "turnover20" to item.turnover.toPlainString(),
                        "qualifiedOnly" to item.qualifiedOnly.toString(),
                        "scheduleState" to if (schedule == null) "UNAVAILABLE" else "AVAILABLE",
                        "scheduleAsOf" to schedule?.fetchedAt?.moscowDate()?.toString(),
                        "proposedLots" to "1",
                        "checkPrice" to bar.close.toPlainString(),
                    ).filterValues { it != null }.mapValues { it.value!! }))
            }
            watchedFunds.forEach { (candidate, item) ->
                if (!policy.universe.allowsCandidate(InstrumentType.ETF, "TQBR", item.listing.qualifiedOnly)) return@forEach
                val index = ordinal++
                val listing = item.listing
                if (candidate.board != "TQBR" || candidate.ticker != listing.ticker || candidate.isin != listing.isin) return@forEach
                val target = ReviewTarget(listing.uid, listing.ticker, listing.isin, "TQBR")
                val review = reviews.match(target) ?: return@forEach
                val quote = review.quote
                if (review.reason != null || quote.currency !in setOf("RUB", "SUR") || quote.price.signum() <= 0 ||
                    quote.lot <= 0 || quote.board != "TQBR" || quote.ticker != listing.ticker || quote.isin != listing.isin) return@forEach
                val bar = candidateRead { fundScreen.bar(listing, expectedClose) } ?: return@forEach
                if (!quote.matchesClose(bar, expectedClose, QuoteUnit.CURRENCY)) return@forEach
                val info = candidateRead { fundScreen.securityInfo(listing) } ?: return@forEach
                if (info.secid != listing.ticker || info.securityType !in setOf("exchange_ppif", "etf_ppif") ||
                    info.qualifiedOnly == null || info.hasDefault || info.hasTechnicalDefault) return@forEach
                val instrument = Instrument(listing.uid, "candidate:${listing.uid.value}", listing.ticker, "TQBR", listing.isin,
                    InstrumentType.ETF, listing.name, listing.sector, quote.lot, CurrencyCode.RUB, null,
                    emptySet(), info.emitterId, review.checkedAt, listing.qualifiedOnly, listing.focus)
                val profile = ProfileBuilder.build(instrument, info, null, null, review.checkedAt)
                    .copy(averageTradedValue20 = item.turnover)
                val iis = account.account.brokerType == BrokerAccountType.IIS
                if (!FundIdeas(policy, state, iis).allowed(item, null) ||
                    profile.uid != listing.uid || profile.qualifiedOnly != listing.qualifiedOnly ||
                    profile.fundFocus != listing.focus || profile.tags.isEmpty() && (listing.sector != null || listing.focus != null)) return@forEach
                val reference = "CAND_${index + 1}"
                val closeId = "F${900001 + index * 10}"
                val close = ru.enzolu.invest.domain.digest.Fact(closeId,
                    ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO,
                    ru.enzolu.invest.domain.digest.FactValue.Decimal(bar.close,
                        ru.enzolu.invest.domain.digest.FactUnit.RUB_PER_UNIT, CurrencyCode.RUB),
                    ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, bar.date,
                    accountRef = accountRef, instrumentRef = reference)
                val evidence = mapOf(closeId to TradeEvidence(bar.date, valuation = true))
                val oneLot = ProposedTrade(listing.uid, ru.enzolu.invest.domain.policy.TradeSide.BUY, 1,
                    quote.lot, bar.close, 4, instrumentType = InstrumentType.ETF)
                val proFormaAccepted = runCatching {
                    ProForma.inspect(policy, state, profile, oneLot).result.outcomes.single().status !=
                        ru.enzolu.invest.analytics.policy.TradeStatus.BLOCKED
                }.getOrDefault(false)
                if (!proFormaAccepted) return@forEach
                val binding = CandidateBuyBinding(listing.uid, accountId, accountRef, listing.ticker,
                    setOf(closeId), reference)
                put(reference, CandidateBuyContext(binding,
                    CandidatePromotionEvidence(true, true, true, true, proFormaAccepted, false), instrument, profile,
                    bar.close, null, evidence, listOf(close), attributes = mapOf(
                        "assetClass" to "FUND",
                        "sector" to listing.sector,
                        "focus" to listing.focus,
                        "fee" to listing.fee?.toPlainString(),
                        "turnover20" to item.turnover.toPlainString(),
                        "price" to bar.close.toPlainString(),
                        "priceCoverage" to "VERIFIED",
                        "trackingCoverage" to "UNAVAILABLE",
                        "qualifiedOnly" to listing.qualifiedOnly.toString(),
                        "proposedLots" to "1",
                        "checkPrice" to bar.close.toPlainString(),
                    ).filterValues { it != null }.mapValues { it.value!! }))
            }
        }
    }

    private fun report(start: Boolean, ai: IdeaTheses?): String {
        val now = clock.instant()
        val week = FinancialObservation.weekOf(now)
        val day = now.moscowDate()
        val previous = MarketCalendar.previousTradingDay(day)
        val stored = realAccounts()
        val syncs = stored.mapNotNull { it.sync }
        fun skip(message: String, state: ScreenState = ScreenState.INPUT_INCOMPLETE, next: Instant? = null): String {
            if (start && !running.get()) selection.set(ScreenOutcome(week, state, now, clock.instant(), nextEligibleAt = next))
            return message
        }
        val incomplete = "Нужен свежий полный снимок портфеля. Обновите через /portfolio."
        if (syncs.size != stored.size || syncs.any { account ->
                val snapshot = account.snapshot
                snapshot.takenAt > now || snapshot.takenAt.moscowDate() < previous ||
                    !snapshot.cashObserved || !snapshot.totalValueObserved || !account.consistency.ok
            }) return skip(incomplete)
        val main = syncs.filter(PortfolioStates::isEligible).maxByOrNull { it.snapshot.totalValue.amount }
            ?: return skip(incomplete)
        val view = analyze(main) ?: return skip(incomplete)
        val policy = (view.load as? PolicyLoad.Loaded)?.policy
            ?: return skip("Политика недоступна. Проверьте config/policy.yaml.")
        val overrides = (corrections.load() as? OverridesLoad.Loaded)?.overrides
        if (overrides == null || view.overridesErrors.isNotEmpty())
            return skip("Не удалось применить настройки инструментов. Проверьте config/instrument-overrides.yaml.")
        val state = view.state ?: return skip(incomplete)
        if (!view.cashValued || view.unvalued.isNotEmpty() ||
            state.totalRub.signum() <= 0 || state.cashRub.signum() < 0 ||
            state.holdings.any { it.pieces.signum() <= 0 || it.valueRub.signum() <= 0 }) return skip(incomplete)
        val header = "<b>Недельный отбор</b>" +
            (if (policy.status == PolicyStatus.DRAFT) "\nЧерновик политики." else "") +
            "\nПо крупнейшему брокерскому счёту или ИИС."
        val universe = policy.universe
        if (CurrencyCode.RUB !in universe.currencies)
            return skip("$header\nПолитика не предусматривает отбор в рублях.", ScreenState.NO_NEED)
        val band = policy.strategic.allocation.getValue(AssetClass.SHARES)
        val shares = state.holdings.filter { it.type == InstrumentType.SHARE }.sumOf { it.valueRub }
        val need = if (universe.shares != "MOEXBMI") null else shareNeed(shares, state.cashRub, state.totalRub, band.target.value, band.band.value,
            policy.strategic.allocation.getValue(AssetClass.CASH).target.value)
        val bondIdeas = BondIdeas(policy, state, main, now, bondScreen)
        val bondNeed = if (universe.bonds.isEmpty()) null else bondIdeas.need(schedules)
        val reason = when (need) {
            ShareNeed.UNDERWEIGHT -> "Доля акций ниже нижней границы."
            ShareNeed.EXCESS_CASH -> "Денег больше цели, доля акций ниже цели."
            null -> "Сейчас нет потребности в новых акциях."
        }
        val blocked = buildSet {
            for (account in syncs) for (position in account.snapshot.positions) {
                add(position.instrumentUid.value)
                account.instruments[position.instrumentUid]?.let { add(it.ticker.uppercase()); it.isin?.let(::add) }
            }
            for (entry in watch()) { add(entry.uid.value); add(entry.ticker.uppercase()); entry.isin?.let(::add) }
            addAll(universe.exclude.map { it.uppercase() })
        }
        val checked = research.current(now)
        val eligible: (ScreenCandidate) -> Boolean = {
            it.uid.value !in blocked && it.ticker !in blocked && it.isin !in blocked &&
                !checked.excluded(it.uid, it.isin) &&
                allowed(it, policy, state, overrides[it.ticker] ?: overrides[it.isin])
        }
        fun allowedBond(item: BondCandidate, cached: Boolean) =
            item.uid.value !in blocked && item.ticker !in blocked && item.isin !in blocked &&
                !checked.excluded(item.uid, item.isin) &&
                bondIdeas.allowed(item, overrides[item.ticker] ?: overrides[item.isin], cached)

        val fundIdeas = FundIdeas(policy, state, main.account.brokerType == BrokerAccountType.IIS)
        val allowedFund: (FundCandidate) -> Boolean = { item ->
            val listing = item.listing
            listing.uid.value !in blocked && listing.ticker !in blocked && listing.isin !in blocked &&
                !checked.excluded(listing.uid, listing.isin) &&
                fundIdeas.allowed(item, (overrides[listing.ticker] ?: overrides[listing.isin])?.tags)
        }
        val savedFunds = funds.find(week)
        val saved = history.find(week)
        val fixed = bonds.find(week)
        val budget = universe.maxNewCandidatesPerWeek
        val available = budget - saved?.candidates.orEmpty().size - fixed?.candidates.orEmpty().size - savedFunds?.candidates.orEmpty().size
        val shareItems = if (need == null) emptyList() else saved?.candidates.orEmpty()
            .filter(eligible).sortedWith(sharePreference).take(minOf(5, budget))
        val bondItems = if (bondNeed == null) emptyList() else fixed?.candidates.orEmpty()
            .filter { allowedBond(it, true) }.take(minOf(5, budget) - shareItems.size)
        val fundItems = if (fundIdeas.need == null) emptyList() else savedFunds?.candidates.orEmpty()
            .filter(allowedFund).take(minOf(5, budget) - shareItems.size - bondItems.size)
        val selected = targets(saved, fixed, savedFunds)
        val visible = targets(saved?.copy(candidates = shareItems), fixed?.copy(candidates = bondItems),
            savedFunds?.copy(candidates = fundItems))
        val rejected = selected.filter { it.uid.value !in blocked && it.isin !in blocked && it.ticker !in blocked &&
            checked.match(it)?.reason != null }
        val context = insights.current(now, visible.isNotEmpty(), shareItems.isNotEmpty())
        val shareIds = shareItems.map { it.uid }.toSet()
        val facts = context.facts(visible, shareIds)
        val decisions = CandidateDecisions(checked, context.news, policy.strategic.horizonYears,
            shareItems, bondItems, fundItems)
        if (ai != null) {
            val cases = visible.zip(facts).mapNotNull { (item, fact) ->
                decisions.forAdvisor(item, fact)?.let { item to it }
            }
            val note = if (policy.status == PolicyStatus.DRAFT) "Черновик политики.\n" else ""
            return note + ai.review(day, cases)
        }
        val prefix = buildString {
            append(header)
            if (visible.isNotEmpty() || rejected.isNotEmpty()) {
                append("\n\n<b>Разбор кандидатов</b>")
                for ((item, fact) in visible.zip(facts)) {
                    val decision = decisions.evaluate(item, fact)
                    append("\n${safeText(item.ticker)} · ${decision.description()}")
                }
                for (item in rejected.take(5)) {
                    val decision = CandidateDecision.Excluded(requireNotNull(checked.match(item)))
                    append("\n${safeText(item.ticker)} · ${decision.description()}")
                }
                append("\nПо правилам отбора. Ручной список не меняется.")
            }
            if (universe.shares == "MOEXBMI") {
                append("\n\n<b>Акции · MOEXBMI</b> · $reason")
                if (need != null && saved != null) append("\n" + render(saved, shareItems))
            }
            if (universe.bonds.isNotEmpty()) append("\n\n" + bondIdeas.render(bondNeed, fixed, bondItems))
            if (universe.funds) append("\n\n" + fundIdeas.render(savedFunds, fundItems))
            append(reviewSummary(checked, visible))
            val issuerIds = shareItems.associate { it.ticker to it.issuer } +
                bondItems.filterNot { it.government }.associate { it.ticker to it.issuer }
            append(context.summary(visible, shareIds, issuerIds, facts))
            if (visible.isNotEmpty())
                append("\n\nДля изучения. Перед сделкой нужна отдельная проверка /check.")
        }
        val wantShares = need != null && saved == null
        val wantBonds = bondNeed != null && fixed == null && bondIdeas.enabled
        val wantFunds = fundIdeas.need != null && savedFunds == null
        val pending = buildList {
            if (wantShares) add(ScreenCategory.SHARES.label)
            if (wantBonds) add(ScreenCategory.BONDS.label)
            if (wantFunds) add(ScreenCategory.FUNDS.label)
        }
        val wantScreen = pending.isNotEmpty()
        val noNeed = need == null && bondNeed == null && fundIdeas.need == null
        val canScreen = wantScreen && available > 0
        val wantReview = checked.missing(selected).isNotEmpty()
        val message = buildString {
            append(prefix)
            if (context.delayed) append("\nСводка неполная. Повтор возможен через час.")
            when {
                noNeed -> append("\n").append(WeeklyScreenStatus.NO_NEED.label)
                wantScreen && available <= 0 -> append("\n").append(WeeklyScreenStatus.BUDGET_USED.label)
                canScreen && now < retryAfter -> {
                    append("\n").append(lastScreen().detail)
                    append(". Повторите /ideas screen через час после сбоя.")
                }
                !wantScreen && visible.isEmpty() && selected.isNotEmpty() ->
                    append("\nСохранённые кандидаты сейчас не подходят по условиям отбора.")
                !wantScreen && visible.isEmpty() && (saved != null || fixed != null || savedFunds != null) ->
                    append("\nДо следующего недельного отбора эта подборка не изменится.")
            }
            if (wantReview && now < reviewRetryAfter) append("\nСверка неполная. Повтор возможен через час.")
        }
        val select = canScreen && now >= retryAfter
        val review = wantReview && now >= reviewRetryAfter
        if (!select && !(canScreen && now < retryAfter)) {
            val reason = when {
                wantScreen && available <= 0 -> ScreenState.BUDGET_USED
                noNeed -> ScreenState.NO_NEED
                saved != null || fixed != null || savedFunds != null -> ScreenState.ALREADY_SAVED
                else -> ScreenState.INPUT_INCOMPLETE
            }
            skip(message, reason)
        }
        if (!select && !review && !context.due) return message
        if (!MarketCalendar.isTradingDay(day)) {
            val next = MarketCalendar.nextTradingDay(day)
            val closed = "$message\nСегодня нет торгов. Запустите /ideas screen в ближайший торговый день ${RuFormat.date(next)}."
            return if (select) skip(closed, ScreenState.MARKET_CLOSED,
                next.atStartOfDay(ru.enzolu.invest.domain.time.MOSCOW).toInstant()) else closed
        }
        if (!start && !running.get()) return if (select)
            "$message\nЗа неделю ещё нет отбора (${pending.joinToString()}). Запустите /ideas screen."
            else "$message\nЗапустить сверку можно через /ideas screen."
        fun selectWeekly() {
            // Count saved slots, including candidates no longer visible after policy changes.
            val prior = history.find(week)
            val previousBonds = bonds.find(week)
            val previousFunds = funds.find(week)
            val session = WeeklySelection(selection.get(), budget - prior?.candidates.orEmpty().size -
                previousBonds?.candidates.orEmpty().size - previousFunds?.candidates.orEmpty().size)
            val pendingBonds = wantBonds && previousBonds == null
            val pendingFunds = wantFunds && previousFunds == null
            if (session.remaining > 0 && need != null && prior == null) {
                val buckets = 1 + listOf(pendingBonds, pendingFunds).count { it }
                val slots = 1 + (session.remaining - 1) / buckets
                session.attempt(ScreenCategory.SHARES, slots, {
                    screen.select(week, previous, need, policy.limits.liquidity.sharesMinAvgDailyValueRub, slots, eligible)
                }) { result ->
                    if (!history.save(result)) return@attempt null
                    persistShareCandidates(result.candidates, result.need.name, now)
                    result.candidates.size
                }
            }
            if (session.remaining > 0 && pendingBonds) {
                val slots = if (pendingFunds) session.remaining - session.remaining / 2 else session.remaining
                session.attempt(ScreenCategory.BONDS, slots, {
                    bondScreen.select(week, previous, bondNeed, universe.bonds, policy.strategic.horizonYears,
                        policy.limits.liquidity.bondsMinAvgDailyValueRub, slots) { allowedBond(it, false) }
                }) { result ->
                    if (!bonds.save(result)) return@attempt null
                    persistBondCandidates(result.candidates, result.need.name, now)
                    result.candidates.size
                }
            }
            if (session.remaining > 0 && pendingFunds) {
                val slots = session.remaining
                session.attempt(ScreenCategory.FUNDS, slots, {
                    fundScreen.select(week, previous, fundIdeas.need,
                        policy.limits.liquidity.sharesMinAvgDailyValueRub, slots, allowedFund)
                }) { result ->
                    if (!funds.save(result)) return@attempt null
                    persistFundCandidates(result.candidates, result.need.name, now)
                    result.candidates.size
                }
            }
            val outcome = session.finish(clock.instant())
            retryAfter = outcome.nextEligibleAt ?: Instant.MIN
            selection.set(outcome)
        }
        if (start && running.compareAndSet(false, true)) {
            if (select) selection.set(ScreenOutcome(week, ScreenState.RUNNING, now))
            val task = Runnable {
                try {
                    if (select) {
                        try {
                            selectWeekly()
                        } catch (e: InterruptedException) {
                            throw e
                        } catch (_: Exception) {
                            failedSelection(now, ScreenCategory.STORAGE)
                        }
                    }
                    val sharesNow = history.find(week)
                    val items = targets(sharesNow, bonds.find(week), funds.find(week))
                    var researchComplete = items.isEmpty()
                    if (!Thread.currentThread().isInterrupted && clock.instant() >= reviewRetryAfter) {
                        researchComplete = research.refresh(day, items, universe.candidateCooldownDays)
                        if (!researchComplete)
                            reviewRetryAfter = clock.instant().plusSeconds(3600)
                    }
                    if (!Thread.currentThread().isInterrupted && items.isNotEmpty())
                        insights.refresh(day, !sharesNow?.candidates.isNullOrEmpty())
                    if (researchComplete && !Thread.currentThread().isInterrupted)
                        applyResearchState(clock.instant(), items, sharesNow?.candidates.orEmpty(),
                            bonds.find(week)?.candidates.orEmpty(), funds.find(week)?.candidates.orEmpty(),
                            policy.strategic.horizonYears)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (_: Exception) {
                    reviewRetryAfter = clock.instant().plusSeconds(3600)
                } finally {
                    if (select && selection.get().state == ScreenState.RUNNING)
                        failedSelection(now, ScreenCategory.WORKER)
                    running.set(false)
                }
            }
            try {
                worker.execute(task)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                if (select) failedSelection(now, ScreenCategory.WORKER)
                running.set(false)
                return "$message\nНе удалось запустить проверку."
            }
        }
        val action = when {
            select -> "Отбор запущен"
            review -> "Сверка запущена"
            else -> "Исследование запущено"
        }
        return "$message\n$action. Результат появится в /ideas."
    }

    private fun persistShareCandidates(items: List<ScreenCandidate>, need: String, at: Instant) {
        val store = candidateStore ?: return
        items.forEach { item ->
            store.saveCandidate(WatchCandidate(item.uid, item.ticker, "TQBR", item.isin,
                bucket = "shares", need = need, score = item.shareScore,
                scoreBreakdown = "{\"reasons\":${item.shareScore},\"pe\":${item.pe.toPlainString()}}",
                reason = "weekly-screen", lastScreenedAt = at))
        }
    }

    private fun persistBondCandidates(items: List<BondCandidate>, need: String, at: Instant) {
        val store = candidateStore ?: return
        items.forEach { item ->
            store.saveCandidate(WatchCandidate(item.uid, item.ticker, item.board, item.isin,
                bucket = if (item.government) "bonds.government" else "bonds.corporate", need = need,
                score = item.score,
                scoreBreakdown = "{\"spread\":${item.spread.toPlainString()},\"durationFits\":${item.fitsHorizon}}",
                reason = "weekly-screen", lastScreenedAt = at))
        }
    }

    private fun persistFundCandidates(items: List<FundCandidate>, need: String, at: Instant) {
        val store = candidateStore ?: return
        items.forEach { item ->
            val listing = item.listing
            store.saveCandidate(WatchCandidate(listing.uid, listing.ticker, "TQBR", listing.isin,
                bucket = "funds", need = need, score = item.score,
                scoreBreakdown = "{\"liquid\":${item.liquid},\"lowerFee\":${item.lowerFee}}",
                reason = "weekly-screen", lastScreenedAt = at))
        }
    }

    private fun applyResearchState(
        at: Instant,
        items: List<ReviewTarget>,
        shares: List<ScreenCandidate>,
        bonds: List<BondCandidate>,
        funds: List<FundCandidate>,
        horizonYears: Int,
    ) {
        val store = candidateStore ?: return
        if (items.isEmpty()) return
        val context = insights.current(at, candidates = true, shares = shares.isNotEmpty())
        val facts = context.facts(items, shares.map { it.uid }.toSet())
        val decisions = CandidateDecisions(research.current(at), context.news, horizonYears, shares, bonds, funds)
        items.zip(facts).forEach { (item, fact) ->
            when (val decision = decisions.evaluate(item, fact)) {
                is CandidateDecision.Watch -> store.updateCandidate(item.uid, WatchStatus.WATCHED,
                    "research-${decision.name.lowercase()}", at)
                is CandidateDecision.Excluded -> store.updateCandidate(item.uid, WatchStatus.REJECTED,
                    decision.review.reason?.name ?: "excluded", at, decision.review.cooldownUntil)
                is CandidateDecision.Defer -> store.updateCandidate(item.uid, WatchStatus.CANDIDATE,
                    "defer-${decision.name.lowercase()}", at)
            }
        }
    }

    private fun reviewSummary(state: ReviewState, visible: List<ReviewTarget>) = buildString {
        if (visible.isEmpty()) return@buildString
        append("\n\n<b>Сверка с Мосбиржей</b> · ${RuFormat.date(state.day)}")
        append("\nЦена за ${RuFormat.date(state.previous)} · лот · уровень листинга")
        for (item in visible) {
            append("\n${safeText(item.ticker)} · ")
            val row = state.match(item)
            if (row == null) {
                append("нет данных")
                continue
            }
            val quote = row.quote
            val unit = if (item.board == "TQBR") " ₽" else "% номинала"
            val scale = quote.price.stripTrailingZeros().scale().coerceIn(0, 9)
            append("${RuFormat.number(quote.price, scale)}$unit · лот ${quote.lot} · уровень ${quote.level}")
        }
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
            append("\n\n<b>${safeText(row.ticker)}</b> · ${row.shareScore} из 5 баллов")
            append("\nP/E ${RuFormat.number(row.pe, 2)} · медиана сектора ${RuFormat.number(row.median, 2)}")
            append("\nСредний оборот за 20 сессий · ${RuFormat.number(row.turnover, 0)} ₽")
            if ("ROE" in row.reasons) append("\nROE не ниже медианы сектора")
            if ("YIELD" in row.reasons) append("\nДивдоходность выше медианы сектора")
            if ("DEBT" in row.reasons) append("\nЧистый долг / EBITDA выше 0 и до 2 включительно")
            if ("LIQUID" in row.reasons) append("\nОборот минимум вдвое выше порога")
            row.drawdown?.let {
                val label = if ("DRAWDOWN" in row.reasons) "Риск · просадка от максимума" else "От максимума"
                append("\n$label за 250 сессий · ${RuFormat.change(Ratio(it))}")
            }
        }
    }
}
