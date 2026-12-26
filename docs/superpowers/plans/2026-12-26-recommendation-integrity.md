# Recommendation Integrity and Reporting Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep manual reviews out of automatic execution, restore trustworthy history and returns, and let the owner assess model value from reproducible evidence.

**Architecture:** Keep local identity, units and immutable issue contracts in domain. Analytics computes on normalized inputs, storage resolves as-of history, digest builds one report, and app and telegram present the same outcomes. The sandbox adapter remains isolated from real accounts.

**Tech Stack:** Kotlin, Spring Boot, PostgreSQL 17, Liquibase, Gradle, JUnit Jupiter, Kotest, Testcontainers, in-process gRPC, Telegram, plain JavaScript, Node test runner and GitHub Actions.

**Spec:** [Acceptance contract and 16 audit cases](../specs/2026-12-26-recommendation-integrity.md) · [Roadmap](2026-12-21-current-roadmap.md) · [Release checklist](../../release-checklist.md).

## Execution record for December 26

The working branch is `fix/recommendation-integrity`, based on `b3f49ca`. The
[handoff](../../../HANDOFF.md) records regression outcomes and remaining checks.
A checked implementation item denotes the verified local outcome. Focused runs
used equivalent test selections, including isolated copies, followed by combined
verification. Signed request tests ran in the JVM. Viewport tests used an
intercepted synthetic Telegram session. Checkpoint names describe logical
changes and are not Git commits.
E1–E3, owner history, release and live checks remain separate.

The final implementation uses nullable, typed price proofs and stores clean limit
points separately from received amounts. It adds 062b for broker tick size. The
review check registry binds each web token or Telegram callback to its own issue,
decision and leg. Final trade terms supersede screening quantities. If a valid
preview is all that exists it is labelled as an example. The report remains
readable when no actionable binding survives. Historical AI task rows and bond
receipts keep their original data.

## Global Constraints

- Production broker access remains read-only. No new order route, sandbox account import, pay-in, test submission to a real endpoint or automatic re-enable.
- Preserve explicit sandbox opt-ins, account kind, existing idempotency keys, check-only actions and the one-attempt digest sender. Reconcile already planned orders without resubmitting them.
- No changes to `.env`. No owner data in tests, provider diagnostics, plans or logs. Use fake transports and disposable PostgreSQL. Only the owner-authorized live steps in a future release may touch that environment.
- Preserve the 64 KiB structured input cap, Moscow-day ledger, one attempt per admitted request, explicit retry, DRAFT restrictions, full evidence validation and OFFICIAL delivery boundary.
- Add new changesets after 060. Never edit applied SQL. Include each new changeset in `storage/src/main/resources/db/changelog/db.changelog-master.yaml`. Allocate the next free number at integration. Test forward migration, permitted rollback and reapplication on disposable data in `CorporateEventsRepositoryTest`.
- UI and README copy in Russian. Code, comments, commits and technical documents in English. Never expose broker IDs, private UIDs, raw provider output or secrets in a client.
- Start from `git status --short --branch`. Preserve existing changes. Read AGENTS, HANDOFF, CLAUDE and the applicable rules. Run one Gradle invocation at a time in a checkout. Commit only authorized paths when the current scope permits it. Publishing and deployment remain separate.

## Review Focus

1. A manual retry after an official issue for the same UID must neither trigger nor hide the original order. Test in A1.
2. A legacy bond marked as a share by a default migration must not turn a RUB reference into points. Test in A2 and A3.
3. Two runs may share the same date, alias, ordinal and fact ID but disagree on the value. Resolve exactly one immutable source in C1.
4. Adding future bars or a later receipt must never improve an earlier as-of report. Test in C2.
5. A second account can have the same display name, and a later review can reuse its alias. Fail closed on ambiguous bindings in D2, D4 and E1.

---

## Delivery order

| Slice | Independent outcome | Prerequisite and exit |
|---|---|---|
| A1–A2, urgent | Contain unintended sandbox sends | Release candidate as soon as both guards and reconciliation pass. Do not wait for analytics or UI. |
| B1–B2, urgent | Publish closures and overlapping observations reliably | Can develop alongside containment. Ship after A1–A2 and the migration rehearsal. |
| A3, C1–C3 | Prove units and rebuild trustworthy evaluation | A3 follows A2 and B1. C1 needs B1–B2. C2 can start independently. C3 needs A3 and C2. Keep uncertain submissions blocked. |
| D1–D7 | Restore income, owner controls, diagnostics and CI | D1–D3 can start independently. Put JS CI in D3 before merging later UI work. D7 uses C1. |
| E1–E3, separate backlog | Compare decisions and measure benefit before expanding paid work | Start after A–D and historical reconciliation. E3 is optional and disabled by default. |

If operations are authorized before a fix ships, recommend temporarily pausing new automatic
sandbox submissions. The existing automatic flag also stops scheduled reconciliation. Preserve
manual status and reconcile access, check pending receipts and document any gap. Never switch
flags, cancel, replay or silently resubmit orders as part of this plan.

