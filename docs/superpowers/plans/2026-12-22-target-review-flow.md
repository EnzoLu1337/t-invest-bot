# Target Portfolio Review Flow Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build one read-only portfolio-review flow that combines fresh stored portfolio state, market and news checks, locally screened new instruments, evidence-bound model ranking, and a direct local `/check` handoff.

**Architecture:** Keep portfolio calculations, market checks, candidate admission, trade sizing, and evidence validation deterministic and local. Add a `REVIEW` run mode alongside the existing official digest so an owner-triggered review can be persisted and tracked without occupying the official digest slot. The model receives only a bounded structured projection containing verified research facts and candidate evidence, then returns ranked BUY, SELL, REBALANCE, REPLACE, WATCH, and HOLD decisions that pass the existing validator and local admission checks.

**Tech Stack:** Kotlin, Spring Boot, Spring AI structured chat completions, PostgreSQL, Liquibase, Telegram Bot API, authenticated Mini App HTTP endpoints, JUnit Jupiter, Kotest assertions, Gradle.

**Spec:** `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md` and `docs/superpowers/plans/2026-12-21-current-roadmap.md`

## Current implementation checkpoint

Commit `e9cd1a8` implements the first owner-triggered review slice. It includes the
persisted `REVIEW` role, structured action validation, bounded research and candidate
projection, `PortfolioReviewService` with cached-input retry, Telegram `/review`, the
authenticated Mini App Review tab, and release documentation. The production broker
boundary remains read-only. Review archives now include a durable report projection and
the service/store readers restore `latest` and `read(runId)` after process restart. The
admitted candidate cards now carry bounded local attributes for asset class, issuer,
sector, valuation, liquidity, fee, duration, rating and maturity when available. Validated
review actions now also enter the existing recommendation archive as explicitly blocked
local drafts. BUY and SELL still wait for local sizing and quote checks, while REPLACE
produces linked outgoing and incoming blocked drafts through the durable report. The
remaining items in this plan cover broader research evidence, richer action semantics,
and final release gates.

The shared Gradle test convention automatically selects the local Colima socket when it
exists, so Testcontainers-backed verification uses the ordinary `./gradlew` commands.

## Global Constraints

- Production broker access remains read-only. No task adds an order-placement or order-cancellation path.
- External providers receive only bounded structured facts, candidate evidence, and fixed research metadata. Raw broker payloads, Telegram text, URLs, account identifiers, and unverified news text stay local.
- The current `config/policy.yaml` remains explicit about `DRAFT` versus approved policy. Recommendations under `DRAFT` must display that limitation.
- Every behavior change starts with a failing unit or integration test and ends with the narrowest applicable Gradle test command.
- Use synthetic accounts, instruments, news, candidate screens, and disposable PostgreSQL fixtures. Never print `.env`, tokens, raw logs, account identifiers, or personal portfolio data.
- Keep unrelated changes and `.superpowers/` untouched. Do not deploy until the owner explicitly asks for deployment after implementation and verification.
- Technical plan and code remain in English. Telegram and Mini App user-facing text remains Russian.

## Current Gaps This Plan Closes

- `/news`, `/ideas`, `/digest`, and `/check` are separate workflows with no single review run.
- News research is not represented in the model request as structured recommendation evidence.
- New instruments enter the recommendation request only after manual watchlist promotion and same-day research.
- `IdeaTheses` can only say `WATCH` or `DEFER`, while digest trades are biased toward instruments already present in the portfolio.
- Candidate evidence is too thin for share and fund explanations because the request lacks screen reasons, sector, quality, fee, and tracking facts.
- The prompt permits SELL only with `LIMIT_EXCESS`, which excludes thesis failure, replacement, risk reduction, and rebalance decisions.
- Manual preview recommendations are not persisted as recommendation history.
- A single validation failure consumes the attempt without a repair or retry path.

## File Map

