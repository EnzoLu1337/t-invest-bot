# Invest Bot handoff: 2026-12-15

## Resume here

Read `AGENTS.md` and `CLAUDE.md`. Check `git status --short --branch` and `git log -3 --oneline` before starting. The integration target is local `main`. Preserve unrelated working tree changes; do not stage `.superpowers/`, `.idea/`, personal config or secrets. A Git checkout does not include local credentials, runtime overrides or the owner's database.

The owner approved combining the period financial report with stage 6.1.5 daily reconstruction. The report is implemented and deployed locally. The owner has not yet supplied feedback from the new Telegram UI. Start with that feedback or review the remaining limitations below, not a rewrite. A manual check for the owner: `/income 01.12.2026 15.12.2026`, then «По бумагам» and a numbered ticker. Do not send real Telegram messages or request a new broker sync just to test.

## What changed

- Last committed foundations: `4bd7442` (account FIFO, verified unit changes, split-aware returns) and `651cd76` (historical dividend ownership). Design references: `docs/superpowers/specs/2026-12-14-plan-6-1-3-instrument-history-design.md` and `docs/superpowers/specs/2026-12-14-plan-6-1-4-dividend-ownership-design.md`. They predate the current report changes. Stage 1 scope: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.
- `/dividends`: compact monthly estimates, year-to-date cash, rolling 90 Moscow dates, recent credits, history and details. A reference close or creation time alone is not a payout revision. An early booked credit can suppress a duplicate forecast without proving ownership or a link. Legacy estimates stay separate from expected cash and the digest. Only the main dividend action may refresh the portfolio, reusing eligible snapshots under 15 minutes old and backing off for a minute after errors or partial refreshes.
- `/income`: reads saved data only. YTD by default, both dates inclusive in Moscow, custom `/income DD.MM.YYYY DD.MM.YYYY`, month/year presets, 30/90 days and all stored history. Includes account and currency summaries, payouts, expenses, taxes, fees, daily/monthly results, winners/losers and security details. `Период` reloads local data; other buttons page through the same bounded in-memory report using opaque callbacks. Buttons expire after 30 minutes or earlier on eviction/restart. `/portfolio` explicitly refreshes the portfolio.
- The seven stage 6.1.5 source and test files are `FinancialHistory.kt` and `SecurityHistory.kt` under `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/`, `FinancialHistoryTest.kt` in the matching test package, `IncomeAnalysis.kt` under `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/`, `IncomePage.kt` and `IncomeReport.kt` in the sibling `render/` package, and `IncomeReportTest.kt` in its test package. Tracked wiring and tests include `CorporateEventsConfig.kt`, `CorporateCalendarIntegrationTest.kt`, `CorporateCommand.kt`, `CommandRouter.kt`, `Navigation.kt` and `CommandRouterTest.kt`. Read the user-facing financial report section in `README.md` for current semantics.

## Accounting decisions and open coverage gaps

1. Net cash is signed executed dividends and coupons plus signed tax, tax corrections/refunds, broker fees, margin and service charges. It is not total investment profit or a tax declaration. No estimated second tax deduction. Never count dividend transfers twice. Account costs without reliable attribution stay outside individual security rankings.
2. Trading contribution = closing dirty value minus opening dirty value plus signed trade and principal cash. Separate the FIFO realized delta from the change in unrealized profit. Add net cash once. Exclude deposits and withdrawals. Percentage per instrument uses opening value plus purchases, not annualized return. Do not mix currencies. Use `Money`, `BigDecimal`, `Ratio` and Moscow dates.
3. Prefer checked snapshot boundaries without subsequent same-day activity. Legacy observations require a corroborated path; no flag backfill. Historical fallback uses stored same-board MOEX closes, with explicit limitations on unit changes, bond nominal and accrued interest. Never infer transfers from matching tickers or ISINs. Keep reconstructed values out of the existing TWR, digest archive and model inputs.
4. Local read-only verification exercised five periods. Daily and December-to-date results matched the independent change in account value minus signed external transfers. The December opening mark was recovered, not an observed exchange close. Annual cash reconciled, but annual total profit remained **incomplete** due to missing historical quotes, catalogue or movement evidence. The 30-day window lacked marks for an unsupported venue and an amortizing bond. Missing is not zero. Do not publish partial aggregates as complete or substitute a different venue's history.
5. Next candidates, subject to owner priorities: investigate missing price and instrument history, review legacy and bond boundaries, and verify Telegram usability. Later roadmap: 6.1.6 issuers/factors, 6.1.7 calendar and T+1, 6.2 analytical reporting and model role, then news, dialogue and ideas. Sandbox and live trading are later stages, not authorized here.

## Last verification and local environment

On 2026-12-15 the full run passed: 921 JVM tests and 23 browser tests, zero skips. Integration and packaged startup tests use disposable PostgreSQL. With Colima running on this Mac, dependencies cached and browser dependencies installed:

```sh
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
git diff --check && ./gradlew --offline :app:bootJar --console=plain && \
  RUN_BOOT_JAR_SMOKE=true ./gradlew --offline build test --rerun --console=plain && \
  npm --offline --prefix ratings-browser test
```

Run sequentially. Never rebuild module jars concurrently with `:app:test`. The final packaged libraries matched the verified module jars. The local `app` alone was updated; PostgreSQL and `ratings-browser` were not restarted. Last check: healthy, zero restarts, JAR SHA-256 `00623a69340fabb9f54bf7f81d0312c9d39f89ad64cf6ae02f1392f1bac00734`, rollback image `invest-bot:pre-financial-periods`. Recheck before relying on this snapshot.

The local development stack uses both Compose files (`docker-compose.yml`, `docker-compose.ratings.yml`), ratings and corporate events enabled, automatic digest off, manual OmniRoute enabled with a two-minute budget. Preserve actual runtime overrides and the read-only config mount. Do not dump Compose config, container environment or raw logs. No new database migration was required by the reports. No remote deployment is part of this handoff.