**Path key.** `M(x)` means `x/src/main/kotlin/ru/enzolu/invest/`. `T(x)` uses `src/test`.
Within file lists, `D` = `M(digest)digest/`, `R` = `M(domain)domain/`, `N` =
`M(analytics)analytics/`, `S` = `M(storage)storage/`, `A` = `M(app)config/`, `L` =
`M(llm)llm/`, `G` = `M(telegram)telegram/`, `W` = `app/src/main/resources/static/web/`,
`J` = `app/src/test/js/`, `SQL` = `storage/src/main/resources/db/changelog/changes/`.
Kotlin basenames imply `.kt`. Each verification command names the test classes under
`T(module)`, using the corresponding package. App tests are at `T(app)` unless noted.
Test snippets are assertions against the described fixtures. Port the relevant case per task,
without applying the whole red audit patch to the main checkout. Record a focused review and
an authorized commit or a local checkpoint for each passing task.

**Suggested execution sequence** — A1 → A2 → B1 → B2 → A3 → C1 → C2 → C3 →
D1 → D3 → D2 → D4 → D5 → D6 → D7. D3 may move earlier to protect the
first UI edit. Integrate changes to the same module sequentially. Treat
E1–E3 as independently selectable after the repair gate. Each new database
change must use the number available at the time it is integrated.

## A. Sandbox safety

### A1. Separate submission eligibility from report history

**Files** — `R/port/RecommendationHistory`, `S/JdbcRecommendationHistory`, `A/ShadowOrderService`, `A/SandboxTradingConfig`, `D/run/DigestRunner`.

- [x] Port case 01 with a share, then include an OFFICIAL for the same UID. Check both insertion orders and a later REVIEW cancellation, close or trigger. Assert `submittedRunIds shouldBe listOf(officialId)` for the unconditional trade, `submittedRunIds shouldBe emptyList()` for an untriggered conditional trade and `secondPass.submitted shouldBe 0`. Verify REVIEW-only, PREVIEW, partial and unknown delivery never submit. Keep the report history intact.
- [x] Run `./gradlew :storage:test --tests '*JdbcDigestRunStoreTest' :app:test --tests '*ShadowOrderServiceTest' --tests '*PortfolioReviewIntegrationTest' --tests '*SandboxAutomaticTradingJobTest'`. Expect a REVIEW submission or an official row displaced in the baseline.
- [x] Add `RecommendationHistory.officialUnsettled(through: LocalDate): List<Recommendation>` with a fail-closed default. Filter issuing runs **and** lifecycle event joins by OFFICIAL/SENT before folding by UID. Order by date and unique run ID. Use it for automatic selection. Also restrict the official runner's latest holdings and executed-buy lookups to OFFICIAL/SENT, including nested events. Retain the combined read-only history for reporting. Check existing manual submit restrictions independently.
- [x] Rerun the same tests. Require zero unauthorized calls for no account, multiple accounts, REAL, stale delivery, missing trigger and duplicate keys. Reconciliation must still run with no eligible new issue.
- [x] Review the database-to-fake-executor path. Checkpoint `fix: isolate official sandbox eligibility`.

### A2. Reject ambiguous bond orders before persistence

**Files** — `N/evaluation/{ShadowOrderPlanner,ShadowOrderExecutor,ShadowExecutionQuality}`, `R/port/{SandboxTradingPort,ShadowOrderRepository}`, `S/JdbcShadowOrderRepository`, `A/ShadowOrderService`.

- [x] Isolate case 01's price branch with **OFFICIAL**, test manual and automatic planning and a direct executor input. For missing or contradictory unit proof assert `orders.inserted.size shouldBe 0` and `broker.calls shouldBe 0`. Test a legacy receipt with masked bond identity and confirm `quality.adverseSlippage shouldBe null` while fill counts survive.
- [x] Run `./gradlew :analytics:test --tests '*ShadowOrder*Test' --tests '*ShadowExecutionQualityTest' :app:test --tests '*ShadowOrderServiceTest' :storage:test --tests '*ShadowOrderRepositoryTest'`. Expect the fake broker to receive the dirty reference as POINT before the guard.
- [x] Reject new bond intents with `BOND_PRICE_UNVERIFIED` until A3 supplies explicit proof. Guard both planning and submission before `insertPlanned`. For historical receipts cross-check issuance terms by run and UID because 058 defaulted old rows to false. Unknown basis suppresses price comparisons only. Keep share trades and legacy reconciliation operational.
- [x] Rerun the same tests plus the A1 suite. Verify blocked count and reason are available to the owner, and no retry is queued. A1–A2 can now ship as a containment release.
- [x] Review the old-intent and direct-executor bypass cases. Checkpoint `fix: block unverified sandbox bond prices`.

### A3. Make verified bond quotes and benchmark identity explicit

Source-inspection follow-up beyond the original 16 cases. `ShareIdeas` currently passes
the curve as the candidate bond benchmark and `resolveCandidate` can accept it by ID.
Pin the failure with a synthetic candidate before changing the lookup. There is no
live evidence of an affected order.

**Files** — add `R/digest/BondQuoteBasis`, extend `R/digest/Recommendation`, `D/decision/{DigestTrades,CandidateBuyAdmission}`, `D/render/ShareIdeas`, `S/json/TradeTermsJson`, A2 files, `M(broker-tinvest)broker/tinvest/TinvestSandboxTrading`, new `SQL/062-shadow-order-price-basis.sql`.