- Create `domain/src/main/kotlin/ru/enzolu/invest/domain/review/PortfolioReview.kt` for review request, run state, candidate scope, decision action, and structured research evidence types.
- Modify `domain/src/main/kotlin/ru/enzolu/invest/domain/digest/DigestRun.kt` and `domain/src/main/kotlin/ru/enzolu/invest/domain/port/DigestRunStore.kt` to support the persisted `REVIEW` role and run kind.
- Modify `storage/src/main/resources/db/changelog/db.changelog-master.yaml` and create `storage/src/main/resources/db/changelog/changes/059-review-run.sql` to permit review runs while keeping the official-per-day index unchanged.
- Modify `storage/src/main/kotlin/ru/enzolu/invest/storage/digest/JdbcDigestRunStore.kt` and `storage/src/main/kotlin/ru/enzolu/invest/storage/JdbcRecommendationHistory.kt` so delivered review recommendations participate in history and evaluation without becoming official digest observations.
- Create `digest/src/main/kotlin/ru/enzolu/invest/digest/review/PortfolioReviewService.kt` to orchestrate fresh snapshot admission, bounded research, candidate selection, model invocation, local validation, persistence, and report creation.
- Create `digest/src/main/kotlin/ru/enzolu/invest/digest/review/ReviewCandidateBuilder.kt` to build held, watched, and newly screened candidates with per-account bindings and complete evidence bundles.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/facts/DigestInput.kt`, `digest/src/main/kotlin/ru/enzolu/invest/digest/render/ShareIdeas.kt`, and `digest/src/main/kotlin/ru/enzolu/invest/digest/render/ResearchCommand.kt` to expose verified research facts and candidate evidence to the review service.
- Modify `domain/src/main/kotlin/ru/enzolu/invest/domain/digest/DecisionSet.kt`, `llm/src/main/kotlin/ru/enzolu/invest/llm/DecisionJson.kt`, `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/DecisionValidator.kt`, `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/CandidateBuyAdmission.kt`, and `llm/src/main/resources/digest/digest-decisions-v8.txt` and `.schema.json` to support explicit action semantics and structured news facts.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/DigestTrades.kt` and `digest/src/main/kotlin/ru/enzolu/invest/digest/render/DailyDigestRenderer.kt` to render action cards, block reasons, evidence, and local-check handoffs consistently for official digest and review runs.
- Create `telegram/src/main/kotlin/ru/enzolu/invest/telegram/ReviewCommand.kt`, then modify `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt` and `telegram/src/main/kotlin/ru/enzolu/invest/telegram/Navigation.kt` to expose `/review` and callbacks that open `/check` with the locally resolved proposal.
- Create `app/src/main/kotlin/ru/enzolu/invest/config/WebReviewController.kt` and modify `app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt`, `app/src/main/resources/static/web/index.html`, and `app/src/main/resources/static/web/app.js` to make the review report the primary specialized workflow in the Mini App.
- Update `README.md`, `docs/policy.md`, `docs/release-checklist.md`, and `HANDOFF.md` with the new flow, read-only boundary, evidence states, limits, and rollout evidence.

## Task 1: Persist a Separate Owner-Triggered Review Run

**Files:**
- Modify `domain/src/main/kotlin/ru/enzolu/invest/domain/digest/DigestRun.kt`.
- Modify `domain/src/main/kotlin/ru/enzolu/invest/domain/port/DigestRunStore.kt`.
- Create `storage/src/main/resources/db/changelog/changes/059-review-run.sql`.
- Modify `storage/src/main/resources/db/changelog/db.changelog-master.yaml`.
- Modify `storage/src/main/kotlin/ru/enzolu/invest/storage/digest/JdbcDigestRunStore.kt`.
- Modify `storage/src/main/kotlin/ru/enzolu/invest/storage/JdbcRecommendationHistory.kt`.
- Test `storage/src/test/kotlin/ru/enzolu/invest/storage/JdbcDigestRunStoreTest.kt` and `app/src/test/kotlin/ru/enzolu/invest/DailyDigestIntegrationTest.kt`.

**Interfaces:**
- Produce `DigestRole.REVIEW` and `DigestRunKind.REVIEW`.
- Preserve the existing `OFFICIAL` unique-per-date index and preview replay behavior.
- A delivered `REVIEW` archive may stage recommendations and trade lifecycle records. It must not create official headline observations or consume the official digest slot.

