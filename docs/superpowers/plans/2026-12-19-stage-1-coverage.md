# Stage 1 coverage and remaining work

Use this map before choosing work from the [design](../specs/2026-10-29-invest-bot-digest-design.md).
Reviewed against Kotlin sources, SQL migrations through 049 and executable tests. Entries name searchable classes and test suites.
Coverage describes code paths. Provider access, live data availability and enabled flags vary.
Keep the [handoff](../../../HANDOFF.md) for runtime evidence and known data gaps.

## Event research (§8.3)

| Trigger | Existing behavior and evidence | Gap |
|---|---|---|
| PRICE_MOVE | PriceMoves, PortfolioAnalysisTest, ResearchCommandTest. Consecutive closes, strict daily thresholds, split checks and same-day titles. | Stored holdings only. Thresholds are fixed. |
| REPORT_DUE | ResearchEvents, EventHistoryTest, ResearchCommandTest. Previous through third next trading day when enabled. Direct listing checks for X5 and PHOR. | Other issuers lack direct listing verification. |
| DIVIDEND_CHANGE | EventHistory, ResearchCommandTest. New, changed and cancelled records. Amount checks for X5, PHOR and LKOH. | Limited issuer coverage. Cancellation cannot be inferred from a missing row. |
| FUNDAMENTALS_CHANGE | FundamentalsMonitorTest covers weekly broker samples, 20% changes, ranking and matching by changed metric. FinancialMonitorTest covers separate issuer observations for PHOR, YDEX, PLZL, GMKN, HYDR and MGNT. | Issuer changes still have separate summaries. Broker sample dates cannot establish publication dates. |
| BOND_EVENT | ResearchEvents, ResearchCommandTest. Fresh schedules, offers, positive amortizations and maturities through day 14. | Need explicit reset and call evidence. Coupon dates alone are insufficient. |
| RATING_CHANGE | RatingEventsTest covers held and watched issues, compatible grades and withdrawals. | Registry evidence is informational. Agency confirmation has separate rules. |
| MACRO_MOVE | MarketEventsTest covers key rate, USD/RUB, RGBI and IMOEX with dated pairs. | Brent requires a reliable futures series and roll rule. |
| MACRO_SCAN | HeadlinePlan, ResearchCommandTest, MarketEventsTest. Two public feeds, including quiet private digests with research enabled. MacroNewsTest, ResearchPagesTest and KeyRateSearchTest cover direct Interfax verification and optional fixed discovery via /news web search. DailyDigestIntegrationTest covers one additional Interfax article after stored checks. Matching CBR decision action and rate are compared locally for same-day publications only. MacroNewsTest also covers exact IMOEX closes and rounded daily changes from SNDX pairs, including /news web index and digest reuse. InterfaxFxCheck covers explicit single-unit FX fixings in /news web fx, general news and private digests. MacroNewsTest covers matching CBR dates, conflicts, year rollover and digest reuse. | Other claims remain single-source. No automatic provider search. |
| MACRO_CALENDAR | MarketCalendar covers trading dates. KeyRateCalendarTest, ResearchPagesTest, CommandRouterTest, MacroNewsTest and DailyDigestIntegrationTest cover the next CBR meeting, Moscow release time, pending decisions and digest reuse. WeeklyCalendarTest and ResearchPagesTest cover configurable weekly slots, dated Rosstat CPI posts across month and year boundaries, explicit Minfin cancellations and OfzResults for fixed and floating placements, additional placements and failed indexed auctions. OfzAnnouncements, MoexIssClientTest and WeeklyCalendarTest cover one or two MOEX issues with verified PACT tables, per-issue bid windows and Minfin cancellation precedence. WeeklySlot and JdbcMacroCalendarTest cover one-off changes and archived public facts in /news macro history. | Only the latest 50 headlines. Automatic holiday notices and routing as ranked events remain open. |
| POLICY_BREACH, DRAWDOWN | PolicyCheckTest, TwrTest and PortfolioAnalysisTest cover calculations. `AccountAnalysis.policyResearchSignals` maps local deviations and drawdown alerts to bounded signals. `ResearchCommand` adds them only to the local digest ranking. `ResearchRankingTest` and `PortfolioAnalysisTest` cover ordering, mapping and digest integration. | Signals remain research context only. They do not create recommendations, consume weekly candidate slots or enter provider input. |
| CANDIDATE | CandidateResearch, CandidateInsights, ShareIdeasTest and ShareScreensTest. Separate screens, reviews, public excerpts and cooldowns. Shared digest ranking combines locally stored candidate rows with holding events, filters holdings, watches, excluded reviews and duplicate UIDs, and keeps ranking output separate from weekly selection. Migrations 049-050 and CandidateLifecycle persist one duplicate-safe weekly transition plus a canonical local fingerprint per visible candidate after official rendering. Fingerprints cover ticker, ISIN, screening reasons and category-specific evidence. | No promotion to recommendations. Excluded and held rows remain outside lifecycle because ranking filters them before persistence. |
| ROTATION | ResearchCommandTest, PortfolioAnalysisTest, DailyDigestIntegrationTest and JdbcDigestRunStoreTest cover per-UID headline checks, ten MOEX sessions, display limits and final official delivery. | Local headline scan only. No deep dive or history before migration 037. |
| REC_NEAR_TRIGGER, REC_TRIGGERED, REC_INVALIDATED, REC_EXPIRING, THESIS_REVIEW_DUE | BondWatchTest and JdbcDigestRunStoreTest cover official observations and review dates. RecommendationTrackingTest covers currency-per-piece ranges and execution replay. | DigestTrades tracks TQBR levels, near alerts, fills, expiry and reviews. DividendSignals covers exact-UID dividend revisions. Shared ranking covers holding events and saved candidates, while recommendation promotion remains separate. |