- [x] Add held and screened fixtures. For clean 1,000 RUB, accrued 15 RUB per piece and nominal 1,000 RUB assert `referenceRub.compareTo(BigDecimal("1015")) shouldBe 0`, `request.priceType shouldBe SandboxPriceType.POINT` and `request.limitPrice.compareTo(BigDecimal("100")) shouldBe 0`. Test other nominals, repeated lots, stale or mismatched board, precision loss and missing values. A curve yield alone must never pass as an index.
- [x] Run `./gradlew :digest:test --tests '*StoredFactSheetTest' --tests '*CandidateBuyAdmissionTest' :app:test --tests '*ShareIdeasTest' :broker-tinvest:test --tests '*TinvestSandboxTradingTest' :storage:test --tests '*ShadowOrderRepositoryTest' --tests '*JdbcDigestRunStoreTest' --tests '*CorporateEventsRepositoryTest'` plus A2. Verify A2 still blocks the new positive fixture.
- [x] Add nullable `TradeTerms.bondQuote: BondQuoteBasis?` containing dated clean points, nominal RUB per piece, accrued RUB per piece, board and instrument binding. Keep `referenceRub` dirty. Require a matching validated price source, date and exact representability in the adapter including tick and nine-digit scale. Reject unprovable conversions. Revalidate the actual limit against the budget. For candidate bonds require MOEX `INDEX_CLOSE` in POINTS for RGBITR/SNDX. Use CURVE_YIELD only for valuation. Validate MCFTR/RTSI analogously for equities.
- [x] Persist the optional proof locally in trade JSON and a typed submitted limit plus receipt basis in nullable shadow columns. Decode old rows as unknown, preserve their original RUB amounts and keys, never backfill a point price by guessing. Preserve receipt currency on submit and reconcile. Leave slippage unknown until a common basis is proven. Keep local-only fields out of provider projections.
- [x] Rerun A1–A3 including both adapter paths, migration rollback and old JSON. Require the exact point price for verified fixtures and zero broker calls for unverified ones. This step does not enable automation.
- [x] Review receipts and budget examples. Checkpoint `fix: carry verified bond quote units to sandbox`.

## B. Reliable publication

### B1. Persist the reason for every closure

**Files** — new `SQL/061-trade-close-nullability.sql`, `R/port/RecommendationHistory`, `S/JdbcRecommendationHistory`, `D/evaluation/RecommendationEvaluationReport`, `A/WebAppConfig`, `W/app.js`.

- [x] Port 02–03. Assert `expired.currentStatus shouldBe "EXPIRED"`, `invalidated.currentStatus shouldBe "INVALIDATED"`. Include executed quantity with and without a price. Reject nonpositive prices, prices without quantity and quantity on a non-fill. Exercise both `publishReview` and `rendered` within real locked transactions.
- [x] Run `./gradlew :storage:test --tests '*JdbcDigestRunStoreTest' --tests '*CorporateEventsRepositoryTest' :digest:test --tests '*RecommendationEvaluationReportTest' :app:test --tests '*PortfolioReviewIntegrationTest'`. Expect the old null check to reject both closures.
- [x] Replace only the incompatible average check from 042 with `average_rub IS NULL OR (average_rub > 0 AND quantity IS NOT NULL)`. Retain the reason and positive quantity checks. Rehearse rollback with legacy-only and newly populated schemas. Never delete valid closures to fit an older constraint. Document the compatibility boundary before deployment.
- [x] Read the as-of reason in `IssuedRecommendation.closeReason: CloseReason?`. Derive the closed flag from it and map EXPIRED, INVALIDATED and EXECUTED explicitly. Do not equate transaction success, expiry, cancellation and execution. Resolve duplicate event ordering deterministically.
- [x] Rerun the suite. Verify no partial archive or duplicate history remains after a simulated failure and a subsequent allowed retry. Confirm both interfaces agree.
- [x] Review the migration separately. Checkpoint `fix: preserve terminal recommendation reasons`.

### B2. Keep reminders separate from trade history

**Files** — `D/decision/{BondWatch,DigestTrades,ReviewRecommendationAdapter}`, `D/review/PortfolioReviewService`, `R/digest/DigestRun`, `S/{JdbcRecommendationHistory,json/DigestArchiveJson}`.

- [x] Port 04 through a fresh near-maturity or offer event and a valid HOLD. Assert `historyRows.count { it.draft.uid == uid } shouldBe 1` and both explanations survive archive reload. Add conflicting BUY/SELL and two-account fixtures. Expect zero actionable rows on ambiguous conflicts.
- [x] Run `./gradlew :digest:test --tests '*BondWatchTest' --tests '*ReviewRecommendationAdapterTest' --tests '*PortfolioReviewServiceTest' :storage:test --tests '*JdbcDigestRunStoreTest' --tests '*DigestArchiveJsonTest' :app:test --tests '*PortfolioReviewIntegrationTest'`. Confirm the baseline reproduces 23505 or a failed review.
- [x] Add `resolveRecommendations(rows: List<RecommendationDraft>, reminders: List<RecommendationDraft>): RecommendationResolution` in the digest decision package. Isolate synthetic reminders before merging. Prefer one consistent validated trade over its matching commentary. Otherwise keep one unambiguous non-executable decision, then a standalone reminder. Preserve all explanations in the review and a backward-readable reminders section. Block incompatible sides or account bindings explicitly. Keep the database primary key and reject malformed archives atomically.
- [x] Rerun the suite. Reload old archives and verify an official issue can still publish on the same day. Never silently discard a conflict with first-row selection.
- [x] Review the conflict table and archived output. Checkpoint `fix: separate bond reminders from recommendation state`.