- [x] **Step 1: Write failing persistence tests.** Add tests that start two review runs on one Moscow date, deliver both, and assert both are accepted. Add a test that an official run and a review run coexist. Add a test that review recommendations appear in `RecommendationHistory.issued`, while `ObservationHistory` ignores review watch entries.
- [x] **Step 2: Run the focused storage tests and verify failure.** Run `./gradlew :storage:test --tests '*JdbcDigestRunStoreTest' --offline --no-daemon`. Expected failure is the missing enum/database support for `REVIEW`.
- [x] **Step 3: Add the domain enums and Liquibase check changes.** Extend the Kotlin enums, update the `digest_run.kind` and `digest_run.role` checks, and leave the official partial unique index unchanged.
- [x] **Step 4: Update JDBC staging and history queries.** Treat `OFFICIAL` and `REVIEW` as recommendation-bearing delivered runs. Keep official-only filters for `digest_observation`, official research replay, and official digest delivery rules.
- [x] **Step 5: Run focused tests and the digest integration slice.** Run the storage tests above plus `./gradlew :app:test --tests '*DailyDigestIntegrationTest' --offline --no-daemon`. Expected result is PASS.
- [x] **Step 6: Commit the persistence boundary.** Use `git add` with only the domain, Liquibase, storage, and test paths above and commit `feat: add persisted portfolio review runs`.

## Task 2: Define the Review Contract and Evidence Model

**Files:**
- Create `domain/src/main/kotlin/ru/enzolu/invest/domain/review/PortfolioReview.kt`.
- Modify `domain/src/main/kotlin/ru/enzolu/invest/domain/digest/DecisionSet.kt`.
- Test `domain/src/test/kotlin/ru/enzolu/invest/domain/review/PortfolioReviewTest.kt` and `llm/src/test/kotlin/ru/enzolu/invest/llm/DecisionJsonTest.kt`.

**Interfaces:**
- Define `ReviewRequest` with `capturedAt`, selected account refs, `includeMarketNews`, `includeCandidates`, `candidateLimit`, and `maxRecommendations`.
- Define `ReviewAction` with `HOLD`, `BUY`, `SELL`, `REBALANCE`, `REPLACE`, and `WATCH`.
- Define `ReviewEvidence` with stable local ID, source kind, date, account ref, instrument ref, metric, value, and verification state. It must be serializable without raw text or URLs.
- Extend the decision result with `action` and optional `replacementInstrumentRef` while retaining backward-compatible digest rendering for existing `TradeIdea` records.

- [x] **Step 1: Write failing contract tests.** Verify that a review request rejects negative limits, that review evidence requires a date and source, and that a replacement links one outgoing and one incoming instrument within the same account scope.
- [x] **Step 2: Run the domain and LLM tests to confirm failure.** Run `./gradlew :domain:test :llm:test --tests '*DecisionJson*' --offline --no-daemon`.
- [x] **Step 3: Implement immutable review types and JSON projection.** Keep facts typed and bounded. Do not add free-form article text to the provider payload.
- [x] **Step 4: Add schema round-trip tests.** Encode and decode HOLD, BUY, SELL, REBALANCE, REPLACE, and WATCH decisions with evidence and assert unknown fields are rejected.
- [x] **Step 5: Run the focused tests and commit.** Commit `feat: define structured portfolio review contract`.

## Task 3: Build a Complete Candidate and Research Input Locally

**Files:**
- Create `digest/src/main/kotlin/ru/enzolu/invest/digest/review/ReviewCandidateBuilder.kt`.
- Create `digest/src/main/kotlin/ru/enzolu/invest/digest/review/ReviewResearch.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/facts/DigestInput.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/render/ShareIdeas.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/render/ResearchCommand.kt`.
- Test `digest/src/test/kotlin/ru/enzolu/invest/digest/review/ReviewCandidateBuilderTest.kt`, `digest/src/test/kotlin/ru/enzolu/invest/digest/review/ReviewResearchTest.kt`, and `app/src/test/kotlin/ru/enzolu/invest/ShareIdeasTest.kt`.

