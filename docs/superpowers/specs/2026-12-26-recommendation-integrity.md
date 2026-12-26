# Recommendation integrity and reporting requirements

Audit baseline `b3f49ca`, 26 December 2026. This is the acceptance contract for the
[implementation plan](../plans/2026-12-26-recommendation-integrity.md).
Only the baseline observations are historical. The remedies and sequencing are proposals.
The existing [review contract](../plans/2026-12-22-target-review-flow.md#acceptance-criteria)
and [evaluation rules](../plans/2026-12-20-stage-2-shadow-and-evaluation.md#evaluation-rules)
apply unless refined below.

## Reproduction manifest

The owner received `invest-b3f49ca-tests.patch` separately. The following cases
are sufficient to reconstruct the failing tests without the patch. Port each to
the owning test suite. A failing assertion must demonstrate the specific defect,
not a missing fixture, unavailable Docker or a compilation error. The audit used
a disposable copy, fake order submission and temporary PostgreSQL. It did not
exercise the frequency of model responses, a deployed account or live orders.

| ID | Audit test or equivalent | Observed on the baseline → required result | Task |
|---|---|---|---|
| 01 | `auditSandboxRoleAndPrice` | Publish an unblocked REVIEW BUY with trade terms today, one sandbox account and enabled fake executor. One fake submission → zero. Separately test an eligible OFFICIAL with 1,000 RUB reference, 1,000 RUB nominal, zero accrued interest. 1,000 POINT → block until proven, then 100 POINT. | A1, A2, A3 |
| 02 | `auditExpiredStatus` | Persist EXPIRED for an earlier trade with null quantity and average. PostgreSQL check violation → round-trip EXPIRED without a fill. | B1 |
| 03 | `auditInvalidatedStatus` | Same inputs with INVALIDATED. Check violation → round-trip INVALIDATED. | B1 |
| 04 | `auditConflictingActions` | WATCH plus blocked HOLD, one UID in one run. Duplicate key 23505 → keep both explanations and at most one lifecycle record. | B2 |
| 05 | `auditDifferentReturns` | Two BUYs, same run, each at 100, close at 110 and 90. Both show −10% → +10% and −10%, with the correct hits. | C1 |
| 06 | `auditDifferentExecutions` | Fill only the first of those two UIDs. Receipt counts [1,1] → [1,0]. | C1 |
| 07 | `auditEvidence` | Same date, ordinal 4 and F1 reused by REVIEW and OFFICIAL. Review displays the official 9,876.54 RUB → its own 1,234.50 RUB. | C1 |
| 08 | `auditWeekend` | Reference 1 Dec 2026, four days to Saturday, common closes Friday and Monday. Monday report still pending → endpoint 7 Dec, Sunday pending. | C2 |
| 09 | `auditCutoff` | Two-day horizon from 1 Dec, bars already stored for 3 Dec. A report through 2 Dec uses 3 Dec → pending with no endpoint. | C2 |
| 10 | `auditBondUnits` | Reference 1,000 RUB, 1,000 RUB nominal, 100% close, zero accrued interest. −90% → 0% with evidence, otherwise explicitly insufficient. | C3 |
| 11 | `auditForeignDeposit` | Executed deposits of 1,000 RUB and USD 10, total 2,000 RUB 365 days later. +100% XIRR → unavailable without a verified equivalent for the transfer. No assumed FX rate. | D1 |
| 12 | `auditMissingPastPosition` | Early cash deposit, missing purchase, unchanged holdings first observed 2 and 3 June, 27 May closes 100→110. Spurious +10 and complete → HISTORY, no ranking or complete total. | D1 |
| 13 | `auditIncomeAccount` | Choosing Main also returns Main 2 → return only the selected account. | D2 |
| 14 | `auditIncomeSecurity` | One full security plus one HISTORY gap on an incomplete account. Complete filter returns none → only the full row. | D2 |
| 15 | JS cooldown after portfolio sync | Market POST returns FAILED, latest GET is an older portfolio SUCCESS. False market success → show cooldown, no polling or reload. | D3 |
| 16 | JS polling timeout | Market request still RUNNING after the polling window. Green success → pending with a way to recheck the same job. | D3 |

**Test adjustments.** Case 01 needs two independent assertions because rejecting REVIEW masks
the price bug. Case 04 originally inserted both raw rows. Exercise the service producing the
archive as well as storage rejection of malformed inputs. For case 10 supply nominal evidence
explicitly. Extend case 11 with cancellation and withdrawal controls. Replace wall-clock fixtures
with one controlled Moscow day for run creation, persisted finish times and the worker.
The JS audit extracted one function from source. Test the exported controller when the module moves.

## Regression suite map

| Cases | Project test suites |
|---|---|
| 01 and independent OFFICIAL bond input | `OfficialShadowOrderServiceTest`, `ShadowOrderServiceTest`, `ShadowOrderBondTest`, `TinvestSandboxTradingTest` |
| 02–04 | `PortfolioReviewIntegrationTest`, `JdbcDigestRunStoreTest`, `BondWatchTest` |
| 05–10 | `RecommendationEvaluationReportTest`, `JdbcDigestRunStoreTest`, `ShadowOrderRepositoryTest` |
| 11–12 | `PortfolioAnalysisTest`, `FinancialHistoryTest`, `OperationLedgerTest` |
| 13–14 | `WebReportControllerTest`, `IncomeReportTest`, `income-range.test.cjs` |
| 15–16 | `refresh.test.cjs`, `web-races.test.cjs`, `WebRefreshControllerTest`, `ReleaseContractTest` |

The repository tests separate submission authority from unit conversion. The
overlap case checks both the normal resolver and atomic failure on malformed
input. These are synthetic acceptance checks. They do not measure incidence
in the owner's history.

## Invariants

- The real broker remains read-only. Only a confirmed, delivered OFFICIAL recommendation can
  authorize automatic sandbox submission. A REVIEW cannot create, replace, trigger, cancel or
  close an official submission by changing the shared history. Continue reconciliation of
  existing planned sandbox orders even when new submissions are blocked.
- A recommendation is identified by issuing run and local instrument UID. The account is a
  separate binding. A fact ID, ticker, ordinal or alias is local to its issuing context.
  Ambiguous references fail closed. No owner identifiers enter provider payloads or client URLs.
- Compare like units at the relevant time. Keep dirty RUB per piece, clean RUB per piece,
  quoted percentage and execution receipts distinct. Unknown is never zero. No retroactive
  assignment of a present-day nominal, FX rate, close, account or model to an older run.
- Persist history atomically with the issue. Keep sent archives and the original evaluation
  inputs immutable. Rebuild derived views on read. Preserve prior digests, including old JSON
  schemas, and disclose unavailable evidence. A failed migration or publication cannot send.
- Use calendar horizons, the first comparable common close through the reporting cutoff and
  signed BUY/SELL performance. Separate forecast, trigger, simulated fill and observed outcomes.
  A watch, hold, blocked decision, expired signal or successful HTTP response is not a fill.
- Keep owner-only Telegram and Mini App behavior aligned. Give the owner the reason,
  affected scope and possible next action. Reopening stored evidence never spends an AI call.

## Additional findings and product requests

The following came from source inspection or product review. Verify the current behavior before
changing it. Each item has a deliverable in the plan.

| Owner outcome | Required behavior | Task |
|---|---|---|
| Check a proposed trade | Preserve account, ticker, lots and price. An expired binding cannot silently select another account. | D4 |
| Explain a partial result | Keep known subtotal, independently verified snapshot change and complete total separate. Show specific gaps and a verified alternative interval if available. | D2 |
| Know what was checked | Keep the last rating attempt, success, coverage and failure reason through restarts. Explain market and news availability independently of the model stage. | D5, D6 |
| Understand cost | Distinguish zero, partial and unknown price. Separate review requests, successful transport, valid output and realized results. | D6, E2 |
| Navigate the bot | Put explanations alongside the source issue, preserve /why and evaluation deep links. Make dividend history meaningful, keep filters and reveal remaining entries. | D7 |
| Maintain the project | Run JS checks in CI, split changed UI units along their test boundaries and preserve dated handoff history. | D3, D7 |
| See what changed | Show a comparison with the previous comparable successful review and the lifecycle of the specific idea. No automatic replay. | E1 |
| Judge model value | Compare horizons, model and prompt versions, benchmark and unchanged-portfolio baseline, drawdown, costs and sample sizes with coverage. | E2 |
| Request a second opinion | Optional owner-initiated, metered, independently validated critique. No implicit paid call or trading authority. | E3 |

## Scope boundary

A–D address integrity, clarity and release coverage. E is a separate product backlog after
the measured outputs are reliable. No new provider, automatic retry, production trading,
write-enabled live test, permanent data repair, automatic resubmission or live reconfiguration
is part of this design. Changing the running deployment is a separate action.