## C. Evaluation and historical reconciliation

### C1. Join cards, receipts and evidence to the issuing record

**Files** — `R/port/{RecommendationHistory,ObservationHistory}`, `S/{JdbcObservationHistory,JdbcRecommendationHistory,json/DigestArchiveJson}`, `D/evaluation/RecommendationEvaluationReport`, `A/{DigestConfig,WebAppConfig}`.

- [x] Port 05–07. Assert `cards.map { it.hit } shouldBe listOf(true, false)` in fixture order, `cards.map { it.sandboxExecutions.size } shouldBe listOf(1, 0)`, and `reviewFact.value shouldBe "1234.50 RUB"`. Add an untraded WATCH, missing archive, reused ordinal and a same-day retry. Reject fallback to another account, date or issue.
- [x] Run `./gradlew :digest:test --tests '*RecommendationEvaluationReportTest' :storage:test --tests '*JdbcDigestRunStoreTest' :app:test --tests '*PortfolioReviewIntegrationTest' --tests '*WebWhyControllerTest'`. Expect copied returns, receipts or official facts.
- [x] Introduce `RecommendationKey(runId: Long, uid: InstrumentUid)`. Index computed evaluations and group receipts by this key. Add `ObservationHistory.forRecommendation(key: RecommendationKey): DigestObservation?` with a null default and an exact same-run JDBC projection. Confirm archive identity before following fact inputs. Preserve the official-only `find(number, date)` for /why. Return unknown for missing legacy bindings or conflicting rows.
- [x] Rerun tests and reverse fixture insertion order. Require no change to unrelated rows or aggregate counts, no extra model calls and no changes to official explanation numbering.
- [x] Review cross-run, cross-account and unresolvable archive cases. Checkpoint `fix: bind evaluation details to their issuing record`.

### C2. Bound all input data by the report date

**Files** — `N/evaluation/RecommendationEvaluation`, `D/evaluation/RecommendationEvaluationReport`, `S/{JdbcShadowOrderRepository,JdbcRecommendationHistory,market/JdbcMarketBarRepository}`.

- [x] Port 08–09. Check `sunday.status shouldBe EvaluationStatus.PENDING`, `monday.endpointDate shouldBe LocalDate.of(2026, 12, 7)`, `decemberSecond.endpointDate shouldBe null`. Add a benchmark missing only Monday, SELL with a falling asset, and an order created before but filled after the cutoff.
- [x] Run `./gradlew :analytics:test --tests '*RecommendationEvaluationTest' :digest:test --tests '*RecommendationEvaluationReportTest' :storage:test --tests '*ShadowOrderRepositoryTest' --tests '*JdbcDigestRunStoreTest'`. Expect a stuck Saturday and a result using future bars.
- [x] Keep `snapshot(from: LocalDate, through: LocalDate): EvaluationSnapshot`. Load each needed series from reference date through the inclusive Moscow cutoff. Intersect by date. Select the first common valid close at or after the horizon, never beyond the cutoff. Bound drawdown to that endpoint. Before the horizon show PENDING. After it, distinguish waiting for a session from missing or invalid required evidence. Never skip a known corrupt first common close to improve the result.
- [x] Exclude later submissions, receipts, triggers, closes and reviews. For an order already planned but only filled later, show the as-of planned state if reconstructible, otherwise unknown. Preserve the original sign conventions. Rerun tests with future rows appended, expecting byte-equivalent earlier figures.
- [x] Review cutoff semantics including weekends and midnight. Checkpoint `fix: evaluate recommendations as of the selected date`.

### C3. Normalize bond valuation and verify legacy reports

**Files** — add `N/evaluation/BondValuation`, use `R/digest/Recommendation`, `D/evaluation/RecommendationEvaluationReport`, `A/{DigestConfig,WebAppConfig,WebReportController}`, `W/app.js`.