**Interfaces:**
- `ReviewCandidateBuilder.build(request: ReviewRequest, input: DigestInput): List<ReviewCandidate>` returns held positions, watched candidates, and newly screened candidates with one account binding each.
- `ReviewResearch.collect(request: ReviewRequest, input: DigestInput): ReviewResearchBundle` returns verified market events, verified macro changes, candidate screen reasons, issuer metrics, liquidity, fees, tracking metrics, and explicit coverage gaps.
- Every candidate receives an evidence bundle sufficient for local admission. A screen score alone cannot become a BUY.

- [x] **Step 1: Add failing candidate tests.** Cover a held instrument, a watched outside instrument, a newly screened outside instrument, two eligible accounts, stale research, missing quote, and an excluded instrument. Assert that each candidate has the correct account and evidence scope.
- [x] **Step 2: Add failing research tests.** Cover verified market events, conflicting publications, unavailable feeds, stale data, and a news result with no confirmed metric. Assert that only verified structured facts are promoted to the review bundle.
- [x] **Step 3: Implement local candidate construction.** Reuse `ShareIdeas` screen stores and `CandidateBuyAdmission`, but remove the current requirement that every outside instrument was manually watched first. Respect the policy universe, exclusions, liquidity, qualification status, rating, and per-account pro forma.
- [x] **Step 4: Expand candidate evidence.** For shares include screen reasons, P/E, profit/FCF status, sector, liquidity, dividend facts, and recent verified events. For funds include fee, tracking, turnover, focus, and price facts. For bonds include issue yield, curve yield, dirty price, rating, duration, and schedule state. Missing provider metrics are carried as explicit `UNAVAILABLE` attributes.
- [x] **Step 5: Add coverage states.** A candidate with incomplete evidence remains `WATCH` or `UNAVAILABLE`, never BUY. A failed news source is recorded as a gap and cannot be interpreted as no news.
- [x] **Step 6: Run focused digest tests and commit.** Covered by implementation commit `9a4c465`.

## Task 4: Make the Model Decision Contract Match Portfolio Work

**Files:**
- Modify `llm/src/main/resources/digest/digest-decisions-v8.txt` and `llm/src/main/resources/digest/digest-decisions-v8.schema.json`.
- Modify `llm/src/main/kotlin/ru/enzolu/invest/llm/DecisionJson.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/DecisionValidator.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/CandidateBuyAdmission.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/decision/DigestTrades.kt`.
- Test `digest/src/test/kotlin/ru/enzolu/invest/digest/decision/DecisionValidatorTest.kt`, `digest/src/test/kotlin/ru/enzolu/invest/digest/decision/CandidateBuyAdmissionTest.kt`, and `llm/src/test/kotlin/ru/enzolu/invest/llm/OmniRouteDecisionAdapterTest.kt`.

**Interfaces:**
- The prompt must distinguish held instruments from admitted outside candidates.
- SELL must accept a supported thesis failure, risk, policy, concentration, or replacement reason with instrument-scoped evidence. `LIMIT_EXCESS` remains required only for a limit-excess rationale.
- REPLACE must cite both the outgoing and incoming instruments and include a local candidate binding for the incoming BUY.
- The model may rank decisions, but local code resolves prices, lot sizes, budgets, policy limits, account choice, and execution conditions.

- [x] **Step 1: Add failing validator tests.** Reproduce the current rejection of a valid replacement, a supported SELL without `LIMIT_EXCESS`, and a BUY for a locally admitted outside candidate. Add a negative test for an uncited or cross-account replacement.
- [x] **Step 2: Update the schema and prompt.** Replace “по имеющимся бумагам” with explicit held/outside-candidate wording. Document the allowed action semantics, evidence rules, and the fact that structured news facts may support a thesis but do not prove causation.
- [x] **Step 3: Extend `DecisionJson` and validation.** Serialize the new fields, enforce strict object keys, account scope, instrument scope, evidence count, Russian prose, and candidate bindings.
- [x] **Step 4: Adapt local trade assessment.** Convert BUY/SELL into existing `RecommendationDraft` and add a replacement relation to the archive. Keep blocked reasons explicit and leave previous active recommendations intact when a new decision is rejected.
- [x] **Step 5: Run all LLM and digest decision tests.** Run `./gradlew :llm:test :digest:test --tests '*DecisionValidatorTest' --tests '*CandidateBuyAdmissionTest' --offline --no-daemon`.
- [x] **Step 6: Commit the contract change.** Covered by implementation commit `9a4c465`.