ResearchEvent.score and HeadlinePlan rank events. Shared research ranking places events before
locally saved candidate rows with deterministic score/date/identity tie-breakers. It does not
run selection, candidate research, provider calls or mutate screens. EventQueryPlan schedules primary checks
and matching articles in priority order. Only the two leaders may request both. See
EventQueryPlanTest and MarketEventsTest for duplicate, failure and tight page budgets.
ResearchBudgetTest covers 10 queries, 30 pages, 10 extractions and 2 candidate queries.
Private digest research allows zero extractions. CandidateInsights has a separate budget.
KeyRateSearchTest covers fixed public queries and constrained key-rate extraction. ClaimVerifierTest
and EvidenceCollectorTest cover local evidence. Migration 021 and IssueRatingRepositoryTest
already enforce ten weekly agency confirmations through IssueRatingSync. ShareIdeas limits
new candidates separately. FundScreener checks up to 15 public listing descriptions before
applying private filters. It does not reserve agency slots. Remaining work includes general
web queries beyond the fixed sources, shared limits for additional profile research and wider extraction with
verified publishers, dates and units. Keep local matching first and preserve provider boundaries
in [secrets.md](../../../.claude/rules/secrets.md).

## Rest of the design

| Sections | Existing behavior and evidence | Remaining work or boundary |
|---|---|---|
| 0–5, 20–21 | Read-only BrokerPort, ten modules in settings.gradle.kts, InvestApplicationTest. | Assistant reads snapshots without broker calls. Trading, sandbox and evaluation reports belong to later stages. |
| 6, 8.1–8.2 | StoredFactSheetTest, FreshnessTest, PortfolioSyncTest, MarketDataSyncTest, ClaimVerifierTest. Collection and stored digest reads are separate. | Claims and triggers lack a full structured run archive. Migration 045 adds delivery-scoped price confirmation. |
| 7.1–7.2 | MarketOverviewTest, InstrumentStatsTest, CorporateCalendarTest. Indices, rates, G-curve, equity statistics, calendar and weekly financials. | Breadth, exchange CNY, commodity futures, consensus and broader macro evidence. |
| 7.3–7.5 | BondMathTest, ProfileBuilderTest, IssueRatingIntegrationTest, PortfolioReportTest, IncomeReportTest. Bond metrics, exposure, policy, returns and cash reports. | Partial rating and fund coverage. Historical identity and price gaps remain explicit in income reports. |
| 8.4–8.7, 9 | DecisionSet holds evidence statements, WatchEntry and scoped TradeIdea proposals. DecisionValidatorTest, DailyDigestRendererTest, OmniRouteDecisionAdapterTest cover constrained commentary and fallback. DigestTrades binds validated held-instrument decisions to official archive rows, joint sizing, review lifecycle, operation replay, triggers, expiry and `/why` evidence. Positive current-week T-Invest P/E and dividend yield are projected as scoped share valuation evidence. DailyDigestIntegrationTest covers the complete synthetic official path through SENT, PostgreSQL persistence, Telegram routing and duplicate suppression. | Missing, stale or non-positive share fundamentals remain blocked. Broader valuation sources remain future work. Bond BUY keeps separate `BOND_YIELD` evidence. |
| 8.8 | ShareScreenerTest, BondScreenerTest, FundScreenerTest, ShareIdeasTest and ShareScreensTest. Weekly cap shared across screens. Optional explicit /ideas ai. Shared ranking exposes saved candidates in official research output without changing selection or recommendation state. CandidateLifecycle (migrations 049-050) records NEW, UNCHANGED and CHANGED transitions after official rendering, with duplicate-safe storage and canonical category-specific fingerprints. | No promotion to recommendations. Lifecycle remains local state only. |
| 10 | IdeaTheses validates transient ideas. JdbcRecommendationHistory replays official versions, NOW and TQBR ranges, benchmark snapshots, confirmation, price invalidation, fills and expiry. Linked review history now exposes prior terms and review reasons to digest and `/why`. | DividendSignalsTest and JdbcDigestRunStoreTest cover dividend entry and invalidation, linked reviews, repeated buys and delivery. Broader verified evidence remains open. |
| 11 | PolicyParserTest, PolicyCheckTest, ProFormaTest, CommissionCalculatorTest and CheckServiceTest. Policy and manual what-if checks exist. | DigestTrades invokes TradePlan per account. No model overrides or averaging without evidence. |
| 12, 14 | One-attempt adapters, prompt versions, manual and research caps. CallMeterTest, LlmLedgerTest, OmniRouteDecisionAdapterTest and CostReportTest cover daily limits, transport usage, exact route estimates and private /cost. | Assistant routes share the daily limit with separate /cost groups and local 80% warning. Provider management budget alerts and safe replay remain open. Ordinary previews can reuse matching research in memory. Persisted replay remains open. Recovery reuses saved parts. |
| 13 | CommandRouterTest, TelegramPollerTest and CheckDialogTest. Owner commands, guided checks, selected Russian questions, watches, news and position lookup. | AssistantTest, DialogueMemoryTest and DailyDigestIntegrationTest cover 11 read paths, 12 calls, ten normalized exchanges, /deep and local fallback. OmniRouteDecisionAdapterTest checks enum-only requests. Intent matching remains limited to supported Russian topics. No arbitrary web queries, raw chat memory or tool arguments at the provider. Private /why reads official watch and trade evidence. /digest fresh repeats research. |
| 15–17 | Liquibase, JdbcDigestRunStoreTest, DailyDigestIntegrationTest, DailyDigestRecoveryIntegrationTest and StrictTelegramDeliveryTest. Admission, locking, delivery, recovery, opt-in private test previews and a bounded TLS reconnect before POST. | Add stores for missing features. Preserve ambiguous delivery protection and deterministic fallback. |
| 18–19, 22–23 | BootJarSmokeTest, adapter suites, disposable PostgreSQL, Compose health checks, README, policy and scoped rules. | Verify new integrations separately. Synthetic provider checks cannot establish routing costs or live model quality. |

## Development order

1. Keep daily accounting in place for new routes. Provider budget alerts depend on confirmed management access and response semantics.
2. Fill event gaps with dated sources. Extend EventQueryPlan only for sources with verified evidence and privacy boundaries. Reuse migration 021 for additional profile research. Preserve public screening independence from private holdings.
3. Persist official theses and recommendations. Validate combined decisions before activation. Connect lifecycle triggers and candidate follow-up.
4. Expose read-only tools, evidence lookup and dialogue under the same budgets. Verify preview isolation and recovery with synthetic runs.