- [x] Port 10 using a proven dated nominal and accrued interest. Assert `flat.forecast!!.asset.signum() shouldBe 0`. Add 500 RUB nominal, accrued interest, principal reduction, absent quote basis, incompatible index, corrupt units and legacy terms. Unresolved basis must return `INSUFFICIENT_DATA`, with no invented hit.
- [x] Run `./gradlew :analytics:test --tests '*RecommendationEvaluationTest' :digest:test --tests '*RecommendationEvaluationReportTest' :app:test --tests '*WebReportControllerTest'`. Confirm −90% in the baseline fixture.
- [x] Normalize each eligible bar with `dirtyRubPerPiece(points: BigDecimal, nominalRub: BigDecimal, accruedRub: BigDecimal): BigDecimal` using `points × nominalRub / 100 + accruedRub`. Validate the nominal applicable at each date, unit, currency, instrument and board before conversion. If evidence is insufficient or a principal change cannot be priced, withhold the result. Never use a current mutable nominal to reconstruct an old one.
- [x] Label the first measure as price change including accrued interest. Do not rank it against a total-return index as excess until coupons and principal cash flows are consistently included. Keep incompatible samples out of aggregates and count exclusions. Rerun C1–C3 on a mixed old/new synthetic archive. Compare counts, endpoints, reasons and totals before and after without rewriting facts or sending orders.
- [x] Review the reconciliation summary, including zero and unknown values. Checkpoint `fix: evaluate bond recommendations on comparable prices`.

## D. Income, operations and interfaces

### D1. Protect XIRR and historical ownership

**Files** — `N/portfolio/{OperationLedger,SecurityHistory,FinancialHistory}`, `D/analysis/PortfolioAnalysis`, `D/render/PortfolioReport`, `A/WebAppConfig`.

- [x] Port 11–12. Assert `returns.xirr shouldBe null`, `row.gap shouldBe ResultGap.HISTORY`, `row.net shouldBe null` and `period.complete shouldBe false`. Add a foreign withdrawal, inter-account transfer, cancellation, zero amount, post-snapshot deposit, genuine bracketing observations and a reconciled position.
- [x] Run `./gradlew :analytics:test --tests '*OperationLedgerTest' --tests '*FinancialHistoryTest' :digest:test --tests '*PortfolioAnalysisTest' --tests '*PortfolioReportTest' --tests '*IncomeReportTest'`. Confirm the false annual rate and unsupported profit.
- [x] Add `OperationLedger.hasUnpricedExternalFlow(operations: List<Operation>, currency: CurrencyCode): Boolean` over executed nonzero external flows reflected by the snapshot. Suppress unsupported XIRR with a reason. Keep valid pure-currency calculations and TWR independent. For the stable balance fallback require checked observations bracketing the opening and closing marks, unchanged quantities and no unresolved intervening movement. Keep verified operations and payouts visible.
- [x] Rerun the same tests. Ensure the May security enters neither winner nor loser lists and no legitimate bracketing case regresses.
- [x] Review portfolio and period outputs together. Checkpoint `fix: require evidence for cash flows and historical ownership`.

### D2. Explain partial totals and filter the right account

**Files** — `N/portfolio/FinancialHistory`, `D/analysis/IncomeAnalysis`, `D/render/{IncomePage,IncomeReport}`, `A/{WebAppConfig,WebReportController}`, `G/CommandRouter`, `W/{app.js,index.html,income-range.js}`, new `W/income-view.js`, `J/income-range.test.cjs`.

- [x] Port 13–14. Assert `selectedAccounts.size shouldBe 1` and `fullRows.map { it.ticker } shouldBe listOf("ASSET1")`. Test identical names, a removed account, missing quotes, unsynced operations, a cash mismatch, partial period and no complete interval.
- [x] Run `./gradlew :app:test --tests '*WebReportControllerTest' :digest:test --tests '*IncomeReportTest' :analytics:test --tests '*FinancialHistoryTest' :telegram:test --tests '*CommandRouterTest'` and `node --test app/src/test/js/income-range.test.cjs`. Verify prefix matching and parent-status leakage.
- [x] Pass a stable opaque local account reference from `IncomeAnalysis.read` into account, row and period DTOs. Use exact selection before paging. Accept a legacy exact name only when unique. Keep all account selector choices available after filtering. Determine row completeness from `gap == null && total != null`, period and account completeness independently. Label unfiltered account totals as such.
- [x] Expose a shared list of gaps with date, instrument if known, affected measure, reason and next action. Separate unsynced operations, unknown movements, missing quotes and unreliable snapshot bounds. Preserve subtotal, verified snapshot change and complete result separately. Offer the latest verified subinterval within the selected range only after checking both boundaries and recomputing that interval. Never change the selected dates silently.
- [x] Rerun the suite. Check both surfaces, dates, duplicate labels, pagination and no false zero. Checkpoint `feat: explain income coverage per account and security`.

### D3. Fix refresh state and enforce JS verification in CI

**Files** — `A/WebRefreshController`, `W/{app.js,index.html}`, new `W/refresh.js`, new `J/refresh.test.cjs`, `.github/workflows/ci.yml`, `T(app)ReleaseContractTest`, new `T(app)WebRefreshControllerTest`.