## Task 5: Add the Orchestrated Review Service

**Files:**
- Create `digest/src/main/kotlin/ru/enzolu/invest/digest/review/PortfolioReviewService.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/run/DigestRunner.kt` only where shared preparation and archive delivery are required.
- Modify `app/src/main/kotlin/ru/enzolu/invest/config/DailyDigestConfig.kt` and `app/src/main/kotlin/ru/enzolu/invest/config/DigestConfig.kt`.
- Test `digest/src/test/kotlin/ru/enzolu/invest/digest/review/PortfolioReviewServiceTest.kt` and `app/src/test/kotlin/ru/enzolu/invest/PortfolioReviewIntegrationTest.kt`.

**Interfaces:**
- `PortfolioReviewService.start(request: ReviewRequest): ReviewStartResult` acquires the existing admission lock, creates a `REVIEW` run, reuses the latest eligible snapshot, optionally performs bounded research and candidate screening, invokes the structured model once, validates locally, persists the archive, and returns a report handle.
- `PortfolioReviewService.read(runId: Long): PortfolioReviewReport` returns status, coverage, decisions, evidence, and blocked reasons.
- `PortfolioReviewService.retry(runId: Long): ReviewStartResult` reuses the same facts and research when possible, records a new model attempt, and never bypasses the daily AI ledger.

- [x] **Step 1: Add failing orchestration tests.** Cover fresh data, stale data, research disabled, candidate screening failure, model validation failure, provider failure, retry with cached evidence, and successful persistence.
- [x] **Step 2: Implement admission and deterministic preparation.** Require a fresh complete portfolio snapshot or return `INCOMPLETE` with explicit missing inputs. Do not call the model when local evidence is insufficient.
- [x] **Step 3: Add bounded research and candidate screening.** Use the existing research budget and AI ledger. Make every partial source visible in the report.
- [x] **Step 4: Invoke the model through the existing `DecisionPort`.** Pass the expanded structured request, capture rejected raw output for `/digest debug`-style diagnostics, and keep deterministic calculations available on every failure.
- [x] **Step 5: Persist and expose the review archive.** Save decisions, evidence, candidate bindings, coverage, model status, prompt version, and retry metadata. Review runs must not alter official digest delivery or headline history.
- [x] **Step 6: Run the integration tests with disposable PostgreSQL.** Use the repository Testcontainers command with the configured Colima socket when available. Expected result is a persisted review with no broker write calls.
- [x] **Step 7: Commit the orchestrator.** Covered by implementation commit `9a4c465`.

## Task 6: Close the Review-to-Check Loop

