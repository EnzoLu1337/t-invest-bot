# Review, Income and Data Quality Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the owner trustworthy review outcomes, period results, source freshness and explanations for the selected official issue.

**Architecture:** Keep normalization and evidence checks in the digest module, signed period calculations in analytics and owner-only transport in app and telegram. Extend existing review archive JSON compatibly. Reuse the collection, research and weekly selection jobs.

**Tech Stack:** Kotlin, Gradle, JUnit Jupiter, Kotest assertions, Spring Boot, PostgreSQL, Testcontainers, Telegram, plain JavaScript, Node test runner and the isolated Playwright ratings service.

**Spec:** [Stage 1 design](../specs/2026-10-29-invest-bot-digest-design.md) §§6–7, [target review acceptance criteria](2026-12-22-target-review-flow.md#acceptance-criteria), [current roadmap](2026-12-21-current-roadmap.md) and [December 25 diagnosis](../../../HANDOFF.md#scheduled-digest-follow-up-and-owner-review-diagnosis).

## Global Constraints

- Production broker access remains read-only. No task adds an order-placement or order-cancellation path.
- External providers receive only bounded structured facts, candidate evidence, and fixed research metadata. Raw broker payloads, Telegram text, URLs, account identifiers, and unverified news text stay local.
- The current `config/policy.yaml` remains explicit about `DRAFT` versus approved policy. Recommendations under `DRAFT` must display that limitation.
- Keep one transport attempt per admitted request, the 64 KiB input cap, Moscow-day ledger, explicit owner retry, independent OFFICIAL slot and immutable sent issues. No automatic AI retries.
- Use only synthetic fixtures, local fake services and disposable PostgreSQL. Never print or change `.env`, replay owner payloads or query the running stack in tests. No portfolio data in docs, logs or diagnostic reports.
- Read `AGENTS.md`, `CLAUDE.md` and applicable `.claude/rules/`. Keep English technical docs and Russian bot, UI and README copy. No unrelated edits.
- Start each behavioral step with a failing test. Review each task independently. Keep changes local pending explicit commit, push or release authorization. The owner handles server deployment.

---

## Order and evidence

1. **P0, tasks 1–3.** Isolate candidate identities, diagnose validation failures and make review/status agree. Task 1 gates any recovery that might start sending candidate facts.
2. **P1, tasks 4–5.** Reconcile income independently of the model. Task 5 depends on 4.
3. **P1, tasks 6–9.** Trace the weekly job and data sources independently. Reuse the diagnostics from 2–3. Task 6 depends on 1. Test the final combined path after 7–9.
4. **P2, task 10.** Give the evaluation panel an issue-specific explanation picker. This can ship independently.

The December 25 scheduled issue succeeded. The December 23 review lacked evidence before a model call. The December 25 review had PARTIAL coverage, received a decoded answer and failed local validation. Its exact failing rule cannot be reconstructed from the archive. Do not assign a historical rule retroactively. A blank weekly table, missing close, unconfirmed FX or failed rating lookup does not by itself identify a failing upstream service.

## File map and execution convention

Paths below expand relative to the repository. `M(module)` means `<module>/src/main/kotlin/ru/enzolu/invest/`. `T(module)` uses `src/test` instead. For example `M(digest)digest/facts/DigestInput.kt` is `digest/src/main/kotlin/ru/enzolu/invest/digest/facts/DigestInput.kt`. `WEB` is `app/src/main/resources/static/web`. Tests named without a path are the adjacent test packages under `T(module)`. Application tests live directly in `T(app)`.

For each task run its command after the failing test, implement the smallest change and rerun the same command. Snippets use existing test fixtures and name the new contracts. Keep source-specific fixes conditional on a reproducible failure. If evidence is insufficient, expose the precise unavailable state and record the missing evidence separately from completed work.

### Task 1 — Isolate candidate identities and honor review scope

**Files:** `M(digest)digest/facts/{StoredFactSheet,DigestInput}.kt`, `digest/render/ShareIdeas.kt`, `digest/review/{PortfolioReviewService,ReviewCandidateBuilder}.kt`, `digest/decision/{CandidateBuyAdmission,DigestTrades}.kt`, `M(app)config/{DailyDigestConfig,ReviewAccountMapping,WebReviewController}.kt`, `M(llm)llm/DecisionJson.kt`. Test with `ShareIdeasTest`, `DecisionValidatorTest`, `PortfolioReviewServiceTest`, `OmniRouteDecisionAdapterTest` and `WebReviewControllerTest`.

**Contract.** Build a single local lookup from persisted account ID to the sheet alias. Consume that lookup in both candidate builders. Keep local UID and account identity on the application side. Expose bounded per-run instrument refs, public codes and allowlisted attributes only.

- [x] Add these assertions to the two-account test in `ShareIdeasTest` using its synthetic accounts. Supply the sheet alias map to the builder once the new overload exists. Add a DFA row between two real trading accounts and expect A1 and A3. Make the synthetic UID differ from the ticker.

```kotlin
reviews.map { it.accountRef }.toSet() shouldBe setOf("A1", "A2")
reviews.all { row -> row.evidence.all {
    it.accountRef == row.accountRef && it.instrumentRef == row.instrumentRef
} } shouldBe true
reviews.none { it.instrumentRef == "ABC" } shouldBe true
```

- [x] Run the task command. Expect broker identifiers or raw instrument UIDs in the current projection. In the adapter test inspect the entire synthetic encoded JSON for both sentinels, nested facts, evidence, instrument-code keys and attributes. A malformed projection must fail before transport.
- [x] Derive aliases from the active real accounts already sorted by `StoredFactSheet.build`, including DFA in numbering. Carry the map only in `DigestInput`. Never reconstruct it from a filtered list or from display names.

```kotlin
val accountRefsById = storedAccounts.mapIndexed { index, row ->
    requireNotNull(row.account.id) to "A${index + 1}"
}.toMap()
require(accountRefsById.size == storedAccounts.size)
```

- [x] Replace broker identifiers in share, bond and fund bindings, facts and nested evidence together. Assign screened instruments deterministic local ordinals distinct from held refs. Reuse an admitted ref for the same identity and account, keep the strongest eligible evidence and reject ambiguous bindings. Exclude unknown accounts. Check that empty, draft and partial screens cannot authorize BUY.
- [x] Clear both admitted and screen-only lists when candidates are off. Scope the outgoing list to eligible rows in the selected accounts and current policy. Never let a screen-only row downgrade an admitted candidate or make it tradable. Protect both digest and review encoders. For the local read-only check use a run-bound mapping. If the mapping is unavailable after restart or membership changed, require a fresh review. Never resolve an archived alias against a reordered list.
- [x] Rerun and verify no broker ID, raw UID, URL or unbounded source text in the encoded requests. Prove disabling candidates removes them from facts, codes, evidence and the wire request.

```bash
./gradlew :app:test --tests '*ShareIdeasTest' --tests '*WebReviewControllerTest' :digest:test --tests '*DecisionValidatorTest' --tests '*PortfolioReviewServiceTest' --tests '*CandidateBuyAdmissionTest' :llm:test --tests '*OmniRouteDecisionAdapterTest'
```

### Task 2 — Explain the first failed validation rule and reproduce it safely

**Files:** `M(domain)domain/review/PortfolioReview.kt`, `M(digest)digest/decision/DecisionValidator.kt`, `digest/review/PortfolioReviewService.kt`, `M(storage)storage/json/DigestArchiveJson.kt`. Tests in `DecisionValidatorTest`, `PortfolioReviewServiceTest`, `DigestArchiveJsonTest` and `JdbcDigestRunStoreTest`. Inspect `llm/src/main/resources/digest/digest-decisions-v8.txt` and its schema when a contract mismatch is reproduced.

**Contract.** Keep `validate(request, candidate): DecisionSet?` for existing callers. Add `validateDetailed(request: DecisionRequest, candidate: DecisionSet): ValidationResult` with exactly one outcome. Carry an optional, bounded failure in the report and archive, preserving `blockedReason = "VALIDATION_FAILED"` for retry.

- [x] Add the following to `DecisionValidatorTest`. In the existing empty-headline service test assert `result.validationFailure?.code shouldBe "HEADLINE_COUNT"` and zero recommendations.

```kotlin
@Test fun `unknown evidence has a safe section and ordinal`() {
    val bad = candidate(headline = listOf(EvidenceStatement("Оценка [F999]", listOf("F999"))))
    val result = DecisionValidator.validateDetailed(request(), bad)
    result.failure shouldBe ValidationFailure("UNKNOWN_FACT", "headline", 1)
    result.value shouldBe null
    DecisionValidator.validate(request(), bad) shouldBe null
}
```

- [x] Run the task command for the red result. Exercise invalid counts, unknown facts, references missing from evidence, unsupported numbers, duplicate text, wrong instrument, cross-account assertions, unadmitted action and invalid replacement. Pair each rejection with a valid neighbor.
- [x] Define the failure type in domain. Emit only application-owned codes, fixed field names and one-based ordinals at the failing check. Avoid a second validation pass or mutable shared last-error state.

```kotlin
data class ValidationFailure(val code: String, val section: String, val ordinal: Int?)
data class ValidationResult(val value: DecisionSet?, val failure: ValidationFailure?) {
    init { require((value == null) != (failure == null)) }
}
```

- [x] Map the failure through `PortfolioReviewReport`, `ReviewArchiveState`, both conversion directions and JSON read/write. Missing optional fields decode as null. Keep model prose, payloads, external exception strings and evidence values out of the new field. Preserve owner-only, single-use diagnostics. No schema migration for additive archive JSON.
- [x] Reproduce any observed prompt/schema mismatch with synthetic data before repairing that specific instruction or projection. Verify decoded invalid responses remain blocked, a valid response succeeds, manual retry consumes one metered call and cached input expiry causes zero calls. Never weaken evidence validation to obtain success.
- [x] Rerun and reopen old and new archives through a fresh service instance. Expect stable reasons after restart and no effects on the official slot.

```bash
./gradlew :digest:test --tests '*DecisionValidatorTest' --tests '*PortfolioReviewServiceTest' :storage:test --tests '*DigestArchiveJsonTest' --tests '*JdbcDigestRunStoreTest'
```

### Task 3 — Show one current explanation across review and status

**Files:** `M(digest)digest/review/{ReviewResearch,PortfolioReviewService}.kt`, `M(app)config/{OperationalStatus,WebReviewController,WebAppConfig}.kt`, `M(telegram)telegram/ReviewCommand.kt`, `WEB/app.js`. Tests in `ReviewResearchTest`, `OperationalStatusTest`, `WebReviewControllerTest`, `ReviewCommandTest`, `WebAppStaticShellTest` and new `app/src/test/js/review-status.test.cjs`.

**Contract.** Separate research coverage, review outcome, attempt and timestamp. Use a shared Russian reason formatter for Telegram and the web response. Keep machine-readable status and retry codes stable.

- [x] Extend the existing text-only research fixture with a withheld fact and a candidate-only case. Reproduce the stale status with a stubbed fetch returning an older UNAVAILABLE response after a newer PARTIAL result. Test POST and retry separately. A failed status GET must preserve the review result.
- [x] Add a Node test for response ordering. Put the pure comparison in a small `WEB/review-state.js` shared by the shell and Node, loaded before `app.js` in `WEB/index.html`. Use a monotonically increasing request generation and compare parsed instants.

```js
const assert = require("node:assert/strict");
const test = require("node:test");
const { acceptsStatus } = require("../../main/resources/static/web/review-state.js");
test("a previous review cannot replace the current one", () => {
  assert.equal(acceptsStatus(4, 5, 200, 200), false);
  assert.equal(acceptsStatus(5, 5, 100, 200), false);
  assert.equal(acceptsStatus(5, 5, 200, 200), true);
});
```

- [x] Run the tests. Confirm the current screen never reloads status after a review. Route initial load, explicit refresh, start and retry through the same response guard. Use the existing authenticated `load` helper.

```js
function acceptsStatus(generation, latest, observedAt, reviewAt) {
  return generation === latest && (!reviewAt || (Number.isFinite(observedAt) && observedAt >= reviewAt));
}
```

- [x] Immediately render the returned report, then request only `/api/web/status`. Show «Ревью остановлено», time in MSK, «Решений нет», an actionable Russian reason and separate data gaps. Distinguish disabled checks, unavailable research, failed transport and rejected answer. If refresh fails label the status stale. Keep the retry button limited to eligible manual retries.
- [x] Base required market coverage on verified market evidence independently of candidate metrics. Preserve existing text-only coverage semantics but never count prose as a verified observation. A candidate alone cannot mask unavailable required research. When market checks are explicitly disabled, do not report a research outage.
- [x] Rerun. Assert a blocked preflight makes zero model calls. Partial usable evidence plus an invalid reply shows both partial coverage and the validation reason. A subsequent success clears prior warnings for this component only.

```bash
node --test app/src/test/js/review-status.test.cjs
./gradlew :digest:test --tests '*ReviewResearchTest' --tests '*PortfolioReviewServiceTest' :app:test --tests '*OperationalStatusTest' --tests '*WebReviewControllerTest' --tests '*WebAppStaticShellTest' :telegram:test --tests '*ReviewCommandTest'
```

### Task 4 — Reconcile variation margin and distinguish option expiry

**Files:** `M(analytics)analytics/portfolio/{FinancialHistory,InstrumentMovements,SecurityHistory}.kt`, new `M(analytics)analytics/portfolio/PeriodMovements.kt`, `T(analytics)analytics/portfolio/FinancialHistoryTest.kt`. Inspect `M(broker-tinvest)broker/tinvest/OperationMapping.kt` and the pinned contract for expiry and delivery semantics. Keep historical raw types readable.

**Contract.** Add `FinancialPeriod.variationMargin: Map<CurrencyCode, Money>` and `FinancialPeriod.unresolved: List<MovementGap>` with empty defaults. Define `MovementGap(category: String, from: LocalDate, through: LocalDate, currency: CurrencyCode, count: Int)` in `PeriodMovements.kt`. Raw rows stay local. Keep `IncomeCash.net` as payouts after expenses.

- [x] In `FinancialHistoryTest` add signed, comparison-period and ambiguous expiry cases.

```kotlin
@Test fun `variation margin is separate from fees and option expiry`() {
    val flows = listOf(
        op(OTHER, 17, 1, id = null, raw = "ACCRUING_VARMARGIN"),
        op(OTHER, -6, 2, id = null, raw = "WRITING_OFF_VARMARGIN"),
        op(OTHER, -2, 3, id = null, raw = "MARGIN_FEE"),
    )
    val period = report(flows)
    period.variationMargin[rub] shouldBe m(11)
    period.cash.getValue(rub).net shouldBe m(-2)
    period.total(rub) shouldBe m(9)
    val expiry = op(OTHER, -4, 4, raw = "OPTION_EXPIRATION")
    val incomplete = report(flows + expiry)
    incomplete.total(rub) shouldBe null
    incomplete.unresolved.single().category shouldBe "OPTION_EXPIRATION"
}
```

- [x] Run the task command. Expect the old MOVEMENT gate on standalone signed margin. Add cancelled/reversed payments, other currencies, same timestamp, cutoff boundaries, a UID-less trade, unknown OTHER, a principal repayment and dividend transfers. Check the actual signed broker amount, never infer its sign from the label.
- [x] Classify executed movements once. Apply identical rules to unknown detection, quantity replay, cash reconstruction and the account total. Keep margin separate from commissions, payouts, transfers and per-security rankings. Add margin-only currencies to the slice and include the signed sum exactly once **after** existing completeness checks.

```kotlin
internal fun Operation.isVariationMargin() = type == OperationType.OTHER &&
    rawType in setOf("OPERATION_TYPE_ACCRUING_VARMARGIN", "OPERATION_TYPE_WRITING_OFF_VARMARGIN")

val marginByCurrency = flows.filter { it.isVariationMargin() }
    .groupBy { it.amount.currency }
    .mapValues { (currency, rows) -> rows.map { it.amount }.sum(currency) }
```

- [x] Trace expiry against available operation fields and synthetic examples of opening premium, settlement, delivery, partial closure and duplicate postings. Accept only demonstrably complete matched histories with verified quantities, currency, basis and no duplicate delivery or margin leg. If the stored contract cannot establish that match, keep a specific expiry gap. Never sum expiry cash as standalone profit. Verify later periods with corroborated flat balances are unaffected.
- [x] Rerun. Expect complete signed margin examples to reconcile and unverifiable expiration, short exposure, missing marks and unidentified movements to remain explicit. No operation rewrite or broker refresh.

```bash
./gradlew :analytics:test --tests '*FinancialHistoryTest' :broker-tinvest:test
```

### Task 5 — Display complete and partial income honestly

**Files:** `M(digest)digest/analysis/{IncomeAnalysis,SnapshotComparison}.kt`, `digest/render/IncomeReport.kt`, `M(app)config/{WebAppConfig,WebReportController}.kt`, `WEB/app.js`. Test with `FinancialHistoryTest`, `IncomeReportTest`, `WebReportControllerTest` and new `app/src/test/js/income-range.test.cjs`.

**Contract.** Separate nullable component total, verified whole-account result, known subtotals and unresolved movements per period. Use the same values for web and Telegram. Preserve always-visible account, currency and date boundaries.

- [x] In the income tests exercise a partial security alongside a complete one, cash-only margin, missing quotes, partial history and mixed currencies. Pin the boundary formula in a new pure helper in `M(analytics)analytics/portfolio/PeriodMovements.kt` and test that a withdrawal is subtracted with its stored sign.

```kotlin
@Test fun `missing opening mark never becomes zero`() {
    snapshotResult(null, m(117), m(10)) shouldBe null
    snapshotResult(m(100), m(117), m(10)) shouldBe m(7)
    snapshotResult(m(100), m(97), m(-10)) shouldBe m(7)
    snapshotResult(m(100), m(97), null) shouldBe null
}
```

- [x] In `app/src/test/js/income-range.test.cjs` check a preset followed by a filter and pagination. Extract the pure builder into `WEB/income-range.js`, load it before `app.js` in `WEB/index.html` and export it for Node. Set the date fields from the active preset before invoking the builder.

```js
const test = require("node:test");
const assert = require("node:assert/strict");
const { incomeQuery } = require("../../main/resources/static/web/income-range.js");
test("page changes preserve the active period and filter", () => {
  const view = { from: "2026-06-01", through: "2026-06-30", instrument: "ABC", page: 2 };
  const actual = new URLSearchParams(incomeQuery(view));
  assert.deepEqual(Object.fromEntries(actual), { ...view, page: "2" });
});
```

- [x] Run the tests. Reproduce the incorrect complete badge when a security net is missing. Implement the shared builder for known fields only.

```js
function incomeQuery(state) {
  const params = new URLSearchParams();
  for (const key of ["view", "page", "from", "through", "account", "assetClass", "status", "instrument"]) {
    const value = state[key];
    if (value != null && value !== "" && value !== "all") params.set(key, String(value));
  }
  return params.toString();
}
```
- [x] Pass only checked same-account, same-currency boundary totals and complete signed external transfers to the helper. Require an unambiguous checked opening immediately preceding the inclusive period, a checked ending cutoff, matched operation coverage and no conflicting cash reconstruction or later same-day activity. Use the actual snapshot interval for flows. Keep reconstructed marks and dates outside the requested period out of this comparison.

```kotlin
internal fun snapshotResult(open: Money?, close: Money?, flow: Money?): Money? {
    if (open == null || close == null || flow == null) return null
    if (open.currency != close.currency || open.currency != flow.currency) return null
    return close - open - flow
}
```

- [x] When boundaries qualify show «Результат по снимкам» with the actual timestamps. Show «Итог по операциям» only for a complete breakdown. If eligible totals disagree beyond established precision, surface a reconciliation warning and withhold the complete badge. Never synthesize an opening zero or substitute a cash subtotal. When neither total qualifies, show confirmed components, the exclusions and a useful period selector.
- [x] Derive account and per-period completeness from coverage **and** row totals. Show the variation margin line separately, explain each unresolved category with count and dates, annotate partial subtotals and keep money rounding in renderers. Reuse one query builder for presets, manual dates, filters and pagination. Keep default all-history and explicitly label it «За всю историю».
- [x] Rerun. Verify that narrowing the dates removes only gaps outside the selected period, no warning promises an available total and neither TWR nor official digest inputs change.

```bash
./gradlew :analytics:test --tests '*FinancialHistoryTest' :digest:test --tests '*IncomeReportTest' :app:test --tests '*WebReportControllerTest'
node --test app/src/test/js/income-range.test.cjs
```

### Task 6 — Recover weekly selection with a visible outcome

**Files:** `M(app)schedule/FinancialReviewJob.kt`, `M(app)config/{TelegramConfig,OperationalStatus,WebAppConfig}.kt`, `M(digest)digest/render/ShareIdeas.kt`, `digest/analysis/{ShareScreener,BondScreener,FundScreener}.kt`, `digest/review/ReviewCandidateBuilder.kt`, `WEB/app.js`. Test with `ShareIdeasTest`, new `T(app)FinancialReviewJobTest.kt`, `ReviewCandidateBuilderTest` and `OperationalStatusTest`.

**Contract.** Add an owner-safe weekly outcome to the existing reporting service. Capture week, last attempt, completed time, state, category, bounded counts and next eligible time. Expose `ShareIdeas.lastScreenState(): String` as the current enum name. No identifiers. Reuse the current job, mutex, weekly uniqueness, shared selection budget, cooldown and hourly failure backoff.

- [x] Extend the failed-index fixture in `ShareIdeasTest`. A submitted worker must not be reported as completed. Queue twice and prove only one worker starts.

```kotlin
@Test fun `scheduled selection publishes the terminal source failure`() {
    fail = true
    repeat(2) { service.report(true) }
    service.lastScreenState() shouldBe "RUNNING"
    jobs.single().run()
    service.lastScreenState() shouldBe "SOURCE_FAILED"
    stored shouldBe null
}
```

- [x] Run the task command. Cover stale/incomplete snapshot, expired overrides, disabled asset class, no need, exhausted budget, market holiday, valid empty, partial source failure, already saved and successful selection. Use an injected executor or latch for the actual completion. Keep display-only `report(false)` free of side effects.
- [x] Record admission before dispatch and completion inside the actual worker. Use an immutable snapshot in an atomic reference. Separate the selection outcome from research refresh. Set a stable failure category at the failing stage. Expose the result in status and the candidates panel, including distinctions between existing holdings, new screen-only rows and admitted candidates.

```kotlin
enum class ScreenState {
    IDLE, RUNNING, INPUT_INCOMPLETE, MARKET_CLOSED, NO_NEED, BUDGET_USED,
    ALREADY_SAVED, EMPTY, PARTIAL, SOURCE_FAILED, SAVED
}
```

- [x] Reproduce the diagnosed cause against the existing daily job and correct the corresponding admission, scheduling or persistence branch. An individual source failure must not discard successful categories or let another class consume reserved slots twice. Do not start a parallel scheduler or run screening inside review. Preserve legitimate zero-result outcomes.
- [x] Check the candidate cap in `ReviewCandidateBuilder`. The current held-first `take(maxOf(candidateLimit, held.size))` leaves no room when held rows exceed the limit. Bound **outside** rows separately after de-duplication, retain held evidence and enforce the same admitted set on the model request. Preserve the existing encoded request limit.

```kotlin
val heldKeys = held.map { it.accountRef to it.instrumentRef }.toSet()
val extras = (outside + screened).distinctBy { it.accountRef to it.instrumentRef }
    .filterNot { (it.accountRef to it.instrumentRef) in heldKeys }
    .take(request.candidateLimit)
```

- [x] Rerun with more holdings than the candidate cap, two accounts, duplicate screen identities, a missing category and a full weekly budget. Verify no hidden BUY admission, no automatic model call and no watchlist mutations.

```bash
./gradlew :app:test --tests '*FinancialReviewJobTest' --tests '*ShareIdeasTest' --tests '*OperationalStatusTest' :digest:test --tests '*ScreenerTest' --tests '*ReviewCandidateBuilderTest' --tests '*PortfolioReviewServiceTest'
```

### Task 7 — Detect missing exchange closes even after a successful sync

**Files:** `M(digest)digest/collect/MarketDataSync.kt`, `digest/analysis/{Freshness,MarketOverview}.kt`, `M(app)config/OperationalStatus.kt`, `M(market-data)marketdata/moex/MoexIssClient.kt` if a request or parsing defect is proven. Tests in `MarketDataSyncTest`, `FreshnessTest`, `OperationalStatusTest` and `DailyCollectionIntegrationTest`.

**Contract.** Report stored bars separately from expected session coverage. Share the expected-close calendar between the market report, sync diagnostics, status and digest. Preserve 19:05 MSK collection and 19:15 official delivery.

- [x] In `MarketDataSyncTest` add `var delayed = emptySet<String>()` to `FakeMoex`. In its history response use `if (secid in delayed) till.minusDays(1) else till` for the date. Exercise the existing fixed Friday clock.

```kotlin
@Test fun `successful reads can still miss a required close`() {
    moex.delayed = setOf("MCFTR")
    val first = sync.sync()
    (first.savedBars > 0) shouldBe true
    first.warnings.any { "MCFTR" in it && "30.10.2026" in it } shouldBe true
    moex.delayed = emptySet()
    sync.sync().warnings.none { "MCFTR" in it } shouldBe true
}
```

- [x] Run the task command. Include a weekend, holiday, pre-close run, bond with tolerated lag, unsupported venue, future observation and two endpoints missing for MCFTR performance.
- [x] Check persisted dates after the batch. Use the actual SECID and board from `MarketDataSync.INDICES`, including RGBITR. Compare against the calendar per series and retain distinct CBR and curve rules. A generic 54-hour window in `OperationalStatus.marketStatus` cannot establish exchange readiness.

```kotlin
val expected = MarketCalendar.expectedCloseDate(now)
val missingCloses = INDICES.filter { series ->
    store.bars.latestDate(series.secid, series.board) != expected
}
```

- [x] Trace missing dates through requested interval, returned main-session dates, parser filtering and stored dates. Fix a confirmed parsing or board error using a synthetic ISS fixture. If data arrive late, use the existing incremental path on the next refresh. Propose a separate bounded late catch-up only after measuring the delay. Never substitute an intraday quote or rewrite a sent issue.
- [x] Rerun. Assert the UI displays expected and stored dates for missing closes, warnings clear after a successful refresh, unsupported series do not affect counts and MCFTR stays unavailable unless both proper boundaries exist.

```bash
./gradlew :digest:test --tests '*MarketDataSyncTest' --tests '*FreshnessTest' :app:test --tests '*OperationalStatusTest' --tests '*DailyCollectionIntegrationTest' :market-data:test
```

### Task 8 — Explain FX verification and research coverage

**Files:** `M(market-data)marketdata/moex/PublicResearchPages.kt`, `M(digest)digest/render/{RateComparison,DigestMarketChecks,ResearchCommand}.kt`, `digest/review/ReviewResearch.kt`. Tests in `ResearchPagesTest`, new `T(digest)digest/render/FxCheckTest.kt`, `ReviewResearchTest` and `DailyDigestIntegrationTest`.

**Contract.** Add a local FX comparison function in `RateComparison.kt`. Inputs are a stored per-unit decimal and primary/secondary per-unit decimals already matched to currency and effective date. Output is a fixed state. Never treat missing data as a disagreement.

- [x] Add cases for republisher-only, numeric scale, contradictory claims and a primary publishing a different effective date. Verify the decision in the rendered private report and the filtered model request, including stale, mixed-date, duplicate and wrong-unit cases.

```kotlin
@Test fun `only the primary can confirm the observation`() {
    val rate = "91.10".toBigDecimal()
    fxState(rate, null, listOf(rate)) shouldBe "NO_PRIMARY"
    fxState(rate, "91.1".toBigDecimal(), emptyList()) shouldBe "MATCH"
    fxState(rate, rate, listOf("91.2".toBigDecimal())) shouldBe "CONFLICT"
}
```

- [x] Run the task command. Trace fetch, parsing, effective date, unit conversion, budget consumption and claim validation separately. Reuse the current per-run cache and the existing primary observation path. Preserve the actual failure category when no dated primary is usable.
- [x] Keep all same-date observations in the conflict test. Retain the primary-presence predicate and reject nonpositive stored values.

```kotlin
internal fun fxState(stored: BigDecimal, primary: BigDecimal?, others: List<BigDecimal>): String = when {
    stored.signum() <= 0 -> "INVALID"
    (listOfNotNull(primary) + others).any { it.compareTo(stored) != 0 } -> "CONFLICT"
    primary == null -> "NO_PRIMARY"
    else -> "MATCH"
}
```

- [x] Expose separate Russian explanations for missing primary, effective-date mismatch, source error, budget exhaustion and numeric conflict. Keep titles, URLs and source errors local. Only verified observations count as evidence. Verify key-rate confirmation survives FX failures and new candidate data cannot satisfy the market requirement.
- [x] Rerun. Expect no second fetch of an attempted key, table or index pair and no false report of verified news based on a text headline.

```bash
./gradlew :market-data:test --tests '*ResearchPagesTest' :digest:test --tests '*FxCheckTest' --tests '*ReviewResearchTest' :app:test --tests '*DailyDigestIntegrationTest'
```

### Task 9 — Isolate rating lookup failures and recover verified lookups

**Files:** `ratings-browser/src/{browser-search,server}.js`, `ratings-browser/tests/{browser-search,server,captcha}.test.js`, `M(market-data)marketdata/cbr/CbrIssueRatings.kt`, `M(digest)digest/collect/IssueRatingSync.kt`, `digest/render/RegistryRatingText.kt`, `M(app)schedule/IssueRatingJob.kt` and `M(app)config/OperationalStatus.kt`. Tests in `CbrIssueRatingsTest`, `AgencyRatingSyncTest` and `IssueRatingIntegrationTest`.

**Contract.** Track a fixed stage and count on the current refresh. Preserve historical `RatingCheck.rows == null` for a failed lookup and an empty list for a successful, empty search. Keep agency confirmation independent.

- [x] Add this Node test with the existing isolated loopback harness. Add cases for a busy worker, timeout, malformed envelope, blocked page, valid empty, valid rows and independent agency mismatch. Preserve the wire format of successes.

```js
test("search failures return only a bounded category", async () => {
  await withServer(async () => { throw new Error("private-error"); }, async ({ get }) => {
    const response = await get("RU000A10AB12");
    assert.equal(response.status, 503);
    assert.deepEqual(await response.json(), { error: "SEARCH_FAILED" });
  });
});
```

- [x] Run Node and Kotlin tests. Separate connection failure, browser start, navigation, search, challenge, timeout, invalid envelope, parser rejection, no rating and agency mismatch. Preserve TLS and Chromium sandbox settings. Never bypass a blocked page or treat a blocked response as an empty search.
- [x] Use allowlisted categories at each boundary. Unknown failures get a generic label. Keep the existing daily lookup gate and shared agency budget. Surface only stage, count and check time in status. Use a sanitized local fixture to correct a confirmed selector, format or timeout defect, then verify the exact issue match. If access remains blocked, leave ratings unconfirmed and record the precise limitation.

```js
function safeFailure(code) {
  const known = ["BUSY", "BROWSER_START", "NAVIGATION", "CHALLENGE", "TIMEOUT", "INVALID_ENVELOPE"];
  return { error: known.includes(code) ? code : "SEARCH_FAILED" };
}
```

- [x] Rerun. Confirm an unavailable corporate rating cannot enable a purchase. Government bond checks continue independently. Update the release checklist to verify the browser service before the application when this protocol changes.

```bash
npm --prefix ratings-browser ci --ignore-scripts
npm --prefix ratings-browser test
./gradlew :market-data:test --tests '*CbrIssueRatingsTest' :digest:test --tests '*AgencyRatingSyncTest' :app:test --tests '*IssueRatingIntegrationTest'
```

### Task 10 — List explanations that exist for one official issue

**Files:** `M(app)config/{WebWhyController,WebAppConfig}.kt`, `WEB/app.js`, `T(app){WebWhyControllerTest,WebAppStaticShellTest}.kt`. Reuse `M(domain)domain/port/ObservationHistory.kt` and `M(storage)storage/JdbcObservationHistory.kt` for resolution.

**Contract.** Add owner-authenticated `GET /api/web/why/available?date=YYYY-MM-DD` with optional date. Return a bounded array of `WebWhyOption(number: Int, date: String, kind: String, code: String)`. Continue resolving details via `/api/web/why`. Use the archived display code for observations.

- [x] Extend `WebWhyControllerTest` with its existing synthetic response. Test 401, invalid dates, one observation, sparse ordinals 1 and 5, a latest issue with no explanations and an older issue with explanations.

```kotlin
@Test fun `available explanations preserve sparse published numbers`() {
    val controller = WebWhyController(auth, WebWhySource { number, _ ->
        response.copy(number = number).takeIf { number == 1 || number == 5 }
    })
    val body = controller.available(signedInitData(), "2026-12-20").body as List<*>
    body.filterIsInstance<WebWhyOption>().map { it.number } shouldBe listOf(1, 5)
    controller.available(null, null).statusCode.value() shouldBe 401
}
```

- [x] Run the command and verify the current UI generates all six options unconditionally. Inject `LastIssue` in the source factory. Add a default `latestDay(): LocalDate? = null` to the `WebWhySource` functional interface and override it using `LastIssue.firstPart()?.day` in the application adapter. Resolve the optional date once and pass it to all six lookups. A missing latest issue returns an empty list. No fallback to a previous date, review or preview.
- [x] Reuse the same date for details and ignore late responses after the owner changes the date. Map 1–3 to «На что смотреть» and 4–6 to «Рекомендации». Label empty issues «В этой сводке нет разборов». Never renumber a missing slot. Fix the current observation mapping to use `DigestObservation.code` in place of the internal instrument ref.

```kotlin
fun WebWhyResponse.option() = WebWhyOption(
    number, date, if (number <= 3) "WATCH" else "RECOMMENDATION", code,
)
```

- [x] Rerun and exercise fixture dates with 0, 1 and multiple entries in the Mini App. Verify the Telegram `/why` number and date reach the same archived facts. No broker, model or external reads.

```bash
./gradlew :app:test --tests '*WebWhyControllerTest' --tests '*WebAppStaticShellTest' :storage:test --tests '*JdbcDigestRunStoreTest'
node --check app/src/main/resources/static/web/app.js
```

## Final verification and handoff

- [x] Extend `T(app)PortfolioReviewIntegrationTest.kt` with fake sources for partial evidence plus rejected answer, manual retry with valid answer, persisted reload and independent official issue. Verify the actual encoded synthetic request via the loopback adapter test. Confirm no writes to the broker and exactly one metered attempt per admitted request.
- [x] Run the full suite with Colima/Testcontainers and the local JS harness. Keep app tests isolated from scheduled network calls. Inspect skips and report them separately.

```bash
./gradlew build
node --check app/src/main/resources/static/web/app.js
node --check app/src/main/resources/static/web/review-state.js
node --check app/src/main/resources/static/web/income-range.js
node --test app/src/test/js/*.test.cjs
npm --prefix ratings-browser test
git diff --check
```

- [x] Exercise the Mini App with synthetic authenticated responses at mobile and desktop widths. Verify old status cannot overwrite a new attempt, partial amounts carry scope, stale close dates agree, and date-specific explanation controls handle empty issues.
- [x] Update `README.md`, `docs/release-checklist.md`, the current roadmap and `HANDOFF.md`. Record local evidence separately from production outcomes. No live retry, owner-chat message or deployment as part of this plan.
### Local verification on December 26

- All ten task suites passed. An independent review of the uncommitted changes found
  edge cases in status projection, retry eligibility, candidate policy and prices, draft disclosure,
  Telegram callback binding, secondary FX duplicates, response ordering and income warnings.
  Added regression coverage and fixed these before the final build.
- The combined synthetic test used a loopback model, the shared call meter, fake feeds
  and disposable PostgreSQL. It checked the encoded request, rejection, cached retry,
  archive reload, independent scheduled issue and zero broker calls.
- The first full run timed out waiting 60 seconds for the boot jar to report its port.
  The same test passed in isolation and in the full rerun with the original timeout.
  `RUN_BOOT_JAR_SMOKE=true ./gradlew --offline --max-workers=2 :app:bootJar :app:test --rerun build --continue`
  passed with 1574 successful JVM tests. The two opt-in live broker sandbox tests
  were skipped. The packaged app passed the loopback smoke test with disposable PostgreSQL.
- All six web and 26 ratings browser tests passed. A clean dependency install ran in a
  disposable copy of the ratings service. All three Mini App scripts passed syntax checks.
  Chrome at 375 and 1366 pixels verified the fixture-only API, delayed responses,
  scope of partial income, prior close dates and issues with zero, one or two explanations.
  `git diff --check` and shell syntax checks passed.
- The owner retains the release decision. These tests do not establish live data availability,
  the historical rejection rule, production selection recovery or owner delivery.

### Post-release observation (separate authorization)

- [ ] After a separately authorized release, verify one normal weekly job outcome and the next scheduled collection and delivery. Compare expected and stored dates, rating and FX categories, model admission, local validation and archive publication. Confirm observation-only mode. If an identity, accounting or duplicate-delivery regression appears, stop rollout and keep the previous immutable release available. Never repair historical evidence by rewriting owner data.