- [x] Port 15–16. Assert `assert.equal(cooldown.polls, 0)`, `assert.equal(timeout.state, "RUNNING")` and `assert.equal(wrongJob.reloads, 0)`. Test disabled calendar, different busy job, partial, valid success, rejection and a stale late response.
- [x] Run `node --test app/src/test/js/*.test.cjs` and `./gradlew :app:test --tests '*WebRefreshControllerTest' --tests '*ReleaseContractTest' --tests '*WebAppStaticShellTest'`. Confirm false green state and absent JS gate.
- [x] Export `trackRefresh(kind, start, poll, wait)` from the new module. Consume the POST state first. Bind polling and updates to ID and kind. Preserve the existing 30-second limit, allow rechecking without another POST, display PARTIAL distinctly and keep the last valid snapshot on failure. Only matching SUCCESS is green. Prevent general reload from overwriting the job result.
- [x] Add a required Node job using a supported version satisfying `>=22`. Run the app JS suite, `npm --prefix ratings-browser ci --ignore-scripts` and `npm --prefix ratings-browser test`. Make image publication depend on JS, JVM and release-contract success. Keep the existing boot smoke. Verify job dependencies in the release contract test.
- [x] Rerun both suites and ratings tests. Exercise one false-green case in a browser with intercepted synthetic API data. Checkpoint `fix: track refresh identity and gate releases on JavaScript tests`.

### D4. Keep checks bound to the reviewed proposal

**Files** — `G/{ReviewCommand,CheckDialog}`, `D/check/CheckService`, `A/{ReviewAccountMapping,WebReviewController}`, `W/app.js`.

- [x] Add two eligible accounts with the proposed trade on the smaller one. Assert `request.lots shouldBe 3`, `request.expectedAccount shouldBe smaller`, `request.price shouldBe proposedPrice`. Replaying, expiring or changing membership must yield no check. Cover REPLACE and saved review.
- [x] Run `./gradlew :telegram:test --tests '*ReviewCommandTest' :digest:test --tests '*CheckServiceTest' :app:test --tests '*WebReviewControllerTest'`. Confirm the generated text bypasses the intended binding.
- [x] Remove the fabricated one-lot command from the review. Label one-use buttons with ticker, display account and lots. Keep the existing ten-minute binding. Offer a check from stored review only when identity can be revalidated. Otherwise explain how to choose the account again. Preserve standalone /check semantics and `submitted=false`.
- [x] Rerun the suite. Check both sides of REPLACE and rejection of a stale callback. Checkpoint `fix: keep checks tied to the reviewed account`.

### D5. Recover rating coverage after restart

**Files** — `R/{market/IssueRatings,port/IssueRatings}`, `D/collect/IssueRatingSync`, `S/market/JdbcIssueRatingRepository`, `M(app)schedule/IssueRatingJob`, `A/{OperationalStatus,WebReportController}`, `W/app.js`, new `SQL/063-rating-check-stage.sql`.

- [x] Persist REGISTRY_ERROR after a prior successful check, rebuild the registry and run the daily gate twice. Assert `source.calls shouldBe 1` for the day, `status.overall shouldBe "WARNING"` when otherwise healthy and `lastSuccess shouldBe previousSuccess`. Include disabled ratings, unknown historical errors, verified empty results, partial batches and a holding with no attempt.
- [x] Run `./gradlew :storage:test --tests '*IssueRatingRepositoryTest' --tests '*CorporateEventsRepositoryTest' :app:test --tests '*IssueRatingIntegrationTest' --tests '*OperationalStatusTest'`. Expect the warning to disappear on restart.
- [x] Persist an optional sanitized stage with each observation. Add `IssueRatingRepository.lastSuccessfulAt(isins: Set<String>, asOf: Instant): Map<String, Instant>` for last completed searches across history. Separate search success, verified rating and proof age. Build the owner summary from persisted current holdings plus transient worker state, with checked/required counts. Preserve limits, including ten pending issues per batch. Do not retry failed lookups merely to rebuild status.
- [x] Rerun tests, including restart with an empty queue, and verify Telegram and Mini App render the same coverage. Checkpoint `fix: restore rating diagnostics from stored checks`.

### D6. Distinguish source readiness, transport, validation and cost

**Files** — `R/{review/PortfolioReview,review/ReviewDisplay,port/LlmLedger}`, `D/review/{ReviewResearch,PortfolioReviewService}`, `D/render/CostReport`, `L/{OmniRouteDecisionAdapter,OmniRouteChatModel,CallMeter}`, `S/{JdbcLlmLedger,json/DigestArchiveJson}`, `A/{WebCostController,WebReviewController,OperationalStatus}`, `G/ReviewCommand`, `W/{review-state.js,app.js}`, new `SQL/064-review-ledger-task.sql`.

- [x] With fresh headlines and no verified market fact assert `model.calls shouldBe 0`. Add transport success followed by validation failure, a valid empty decision list and an unfinished reservation. Assert `unknown.knownUsd shouldBe null`, `free.knownUsd shouldBe BigDecimal.ZERO`, and `mixed.unpriced shouldBe 1`.
- [x] Run `./gradlew :digest:test --tests '*CostReportTest' --tests '*ReviewResearchTest' --tests '*PortfolioReviewServiceTest' :app:test --tests '*WebAssistantCostDigestTest' --tests '*PortfolioReviewIntegrationTest' :llm:test --tests '*CallMeterTest' --tests '*OmniRouteDecisionAdapterTest' :storage:test --tests '*LlmLedgerTest' --tests '*CorporateEventsRepositoryTest' :telegram:test --tests '*ReviewCommandTest'`. Confirm unknown prices appear as zero or review transport appears under DIGEST.
- [x] Add `LlmTask.REVIEW` in the enum, ledger CHECK, exhaustive task labels and per-request adapter routing. Keep the shared daily cap and one reservation per transport. Old DIGEST rows stay unattributed. Expose `summarizeCost(calls: List<LlmCall>): CostSummary` with nullable known USD, unpriced, pending, succeeded and failed counts. Retain estimated-price indicators. Never infer provider usage from attempt number.
- [x] Preserve the validation failure, source category and dates, news states and sanitized transport stage in the backward-readable review archive. Use one display projection for Telegram, Mini App and /status. Show unknown for unverifiable old runs. Refresh status and budget after a model action without replacing the answer. Preserve interactive retry eligibility and zero-call reads.
- [x] Rerun the suite plus `node --test app/src/test/js/*.test.cjs`. Show the same diagnostics on reload with no additional reservations. Checkpoint `feat: explain review stages and metered AI costs`.