**Files:**
- Create `telegram/src/main/kotlin/ru/enzolu/invest/telegram/ReviewCommand.kt`.
- Modify `telegram/src/main/kotlin/ru/enzolu/invest/telegram/CommandRouter.kt` and `telegram/src/main/kotlin/ru/enzolu/invest/telegram/Navigation.kt`.
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/render/DailyDigestRenderer.kt`.
- Test `telegram/src/test/kotlin/ru/enzolu/invest/telegram/ReviewCommandTest.kt`, `telegram/src/test/kotlin/ru/enzolu/invest/telegram/CommandRouterTest.kt`, and `digest/src/test/kotlin/ru/enzolu/invest/digest/render/DailyDigestRendererTest.kt`.

**Interfaces:**
- Add `/review` with optional bounded arguments `news`, `candidates`, `account A1`, and `days N`. Free-form provider queries remain disabled until a separate reviewed search contract exists.
- Render a review card with action, instrument, account, thesis, valuation, counterargument, uncertainty, evidence status, coverage gaps, proposed lots, budget, and a `Проверить` callback.
- The callback must invoke the existing read-only check path using the locally resolved account, UID, lot size, and price. It must never accept a model-supplied raw broker identifier or place an order.

- [x] **Step 1: Add failing command tests.** Verify `/review` starts a review, invalid arguments return usage, repeated requests return the current run, and a failed review exposes deterministic limitations.
- [x] **Step 2: Add failing callback tests.** Verify a recommendation callback opens the correct `/check` request and rejects expired, blocked, or cross-account proposals.
- [x] **Step 3: Implement Telegram rendering and callbacks.** Keep `/digest` as the evening report and make `/review` the explicit on-demand analysis command.
- [x] **Step 4: Run focused Telegram and renderer tests and commit.** Covered by implementation commit `9a4c465`.

## Task 7: Make the Mini App the Primary Specialized Surface

**Files:**
- Create `app/src/main/kotlin/ru/enzolu/invest/config/WebReviewController.kt`.
- Modify `app/src/main/kotlin/ru/enzolu/invest/config/WebAppConfig.kt` and `app/src/main/kotlin/ru/enzolu/invest/config/WebReportController.kt`.
- Modify `app/src/main/resources/static/web/index.html` and `app/src/main/resources/static/web/app.js`.
- Test `app/src/test/kotlin/ru/enzolu/invest/WebReviewControllerTest.kt` and the existing static JavaScript tests.

**Interfaces:**
- `POST /api/web/review` starts an owner-authenticated review and returns `QUEUED` or `RUNNING` with a run ID.
- `GET /api/web/review/{id}` returns `RUNNING`, `SUCCESS`, `PARTIAL`, `FAILED`, or `UNAVAILABLE` with bounded report data.
- `POST /api/web/review/{id}/check/{decisionId}` returns the existing read-only check result with `submitted=false`.
- The UI displays coverage and source freshness before recommendations, separates current-position actions from new-candidate actions, and provides an explicit `Проверить` control.

- [x] **Step 1: Add failing authenticated controller tests.** Verify missing Telegram init data returns 401, valid owner auth can start and read a review, and all mutation-looking endpoints remain read-only.
- [x] **Step 2: Implement the bounded endpoints.** Reuse the service from Task 5 and return canonical source metadata without raw provider payloads.
- [x] **Step 3: Implement the Mini App review tab.** Add progress polling, coverage warnings, recommendation cards, evidence expansion, and the check handoff. Do not duplicate portfolio or market calculations in JavaScript.
- [x] **Step 4: Run controller, static, and authenticated route tests and commit.** Covered by implementation commit `9a4c465`.

## Task 8: Add Validation Recovery and Operational Controls

**Files:**
- Modify `digest/src/main/kotlin/ru/enzolu/invest/digest/run/DigestModelDiagnostics.kt` and `DigestRunner.kt`.
- Modify `llm/src/main/kotlin/ru/enzolu/invest/llm/OmniRouteDecisionAdapter.kt` only if a retry needs a separate request budget marker.
- Modify `app/src/main/kotlin/ru/enzolu/invest/config/OperationalStatus.kt` and the cost ledger wiring.
- Test `digest/src/test/kotlin/ru/enzolu/invest/digest/run/DigestRunnerTest.kt`, `digest/src/test/kotlin/ru/enzolu/invest/digest/run/DigestModelDiagnosticsTest.kt`, and `app/src/test/kotlin/ru/enzolu/invest/OperationalStatusTest.kt`.

**Interfaces:**
- A review validation failure is visible as `VALIDATION_FAILED`, retains the raw response for owner-only diagnostics, and can be retried against the same structured evidence without rebuilding the portfolio or re-running research.
- Retry attempts reserve a new ledger entry and respect `LLM_MAX_CALLS_PER_DAY`; cached deterministic reads remain free.
- The operational report exposes the latest review state, evidence coverage, model attempts, and remaining budget.

- [x] **Step 1: Add failing retry tests.** Verify a rejected response can be inspected once, retried with the same evidence, and cannot exceed the daily ledger or create duplicate recommendation history. Service tests cover cached evidence and duplicate-success protection, while `OmniRouteDecisionAdapterTest` covers the shared ledger admission at the provider boundary.
- [x] **Step 2: Implement retry state and diagnostics.** Keep the existing six-hour, owner-only, escaped diagnostic retention and add a review run ID to the local status only.
- [x] **Step 3: Add status and cost reporting.** Show whether a review is queued, running, partial, successful, or blocked by budget/data.
- [x] **Step 4: Run focused tests and commit.** Covered by implementation commit `9a4c465`.

## Task 9: Document and Verify the End-to-End Flow

**Files:**
- Modify `README.md`.
- Modify `docs/policy.md`.
- Modify `docs/release-checklist.md`.
- Modify `HANDOFF.md`.
- Test with the full project build and synthetic integration fixtures.

**Target user flow:**

```text
Mini App → Review → fresh data and research → recommendations → evidence → Check
Telegram fallback → /review → recommendation card → /check
Evening automation → /digest → deterministic digest plus optional commentary
```

- [x] **Step 1: Document the user flow.** Explain that the Mini App is the primary surface for review, while `/portfolio`, `/market`, and `/position` remain supporting read paths. Document all coverage states, stale-data behavior, AI limits, and the fact that no order is submitted.
- [x] **Step 2: Add the release acceptance checklist.** Verify new-candidate recommendations, replacement decisions, sell rationale, news gaps, invalid model output, retry, `/check` handoff, and official digest isolation.
- [x] **Step 3: Run the full verification suite.** Local Colima build, JavaScript and shell syntax checks, release Compose validation, CI run `51329024006`, and the authorized public release smoke all passed.
- [x] **Step 4: Update `HANDOFF.md`.** Record commits, CI run, image digest, database backup, smoke output, and any known limitations. Keep production broker mode read-only.
- [x] **Step 5: Commit documentation separately.** Covered by documentation commit `8c4bcfc`.

## Rollout Order

1. Ship the persisted `REVIEW` role and contract behind disabled endpoints.
2. Ship local research and candidate evidence without enabling model recommendations.
3. Ship the expanded prompt, validator, and local admission with synthetic fixtures only.
4. Enable `/review` for the owner in Telegram and verify read-only `/check` handoffs.
5. Enable the Mini App review tab and verify authenticated routes.
6. Run one owner-controlled review with AI enabled, inspect `/cost`, inspect diagnostics if needed, and compare every recommendation with local evidence.
   - On 2026-12-23 the deployed smoke reached `/review`, but returned `BLOCKED` with `UNAVAILABLE` coverage because verified portfolio/market/news inputs were unavailable. The safe blocking path is verified. A successful AI recommendation run remains pending fresh verified inputs.
7. Keep automatic evening digest behavior unchanged until the review flow has passed at least one full evaluation cycle.
8. Deploy only after CI, database backup, health, readiness, and Mini App smoke checks pass.

## Acceptance Criteria

- One owner-triggered review combines fresh local data, bounded market/news checks, current holdings, watched instruments, and newly screened eligible candidates.
- The provider never receives raw news, URLs, broker account IDs, Telegram text, or unverified claims.
- New-candidate BUY decisions require exact identity, per-account binding, current price, complete profile, valuation/support evidence, and successful local pro forma.
- SELL and REPLACE decisions can be supported by policy, risk, thesis, concentration, or replacement evidence. A limit breach remains one supported reason rather than the only reason.
- Incomplete research produces explicit `PARTIAL` or `UNAVAILABLE` coverage and cannot be interpreted as “no news” or “safe to buy”.
- Every accepted recommendation has evidence, counterargument, uncertainty, local sizing, and a direct read-only `/check` handoff.
- Review runs are persisted and evaluated without occupying the official digest slot.
- Validation failures are inspectable and retryable within the AI ledger.
- No production broker write path exists after the rollout.