### D7. Put explanations and dividend history in context

**Files** — `A/{WebWhyController,WebDigestSource,WebCorporateCalendar,WebDividendController}`, `W/{app.js,index.html}`, new `W/{evaluation,calendar}.js`, new `J/{evaluation,calendar}.test.cjs`, `README.md`, `HANDOFF.md`.

- [x] Test an OFFICIAL issue with sparse ordinals 1 and 5, another with none and a same-day REVIEW. Check `assert.deepEqual(numbers, [1, 5])` and that the empty day stays empty. Verify the 21st calendar record is accessible and account, dates and view survive reload. Test changed, cancelled and unknown dates.
- [x] Run `./gradlew :app:test --tests '*WebWhyControllerTest' --tests '*WebCorporateCalendarTest' --tests '*WebAppStaticShellTest' :digest:test --tests '*DailyDigestRendererTest'` and `node --test app/src/test/js/*.test.cjs`. Confirm duplicate dividend views or loss of filters.
- [x] Place official explanations in the issue view and link eligible evaluation cards to that exact issue. Preserve /why, ordinals 1–3 for watches and 4–6 for recommendations, and existing navigation targets. REVIEW cards open their own saved evidence from C1. Use owner-readable labels and hide internal codes in expandable diagnostics.
- [x] Give dividend history dedicated revision rows with old and new date, amount and detection time when known. Merge identical summary/detail presentations into expandable rows while preserving API views. Use one query builder for apply and reload. Split the tested modules from app.js, keep the current shell and avoid reworking unrelated panels.
- [x] Rerun tests. Verify synthetic mobile and desktop navigation, empty and escaped states. Refresh README and move dated handoff material only after checking replacement links and preserving existing evidence. Checkpoint `feat: show issue evidence and dividend changes in context`.

## E. Product backlog after the reliability gates

These items are separate increments. Their design must preserve the evidence, usage and
approval boundaries above. No second opinion is required to complete the repair release.

### E1. Compare comparable reviews and show idea history

**Files** — `R/port/DigestRunStore`, `S/digest/JdbcDigestRunStore`, `S/json/DigestArchiveJson`, `D/review/{PortfolioReviewSource,PortfolioReviewService}`, new `D/review/ReviewComparison`, `G/ReviewCommand`, `A/WebReviewController`, `W/{app.js,evaluation.js}`.

- [ ] Test a blocked intervening run, retry on the same facts, reordered aliases, same ticker on two accounts, absent legacy identity and a missing candidate. Assert `comparison.previousRunId shouldBe priorSuccess`, `model.calls shouldBe 0` and no manufactured SELL when a candidate disappears.
- [ ] Run `./gradlew :storage:test --tests '*JdbcDigestRunStoreTest' :digest:test --tests '*PortfolioReviewServiceTest' :app:test --tests '*WebReviewControllerTest' :telegram:test --tests '*ReviewCommandTest'`. Demonstrate that latest-only lookup lacks a reliable comparison.
- [ ] Add `PortfolioReviewSource.compare(runId: Long): ReviewComparison?`. Persist a private comparison binding for new reviews, with local account and instrument keys, selection scope and evidence date. Keep it out of provider input, API models and logs. Select the previous distinct successful comparable snapshot before this run. Compare typed facts by identity, metric, dimension and unit. Exclude incompatible policy or data scopes with a visible reason. Never infer identity from display text.
- [ ] Show prior and current thesis, changed evidence, counterargument, cancellation condition when recorded, trigger, actual close reason and separately linked sandbox fills. Retain an explicit unknown when history is insufficient. Verify both interfaces and rerun tests. Checkpoint `feat: compare saved reviews without calling the model`.

### E2. Measure performance and cost with a common baseline

**Files** — new `N/evaluation/PerformanceCohort`, `D/evaluation/RecommendationEvaluationReport`, `R/digest/DigestRun`, `S/{JdbcRecommendationHistory,json/DigestArchiveJson}`, `L/CallMeter`, `A/{DailyDigestConfig,WebAppConfig,WebReportController}`, `W/evaluation.js`.

- [ ] Test 30, 90, 180 and 365 calendar days, BUY and SELL sign, missing model provenance, duplicate retry, no action, fee, coupon, dividend and principal event. Assert `ready + pending + insufficient shouldBe eligible`. On identical unchanged holdings with complete costs and no action assert `incrementalReturn.signum() shouldBe 0`. Do not count unpriced calls as free.
- [ ] Run `./gradlew :analytics:test --tests '*RecommendationEvaluationTest' :digest:test --tests '*RecommendationEvaluationReportTest' :app:test --tests '*WebReportControllerTest' :storage:test --tests '*DigestArchiveJsonTest'`. Demonstrate missing horizon or attribution in the current report.
- [ ] Add `cohorts(through: LocalDate, horizonDays: Int): List<PerformanceCohort>`. Group by explicit issuing role, prompt version, known configured model, action and asset class. Link a local metering reservation to the archive only when available. Never join calls by timestamp or infer the provider's actual model from an alias. Keep old data in an unknown group. Separate unique ideas from reaffirmations and reviews from official issues.
- [ ] Report comparable samples, exclusions, signed return, benchmark excess and drawdown. Distinguish price forecasts from after-cost simulated results. For the unchanged-holdings comparison use identical initial holdings, dates, external flows, income, corporate actions and valuation rules. Include fees only where supported. Display missing cash flows or valuation as insufficient. Show USD cost separately unless a verified conversion and matched economic outcome exist. Avoid attributing causal gains to the model.
- [ ] Rerun fixtures, compare Telegram and Mini App totals and verify a dashboard read is free. Checkpoint `feat: report comparable recommendation outcomes and costs`.

### E3. Optional owner-requested second opinion

**Files** — new `R/port/ReviewCritic`, `D/review/ReviewCritiqueService`, `L/OmniRouteCriticAdapter`, `S/JdbcReviewCritiqueRepository`, extend `R/port/LlmLedger`, `A/{DailyDigestConfig,WebReviewController}`, `D/render/CostReport`, `G/ReviewCommand`, `W/app.js`, new `SQL/065-review-critique.sql` if this option is selected.

- [ ] Add synthetic tests in new `T(digest)digest/review/ReviewCritiqueServiceTest` and `T(llm)llm/OmniRouteCriticAdapterTest`. Assert `automaticCalls shouldBe 0`, `callsAfterDoubleClick shouldBe 1`, `createdTrades shouldBe 0`. Test disabled route, budget exhaustion, invalid evidence and provider failure.
- [ ] Run `./gradlew :digest:test --tests '*ReviewCritiqueServiceTest' :llm:test --tests '*OmniRouteCriticAdapterTest' :app:test --tests '*WebReviewControllerTest' :telegram:test --tests '*ReviewCommandTest'`. Confirm no bounded owner-triggered critique exists.
- [ ] Only after selection, provide `critique(runId: Long, decisionId: String): CritiqueResult` for a saved eligible decision. Require a deliberate owner action and enabled configuration. Send only approved structured facts and decision enums. Reserve an independent metered task, deduplicate concurrent requests and validate each objection against the original evidence. Never retry automatically, mutate the original decision, issue a recommendation or enter order history.
- [ ] Rerun tests with a loopback fake. Show cost and provenance separately, including when both passes use the same configured model. Reopening the stored result is free. Checkpoint `feat: add opt-in evidence-bound review critique`.

## Acceptance and release record

- [x] For each slice run its focused red/green suite. For the final repair candidate require the 16 mapped cases plus the independent OFFICIAL price check. Record scenario results, not just totals. Check that the selected changes do not relax any validation or availability guard.
- [x] Run `git diff --check`, `RUN_BOOT_JAR_SMOKE=true ./gradlew --max-workers=2 :app:bootJar build test --rerun --continue`, `node --test app/src/test/js/*.test.cjs`, `npm --prefix ratings-browser ci --ignore-scripts` and `npm --prefix ratings-browser test`. Expect zero failures. Keep both live sandbox tests off. CI must also retain the release contract and boot migration smoke.
- [x] Check synthetic Telegram replies and signed Mini App requests at 375 and 1366 pixels. Include stale, empty, partial, denied, retry and reload states. Confirm no owner auth bypass and no broker, AI or order activity on archive reads.
- [x] Before an authorized rollout, rehearse upgrade from the prior schema with legacy JSON, verify backup restore and a compatible fallback image. Keep automatic sends paused during an incompatible rollback. Never erase accepted history or re-enable the vulnerable worker as a rollback shortcut.
- [ ] Record local commit, main integration, push, CI, immutable image, deployment, health/readiness and owner-visible smoke separately per the release checklist. Verify ratings overlay and scheduling. Test /status, /shadow status, /review latest, /evaluation, /income and the matching authenticated Mini App screens. Observe the next normal collection, delivery and weekly selection separately. A separately authorized paid review must validate cited evidence and ledger changes. No real sandbox order is needed to verify any repair.
- [x] Compare historical read-only reports for matching inputs under authorized local supervision. Count corrections, unresolved units and missing evidence separately. If no eligible history exists, mark the live comparison unverified. Keep all earlier archives immutable and record outstanding checks in HANDOFF.

The [release record](../../../HANDOFF.md) covers 0efa307. Historical comparison was limited to a single non-trading observation. Live BUY/SELL performance remains unverified.
