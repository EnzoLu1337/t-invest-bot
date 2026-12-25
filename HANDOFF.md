# Invest Bot handoff: 2026-12-26

## Scheduled digest follow-up and owner review diagnosis

Read-only checks on revision `91df612` confirmed the 19:05 MSK collection and
19:15 official delivery with validated model commentary. The sync reported 62 bars
and zero warnings, but index history stopped on December 24. Scheduled rating
lookups failed. The December 25 review at 23:18 had PARTIAL coverage and reached
the model. Local validation rejected the decoded response. The UNAVAILABLE
research warnings match December 23. The archive lacks the failed validation rule.

The [implementation plan](docs/superpowers/plans/2026-12-26-review-income-and-data-quality.md)
was implemented on `fix/review-income-data-quality` from `3d81afe`.
Commit `7586fd6` was fast-forwarded to main and pushed. [CI run 51852649886](https://github.com/EnzoLu1337/t-invest-bot/actions/runs/51852649886)
passed JVM verification, the release contract and container publication.
Review and status now share bounded validation diagnostics and run-bound eligibility.
Income separates signed margin, explicit gaps, component totals and whole-account
snapshot results. The weekly worker exposes its outcome. Exchange, FX and rating checks
report data quality separately. Explanations use one fully sent official issue.

Independent review findings were corrected and covered with regression tests.
The full offline build with boot jar smoke passed (1574 passed, two opt-in live sandbox
tests skipped). A loopback model verified a partial rejection and a metered manual retry
with identical input, persisted reload and an independent scheduled delivery using fakes.
All 32 Node tests, browser fixtures at 375 and 1366 pixels, script syntax and diff checks passed.

### Release verification on December 26 (Moscow)

The owner authorized deployment. The verified backup and rollback script are in
`/var/backups/invest/release-7586fd6-20261225-214733/` on the VM. The previous app
and browser images remain available. Deployed the isolated ratings browser first,
then app revision `7586fd6` with the immutable image
`ghcr.io/enzolu1337/t-invest-bot@sha256:4e92678234730140778cf988185a9618525988f4309e924787d3f9d37d12e757`.
The host deploy overlay now pins the image and its matching container setting.
The environment file is unchanged. Check this pin on the next release.

PostgreSQL kept its container. Liquibase applied zero new changesets (60 recorded).
Health, readiness, external static asset hashes, HTTP 401 on unauthenticated owner
routes and the public Chrome sign-in shell at 375 and 1366 pixels passed.
The collection cron remained 19:05 MSK on weekdays. Production access remains
read-only. Existing sandbox automation is enabled. No sandbox submissions, new
model calls or pending deliveries were observed during the rollout.

Startup market sync saved 62 bars with zero warnings. All twelve tracked indices
have December 25 closes. Three rating lookups failed. The isolated browser passed
26 tests plus sandbox and TLS checks. A separate synthetic lookup returned
`503 SEARCH_FAILED`. A public search using a test identifier returned HTTP 200
with one application error. The reasons for the three real failures remain unverified.

The rollout itself did not trigger a private Telegram command or paid retry.
Earlier missing source data and validation reasons were not reconstructed.

### Owner-authorized AI review on December 26

After Moscow midnight, the previous close was current but the portfolio snapshots
were from the preceding day. The owner chat's `/portfolio` refreshed them before
`/review news candidates`. At 01:23 MSK the first attempt completed in 21 seconds.
The archived REVIEW report was SUCCEEDED with VERIFIED market evidence, no
reported gaps and DRAFT policy. The ledger recorded one successful DIGEST call.
The bot's reply and `/status` matched the archive. No official slot was taken,
no recommendation with trade terms was stored and no sandbox order appeared.

The validated commentary contained two headlines, two changes and one watch
entry. All 18 evidence references resolved. The review decision array was empty,
as allowed by the contract. The owner-facing report exposed none of that commentary.
No outside candidates were attached. All three weekly screen tables lacked rows
for the current week. The overall status still warned, with three failed rating
lookups on startup. The four verified review facts do not prove news coverage.

### Review analysis and source follow-up

The owner authorized another main push, CI, deployment and a paid bot review.
Work on `fix/review-commentary-and-sources` adds a separate review prompt over
the existing evidence contract. Successful reviews show validated commentary
even with zero decisions. `/review latest` reads the last saved run without calling
the model. The same renderer resolves cited numbers, units and dates for a fresh
report and a reloaded v5 archive. The review response does not expose a raw fact sheet.
Market evidence and the two news feeds are reported separately. A headline alone
does not qualify for the model. The weekly screen previously required a local
snapshot for sandbox accounts. The real accounts were current and the sandbox
had no such snapshot. Selection now scopes input to active real non-DFA accounts.

Two public form searches from the isolated browser returned HTTP 200 with an
application error, including one after page initialization with a public bond code.
There was no actionable explanation in either response. The new REGISTRY_ERROR
stage distinguishes this case from transport failure or a verified empty response.
The previous failed lookups cannot be attributed to it retroactively.

Local verification passed 1,581 JVM tests including the disposable PostgreSQL
boot jar smoke and saved review reload. The two opt-in live broker sandbox tests
were skipped. All 33 Node tests passed. Synthetic Chrome checks at 375 and 1366
pixels verified escaped analysis, evidence, no action controls for observations,
distinct candidate counts, retry and the status refresh.

Released `aa6c438` after [CI 51859145800](https://github.com/EnzoLu1337/t-invest-bot/actions/runs/51859145800).
Backup, rollback script and checks are in `/var/backups/invest/release-aa6c438-20261225-224248/`.
The deployed app and browser passed health, static file and unauthenticated API checks.
A synthetic search returned REGISTRY_ERROR. The owner chat showed the old archive's
analysis via `/review latest`, with no new charge. `/ideas screen` reached the
weekend gate. The first two live portfolio-review-v1 runs both had current news
pages and VERIFIED market data. The validator rejected UNSUPPORTED_NUMBER in
decision 3 and decision 1, respectively. Neither created any trade recommendation.

The follow-up fixes a reproducible false rejection for a cited account alias or
instrument code followed by a sentence-ending period. It still rejects suffixes,
uncited codes, raw figures and wrong accounts. The archived category alone cannot
establish which numeric token caused either live rejection. Portfolio-review-v2
asks for qualitative explanations in decision cards, with identifiers in their
structured fields only. The validator still checks the entire response.

Verify the updated prompt via the owner chat and the archived evidence.
Confirm the next normal weekly worker
run and scheduled collection and delivery against the [release checklist](docs/release-checklist.md).
The authenticated Mini App and a non-empty live review decision remain unverified.

## Automatic digest skipped the model on 2026-12-24

Read-only VM checks confirmed that both effective Compose and the running app
enabled automatic delivery but disabled weekday collection (cron `-`), market
startup sync, ratings, corporate events and financials schedules. No collection
ran before the 19:15 MSK scheduled official issue. Both that issue and the
manual preview were sent with old portfolio snapshots. The digest ledger
showed zero model attempts during the incident. Keep same-day admission intact.

Local changes align portfolio freshness in `/status` with the Moscow trading
date, warn when automatic delivery lacks scheduled collection, and expose
the local admission reason once in `/digest debug` instead of a prior response.
The release checklist covers the effective collection cron. Local verification
passed all 593 digest tests and 15 selected app tests (DailyDigestIntegrationTest,
DailyDigestRecoveryIntegrationTest, OperationalStatusTest, InvestApplicationTest)
using Colima for disposable PostgreSQL. The full local Gradle build passed
with 1,534 tests passed and three opt-in tests skipped. CI run `51626268269`
passed JVM verification including the boot jar smoke, the release contract
and image publication for `91df612`.

Backed up runtime settings, Compose files and PostgreSQL under
`/var/backups/invest/release-91df612-20261224-1637/` and verified the dump.
A one-off collection using the previous release with Telegram, sandbox and
AI disabled saved same-day snapshots and 93 market bars without warnings.
Restored weekday collection at 19:05 MSK, market sync on startup, the
ratings, events and financial schedules. Recreated only the app with
`ghcr.io/enzolu1337/t-invest-bot@sha256:15c1d833bf5fb551bfdc622eb0e9793c2fb9494d381e4acea60f377741b90fec`.
The running image revision and settings matched Compose. Liquibase reported
60 applied changesets and no pending work. Health, readiness, the browser
shell and the unauthenticated API rejection passed.

Live Telegram `/status` confirmed FRESH portfolio and market (23/23),
successful startup sync (31 bars, zero warnings), automatic delivery enabled
and AI OK. The overall WARNING includes a blocked review from 2026-12-23
that lacked verified market and news evidence. At verification time the
MOEX history for IMOEX and RGBI still ended on 2026-12-23. The official
slot was preserved. No new portfolio data was sent to a model for diagnostics.
The December 25 follow-up above covers the next scheduled collection and delivery.

## Target portfolio review flow: local implementation status

The owner-triggered review slice is now implemented in source and remains disabled from
production trading. `DigestRole.REVIEW` and `DigestRunKind.REVIEW` persist a review
without occupying the official digest slot. The structured contract carries held,
admitted-candidate and screen-only candidate scopes. The local validator accepts
evidence-bound HOLD, BUY, SELL, REBALANCE, REPLACE and WATCH actions, while rejecting
cross-account replacements and unadmitted outside BUY decisions.

`PortfolioReviewService` creates and publishes a review archive, records blocked or
provider-failed states, and can retry a cached input through the normal AI ledger.
Telegram exposes `/review` and a read-only `/check` handoff. The authenticated Mini App
has a Review tab with `POST /api/web/review`, `GET /api/web/review/latest` and retry
support. This slice has focused unit coverage, the Colima-backed digest-run storage
tests, JavaScript syntax verification and app compilation. The Liquibase rollback
coverage keeps the original `059-review-run` changeset immutable and adds `060-review-run-role`
as a separate role constraint changeset. With the configured Colima/Testcontainers
environment, the full offline Gradle build passed after this migration fix. No deployment
was performed.

Validated review actions are now adapted into the existing recommendation archive as
explicitly blocked local drafts. BUY and SELL drafts still wait for local sizing and quote
checks, and REPLACE keeps its outgoing and incoming relation in the structured review
report. Screened candidates can enter the review candidate set without a manual watch,
while fully admitted candidates expose bounded local attributes for the fields available
in their screen context. Full per-candidate issuer, fee, tracking and duration evidence
cards and richer action-local sizing remain before enabling the owner workflow in
production. Retry input remains process-local and is not reconstructed after a restart.

Verification checkpoint for the current local slice: `./gradlew build --offline --no-daemon`
passed with the configured Colima/Testcontainers socket. Focused additions cover blocked
review-to-recommendation drafts, durable report reads through the authenticated web
controller, and screen candidates entering review without a manual watch. The full build
still reports the known Telegram polling warnings during application-context shutdown,
and `BootJarSmokeTest > boot jar starts on loopback and runs migrations only on disposable
postgres(Path)` remains skipped by its existing environment guard. No deployment or
commit was performed in this slice.

Gradle now detects `$HOME/.colima/default/docker.sock` in the shared `buildSrc` test
convention and supplies `docker.host`, `DOCKER_HOST`, and the Testcontainers socket
override to every forked test JVM. The same full build was rerun with both Docker
environment variables removed from the shell and passed. Explicit `DOCKER_HOST` or
`-Pdocker.host` remains available for CI and non-Colima Docker installations.

The latest verification also passed `:app:test` coverage for the operational review
state, authenticated review routes and the read-only check handoff. The full command
`env -u DOCKER_HOST -u TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE ./gradlew build --offline --no-daemon`
passed with 61 actionable tasks and disposable PostgreSQL integration tests using the
automatic Colima configuration. The existing BootJar PostgreSQL smoke remains skipped
by its environment guard. Telegram polling warnings during application shutdown remain
expected test-environment noise. README, policy and release-checklist text now describe
the Mini App review endpoints, retry semantics, replacement scope and `submitted=false`.

After the callback safety pass, `ReviewCommandTest` also covers successful bounded
check creation, expiry, blocked reports and cross-account proposals. Callback creation
now rejects a candidate whose account differs from the decision account before resolving
the local broker account. The latest full verification command was run without any
Docker environment variables as `./gradlew build --offline --no-daemon` and passed in
2m26s with 52 actionable tasks. The build used the automatic Colima socket and its
disposable PostgreSQL integration contexts. The same run retained the known Telegram
polling shutdown warnings and the existing skipped BootJar smoke. No commit or
deployment was performed.

The candidate evidence pass now carries bounded screen attributes for newly screened
shares, bonds and funds, plus richer admitted-candidate fields. Shares expose screen
reasons, valuation, liquidity, dividend, profit and FCF status, news coverage and
verified event IDs when stored evidence exists. Bonds expose issue and curve yield,
dirty price, rating, duration and a local schedule availability state. Funds expose
fee, turnover, focus and price while explicitly marking tracking coverage unavailable
when no verified tracking metric exists. Missing fields remain explicit coverage gaps.
Focused `ShareIdeasTest`, `ResearchRankingTest`, `ReviewCandidateBuilderTest` and
`PortfolioReviewServiceTest` pass. A local candidate-screening exception is now
persisted as a FAILED review archive with the prepared evidence instead of disappearing
after the run lock is released.

The Colima convention also forwards an explicit `-Ddocker.host` to test JVMs when no
`DOCKER_HOST` environment value is present. The post-fix full command
`env -u DOCKER_HOST -u TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE ./gradlew build --offline --no-daemon`
passed in 1m55s with 61 actionable tasks. This run used the automatic Colima socket and
disposable PostgreSQL integration contexts. The known Telegram polling shutdown warnings
and skipped BootJar smoke remain unchanged. No commit or deployment was performed.

The Spring wiring boundary was corrected so `reviewCommand` and `portfolioReviewService`
are registered inside `DailyDigestConfig`. A new synthetic `PortfolioReviewIntegrationTest`
now persists a successful review through disposable PostgreSQL and asserts zero broker
calls. Retry tests cover cached input, the same candidate builder, disabled research and
protection against duplicating a successful review archive. Screen-only candidates now
carry explicit `UNAVAILABLE` attributes for missing profit, FCF, news, event, tracking,
price or schedule facts. The latest full command without Docker environment variables
passed in 2m27s with 52 actionable tasks. The existing BootJar smoke skip and Telegram
polling shutdown warnings remain. No commit or deployment was performed.

The follow-up review audit closed four local handoff gaps. Mini App `/check` now selects
the candidate for the decision account and forwards its bounded `proposedLots` and
`checkPrice` attributes. Screen-only evidence IDs are unique across accounts, and the
validator accepts evidence-backed `WATCH` decisions for screen-only candidates while
continuing to reject their incomplete BUY actions. Held candidates expose a conservative
one-lot check with a verified `CLOSE_TO` price when available. `ReviewRequest` now bounds
account references centrally, and the Mini App exposes a `Повторить ревью` action after
`VALIDATION_FAILED`.

Verification after this audit: `git diff --check` passed and
`env -u DOCKER_HOST -u TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE ./gradlew build --offline
--no-daemon --console=plain` passed in 3m28s with 52 actionable tasks. The synthetic
PostgreSQL `PortfolioReviewIntegrationTest`, full review, app, Telegram and storage
suites passed. The existing BootJar PostgreSQL smoke remains skipped by its environment
guard, and Telegram polling shutdown warnings remain test-environment noise. No commit,
deployment or `.env` change was made.

The final local audit also adds screen-only candidate codes to the structured model
request whenever screening is enabled, so the validator and the provider see the same
instrument identity. A screen candidate with `UNAVAILABLE` coverage cannot be used to
produce a review action. Regression tests cover both the code projection and the
unavailable-coverage rejection. The focused digest tests passed after these changes.
The final full command `env -u DOCKER_HOST -u TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE
./gradlew build --offline --no-daemon --console=plain` passed in 2m30s with 52
actionable tasks, including disposable PostgreSQL integration tests. No commit,
deployment or `.env` change was made.
The plain `./gradlew test --offline --no-daemon --console=plain` command also passed
with both Docker variables empty and required no shell setup.

The account-scope audit found and fixed a model-input leak. When `/review account A1`
is used, preparation now filters account facts, instruments, candidates, recommendation
history, corporate evidence and sandbox positions before building the provider request.
A regression test with two fresh accounts proves that only the selected account's fact
IDs reach the model. The full Colima-backed command was rerun after this fix and passed
in 2m24s with 52 actionable tasks. No commit, deployment or `.env` change was made.

The Telegram fallback audit found the same multi-account instrument could overwrite a
candidate in the `/check` button map. Buttons are now keyed by `(accountRef, instrumentRef)`
so both account-specific checks remain available. A regression test covers two accounts
holding the same instrument. The full build was rerun after this fix and passed in 2m24s.

The HTTP boundary now rejects malformed review account references with `400` before
service lookup, matching the domain's bounded identifier contract. A regression test
covers an embedded space in an account reference. The final full command without Docker
environment variables passed in 2m20s with 52 actionable tasks. No commit, deployment or
`.env` change was made.

The Mini App review cards now expand cited evidence in place, showing the evidence ID,
metric, coverage state and date for both decisions and candidates. Telegram coverage also
includes evidence attached to the matching candidate, so a screen-only WATCH does not
appear unavailable when its cited evidence is present outside the report-level list.
Static, JavaScript syntax and Telegram regression tests passed. The final Colima-backed
offline build passed in 2m17s with 52 actionable tasks. Known Telegram polling shutdown
warnings and the existing guarded BootJar smoke skip remain unchanged. No commit,
deployment or `.env` change was made.

## 2026-12-23 owner portfolio review rollout

Implementation commit `9a4c465` and documentation commit `8c4bcfc` were pushed to
`main`. GitHub Actions run `51329024006` passed JVM verification, boot-jar migration and
readiness smoke, release-contract validation and container publication. The immutable
image is `ghcr.io/enzolu1337/t-invest-bot:sha-8c4bcfc` with manifest digest
`sha256:2cc80e3c0b6b07e1d5da9a7ae0b1c09cd4fbfb466a17af64002f758d7fe3f0a8`.

Before rollout the VM PostgreSQL backup was created and verified through the PostgreSQL
container with `pg_restore --list`. The archive is
`/root/invest-backups/invest-20261223T121849Z.dump`, 344373 bytes, SHA-256
`dfc3300e8749672fd2fffb85868b4fbe308e741efdb111d432be747eaefb57d8`. The operator
`.env` was backed up without exposing its contents, and only `INVEST_IMAGE` was changed
to the immutable image digest. Liquibase applied `059-review-run` and
`060-review-run-role`. The release, ratings and VM overlay stack reports `app`,
PostgreSQL and ratings-browser as healthy.

Public release smoke passed against `https://invest.enzolu.ru`: health and readiness are
UP, `/web/index.html` returns HTTP 200, the root redirects to the Mini App, and the
unauthenticated web API returns HTTP 401. The owner-chat `/status` command responded
after the restart. It reports `WARNING` because stored market data is stale and the
post-start synchronization has not run yet. AI is `OK` at `0/80`, sandbox submissions
are zero, review had not yet been run in that status snapshot, and production trading stays
read-only. The first update attempt contained a locally typed incomplete digest and
stopped before pulling or recreating `app`; the full digest was corrected before the
successful rollout.

An owner-controlled Telegram `/review news candidates` smoke was then run after
deployment. The command reached the deployed flow and returned a persisted `BLOCKED`
report with `UNAVAILABLE` coverage. The first attempt identified `STALE_PORTFOLIO`.
After read-only `/portfolio`, `/market` and `/news` refreshes, the latest attempt still
reported that verified market and news facts were unavailable. No model recommendation
or broker write was produced. This is the expected safe boundary for incomplete data,
but the successful AI recommendation path remains an open external acceptance gate.
The runtime remains on the implementation image `sha-8c4bcfc`. Follow-up commit
`aa2b4ec` only records documentation and plan status and was intentionally not deployed.

## Current roadmap status

The authoritative roadmap is
[`docs/superpowers/plans/2026-12-21-current-roadmap.md`](docs/superpowers/plans/2026-12-21-current-roadmap.md).
The remaining Mini App transfer sequence is
[`docs/superpowers/plans/2026-12-21-mini-app-remaining-transfer.md`](docs/superpowers/plans/2026-12-21-mini-app-remaining-transfer.md).
Stages 1 through 7 baseline scope is complete, including sandbox observability, structured
AI-context expansion, full recommendation reports, recommendation-quality
evaluation, the daily operational status contour, the expanded Mini App and
the tracked release reliability contract. The Mini App command-parity
follow-up is implemented in source and recorded below. Deployment of the latest
slices remains a separate operation. Stage 8 real trading preparation remains
separate. Production remains read-only.

## Mini App command-parity audit and follow-up

The parity implementation adds Market, Calendar, Dividends, Ideas, Watchlist,
Position, Assistant, Cost and Digest navigation plus authenticated structured
routes. It adds bounded Income views, canonical News metadata, portfolio detail,
explicit owner-triggered refresh jobs, saved-digest explanations, policy checks
and ResearchCommand actions. Optional provider absence remains explicit as
`UNAVAILABLE`, while policy-blocked mutations remain `DISABLED`. Telegram-only
navigation controls remain `/help`, `/menu`, `/hide` and `/cancel`.

## Mini App remaining-transfer slices

The following code commits were completed separately after the earlier parity
rollout. Each kept the production broker read-only boundary.

- `7488a04` adds the Assistant form, redacted AI ledger totals, daily budget
  fields and the latest persisted digest parts. Focused tests and compile
  passed. The local Docker-backed application context could not run because no
  Docker daemon was available.
- `7b2ce72` completes Calendar, Dividends and Income views with bounded date,
  account, instrument, class and status filters, category and pagination
  controls, coverage states, revisions, credit matching and booked rows.
  Focused tests, JavaScript syntax check and app build passed. CI run
  `50987316535` passed.
- `0ff991b` adds Research section selectors, publisher/instrument/freshness
  filters, canonical URL metadata and explicit `UNAVAILABLE` responses for
  sections without saved structured providers.
- `8f2f691` adds authenticated `POST /api/web/refresh/{portfolio|market|calendar}`
  and `GET /api/web/refresh`. Jobs return `QUEUED`, `RUNNING`, `SUCCESS`,
  `PARTIAL`, `FAILED` or `UNAVAILABLE`, use a single admission lock and a
  30-second cooldown. The legacy portfolio refresh route delegates when the
  service is wired. Focused compile and static shell tests passed.
- `08bb40a` exposes Assistant deep mode in the Mini App and aligns the question
  limit with the Assistant service.
- `7c4b55f` adds visible portfolio, market and calendar refresh controls with
  progress polling for `QUEUED` and `RUNNING` jobs.
- `8d0073f` completes income payout categories and real daily/monthly period
  rows in the API and UI. Focused report/static tests and JavaScript syntax
  checks passed.
- `54c9ced` applies account filters to generated daily/monthly income periods.
  The focused report tests passed.
- `7765eaf` transfers `/why` and `/check` to authenticated Mini App routes and
  controls. `/why` reads saved official observations. `/check` performs an
  explicit policy check and returns `submitted=false`; it never places an order.
  Focused controller/static tests, JavaScript syntax checks and CI passed.
- `83e96a3` transfers the remaining ResearchCommand actions to explicit Mini App
  controls. Fundamentals, changes, events, macro, rates, key rate, web and
  issuer financials use bounded providers and preserve `UNAVAILABLE` on absent
  optional services. CI run `50996334569` passed all jobs.

The source branch contains these runtime commits through `34340f0` and the
status-document commits `cc78b93`, `269c8a7` and `48210c0`. CI run `50991809370` for
`8d0073f` was superseded by the successful CI run `50992304664` for
`54c9ced`. The deployable runtime image is
`ghcr.io/enzolu1337/t-invest-bot:sha-54c9ced` with amd64 manifest-list digest
`sha256:5276f764a43219f9bb42ab6dec0f7dc9ad232153f4f1d4953ac6ec40745ff090`.
The latest runtime image for `7765eaf` was published by successful CI run
`50994936668` as
`ghcr.io/enzolu1337/t-invest-bot:sha-7765eaf` with digest
`sha256:b46287d92cbc5c92a1d0136d65a5641fa27544439f0194f4386660ee54a6eb44`.
The latest ResearchCommand image is
`ghcr.io/enzolu1337/t-invest-bot:sha-83e96a3` with digest
`sha256:d1588656fbaa8d5b04819b047f402f640ac1faf166fdc114d80e91ebeb6f508c`.
Commit `34340f0` improves Mini App warning presentation. Calendar warnings are
shown once in a collapsed diagnostic block, digest text wraps inside its card,
Assistant labels the optional model explanation clearly, and partial income
results show the number of instruments without a complete calculation. CI run
`51007063076` passed all jobs and published
`ghcr.io/enzolu1337/t-invest-bot:sha-34340f0` with digest
`sha256:b53ae4ffaede3fabe91ffe8808619f38ea77f750ef41bc20a556a1e5723c3419`.
The previously published runtime image for `8f2f691` is
`ghcr.io/enzolu1337/t-invest-bot:sha-8f2f691` with amd64 digest
`sha256:8cfe3089433bba9139c98af5ebde514cfbbe8733bbc182eb89a5a15f67588779`.
The `sha-83e96a3` image was deployed to the VM on 2026-12-22 through the
keychain-backed SSH key. The rollout uses the existing
`docker-compose.deploy.yml` override, which publishes port 8080 for the
reverse proxy, attaches the app to `proxy-net`, and configures the JVM proxy
through `mihomo`. `invest-app-1` is running `healthy` from the published image,
`/actuator/health` and `/actuator/health/readiness` return HTTP 200, `/`
redirects to `/web/index.html`, and the Mini App shell returns HTTP 200 through
`https://invest.enzolu.ru`. The new authenticated routes return HTTP 401
without Telegram init data. No `.env` or database changes were made during
rollout.

An earlier post-deploy check accidentally recreated the app with only the base
compose file, which temporarily removed `ports`, `proxy-net` and the `mihomo`
proxy settings. The deploy override was restored without changing project
configuration, and the public root, shell and unauthenticated API smoke checks
now pass. The updated parity specification and remaining-transfer plan are
committed and no longer describe completed UI slices as planned work.

Commits `40e32bb`, `2852e84`, `497fa90`, `c87e9a8`, `d93136a`, `627f97d` and
`b94e2ef` implement the parity slices. The release contract and handoff updates
are kept in separate commits so source changes, image publication, deployment
and runtime evidence remain distinguishable.

The detailed implementation plan is
[`docs/superpowers/plans/2026-12-21-mini-app-command-parity.md`](docs/superpowers/plans/2026-12-21-mini-app-command-parity.md).

Implementation source commit deployed to the VM is `c4c9c9c`. GitHub Actions
run `50887307675` completed successfully and published
`ghcr.io/enzolu1337/t-invest-bot:sha-c4c9c9c` with digest
`sha256:5ede62dbe7e5aa1b7e16044e340e29e3bb15c0d39070aed807ecbdf4a18ac130`.
Before rollout, PostgreSQL backup
`/root/invest-backups/invest-20261221T200828Z.dump` was created and verified
with `pg_restore --list`. The VM application, PostgreSQL and ratings-browser
containers are healthy, the application health and readiness endpoints return
`UP`, the Mini App shell returns HTTP 200 and unauthenticated API access still
returns HTTP 401. Public release smoke against `https://invest.enzolu.ru`
passed for health, readiness and the Mini App shell.

AyuGram owner-chat verification observed `/help`, `/market`, `/portfolio`,
`/income`, `/evaluation` and `/shadow status`. `/evaluation` explicitly showed
that there are no delivered BUY/SELL recommendations in the selected period.
`/shadow status` showed an empty order history with the executor enabled. A
repeated text-entry attempt for `/news` and the private `/status` command was
intercepted by AyuGram's reply keyboard after the successful checks. This is
recorded as an evidence boundary, not a successful command result. No sandbox
submission and no production trading were executed.

The parity implementation evidence was built with focused web/static tests and
`./gradlew build --offline --no-daemon`. `git diff --check`, release Compose
contract validation and shell syntax checks passed. The local build logs
contain expected Telegram polling shutdown warnings from integration fixtures,
with no test failures. No `.env` file was changed.

## Mini App calendar and dividend vertical slice

Commit `7a27666` connects the authenticated `/api/web/calendar` and
`/api/web/dividends` routes to the saved `CorporateCalendar` service. The
structured response now includes account snapshots, timeline rows, dividend
terms, estimates, matching and credit evidence, booked income, and explicit
`FRESH`/`PARTIAL`/`UNAVAILABLE` states. The Calendar tab renders those saved
rows without triggering broker synchronization. The dividend `view` parameter
is allowlisted and remains read-only. Detailed date controls, account filters
and monthly grouping remain a later UI slice.

Focused web tests, static shell tests and `node --check` passed. The local
Gradle compilation and `:app:build -x test` passed. The local full build could
not start Docker-backed integration contexts because Docker was unavailable,
while CI run `50892220111` passed JVM build and tests, boot-jar migration and
readiness smoke, release contract validation and container publication.

The deployed image is `ghcr.io/enzolu1337/t-invest-bot:sha-7a27666` with the
published amd64 manifest digest
`sha256:27f14bcff145ef317ffbc13aec0fae7e7003d263fe8c56cad2e206ef26b52bb0`.
Before rollout, PostgreSQL backup
`/root/invest-backups/invest-20261221T203512Z.dump` was created and verified
inside the PostgreSQL container with `pg_restore --list`. The application,
PostgreSQL and ratings-browser containers are healthy. Local health and
readiness returned `UP`, the public release smoke against
`https://invest.enzolu.ru` passed, the Mini App shell contains Calendar,
Income, Sandbox and Status, and unauthenticated `/api/web/calendar` returned
HTTP 401. No production broker write or sandbox submission was executed.

## Mini App Ideas, Watchlist and Position vertical slice

Commit `a833712` connects Ideas, Watchlist and Position to saved data. Ideas
now expose stored candidate state, score, category, reason, screening and
research timestamps. Watchlist entries are visible in the Mini App, and
explicit owner-authenticated add/remove actions remain idempotent. Position
lookup resolves exact ticker and board matches from saved snapshots and
returns instrument metadata, account holdings, prices, cost basis, expected
yield, consistency and `FRESH`/`STALE`/`AMBIGUOUS`/`UNAVAILABLE` states.

Focused source and UI tests passed, `node --check` passed and `:app:build -x
test` passed. CI run `50979578052` passed JVM tests, boot-jar migration and
readiness smoke, release contract validation and image publication.

The deployed image is `ghcr.io/enzolu1337/t-invest-bot:sha-a833712` with
published amd64 manifest digest
`sha256:9932b1bb73e6c0e60b04facdb8c11f1d894dd88ef4adc30dc7d63ecddac9226b`.
Before rollout, PostgreSQL backup
`/root/invest-backups/invest-20261222T052144Z.dump` was created and verified
inside the PostgreSQL container with `pg_restore --list`. Health and readiness
are `UP`, public release smoke passed, the new Mini App JavaScript markers are
present, and unauthenticated `/ideas`, `/watch` and `/position` requests
return HTTP 401. No production broker write or sandbox submission was
executed.

The current production rollout has the safe functional contours enabled. The
production broker remains read-only, while sandbox automation, daily digest,
research, ideas, assistant explanations and ratings are enabled through the
remote deploy Compose override. The ratings browser is attached to the
application network and the application health probe is green. Test-only flags
remain disabled.

## Stage 7 release deployment verification

On 2026-12-21 the tracked release contract was deployed to the VM using the
immutable image `ghcr.io/enzolu1337/t-invest-bot:sha-4b5a4f6`. A PostgreSQL
custom-format backup was created under `/var/backups/invest/` before the
rollout. The release Compose contract rendered successfully, the application
and PostgreSQL containers became healthy, and Liquibase reported the database
up to date with 58 previously applied changesets.

External release smoke passed for `/actuator/health`,
`/actuator/health/readiness` and `/web/index.html`. The unauthenticated
`/api/web/portfolio` request returned `401`, and the deployed Mini App shell
contains Portfolio, Income, Evaluation, MOEX News, Sandbox and Status sections.
No production broker write or sandbox order was submitted. Telegram `/status`
was not reissued during this rollout because the browser-side Telegram check
was not available in the release shell.

The first post-deploy `/status` check exposed an operational override that
had disabled market startup sync and all scheduled collection jobs. On
2026-12-21 the VM deploy override was corrected to restore startup market sync,
the 19:05 Moscow weekday collection, ratings at 19:08, corporate events at
19:09 and financial review at 10:15. After the restart, the startup collection
stored 7,559 market bars through 2026-12-18. MOEX TQBR breadth and CNYRUB_TOM
returned bounded source warnings, while the remaining market collection
continued. The application and PostgreSQL containers stayed healthy and
release smoke passed again. Production trading remains read-only.

## MOEX source compatibility follow-up

On 2026-12-21 the public MOEX response shape changed for two collected series.
`CNYRUB_TOM` now requires the currency engine (`currency/selt`) and returns
only `TRADEDATE,CLOSE`, while the TQBR history feed no longer includes
`PREVLEGALCLOSEPRICE`. `MoexIssClient` now uses the currency endpoint and
derives TQBR breadth from the latest two dated history observations over a
bounded 14-day window. Regression tests cover both response shapes, and the
offline full Gradle build passes. The fix is deployed in image
`ghcr.io/enzolu1337/t-invest-bot:sha-b5c6342`. External release smoke passed,
the application and PostgreSQL containers are healthy, startup sync reported
zero warnings, and a fresh Telegram `/status` check shows `23/23` required
market series. The previous missing series was a held instrument on the
unsupported `SPBRU` board. `MarketDataSync` intentionally collects only mapped
MOEX boards, so the operational status now excludes that unsupported board.
The market component can still be `STALE` when the last close is older than
the freshness threshold, but this is separate from missing-series coverage
and the fixed MOEX response failures. The remote deploy override explicitly
enables startup market sync and the financials, ratings and corporate-events
schedules.

Stage 1 is complete. The web response
now includes a bounded 30-day order history linked to the recommendation run,
requested and executed lots, fill ratio, adverse slippage and sanitized
instrument labels. It also exposes realized P&L from persisted sandbox fills
and unrealized P&L from the broker-reported average cost. Missing cost basis is
reported as incomplete instead of being treated as zero. Portfolio freshness is
explicitly classified as `FRESH`, `STALE`, `UNAVAILABLE`, `NO_ACCOUNT` or
`DISABLED`; the Mini App renders these states and keeps manual order submission
out of the UI. Focused tests and the full offline Gradle build pass. The change
was deployed to the VM, GitHub Actions completed successfully, and the real
AyuGram Mini App check passed. The live Sandbox account had a fresh snapshot
and one position, with no recent orders, so the history empty state was
verified. No sandbox order was submitted during the check.

Stage 2 is complete. `DecisionRequest` carries bounded structured context for
sandbox state and executions, prior recommendation outcomes, policy profile,
contribution plan, liquidity limits, corporate events, issuer facts and policy
block codes. Each execution keeps its recommendation-run link. The context
uses explicit sandbox availability states and excludes raw text, provider
account identifiers and unverified news. OmniRoute uses prompt/schema version
`digest-decisions-v8`. Focused `digest` and `llm` suites plus app test-source
compilation pass. The two affected Docker-backed app integration classes also
pass with Colima using the Testcontainers 2.x system property
`-Ddocker.host=unix://$HOME/.colima/default/docker.sock` and the socket
override. The complete offline build also passes with the same Colima settings
(`61 actionable tasks`, `18 executed`, `43 up-to-date`). Stage 3 recommendation
report parity is now complete. Stage 4 recommendation-quality evaluation is
also complete. Its aggregate and per-recommendation metrics are shared by
Telegram and the Mini App.
Production trading stays disabled until Stage 8 and separate owner approval.

Stage 3 is complete. `RecommendationEvaluationReport` produces one shared
structured card per official recommendation with thesis, supporting facts,
counterargument, uncertainty, horizon, entry and cancellation conditions,
position sizing, maximum budget, policy constraints, lifecycle status and
Sandbox execution quality. Telegram `/evaluation` renders the cards, and the
Mini App receives the same data in `/api/web/evaluation` and renders
recommendation cards. The contract is covered by digest, storage and web
tests. The full offline build and Colima-backed integration tests passed after
the change. No broker write path or production deployment was performed.

Stage 4 is complete. Historical BUY and SELL recommendations now calculate
directional return, benchmark return, benchmark excess, hit rate and maximum
path drawdown without filling missing observations. Aggregate evaluation
contains overall, action and share/bond/fund slices, including pending and
insufficient-data counts. Each recommendation card carries its evaluation
metrics and version history. Telegram `/evaluation` and `/api/web/evaluation`
render the same quality contract. Tests cover directional hit and drawdown
calculations, slice aggregation and recommendation-card linkage.

Stage 5 is complete. `OperationalStatusService` provides one status contract
for portfolio age, market-data age, last digest delivery, collection and
digest scheduler state, research freshness, sandbox executor state and the
local daily AI limit. Partial market-source failures are bounded and retained
as warnings. Telegram exposes the private `/status` command, and the Mini App
renders the same contract in its Status section. The endpoint and registry
behavior are covered by app and Telegram tests. Production remains read-only.

## Telegram Mini App interface redesign

On 2026-12-20 the Mini App shell was redesigned for the existing functional
surface. The single long page is now a responsive tabbed interface with
separate Portfolio, Income, Evaluation, MOEX News, Sandbox and Status panels. The
layout uses Telegram theme variables, responsive cards, metric blocks, a
sticky tab strip and a mobile bottom navigation. The refresh action and tab
hashes remain available for the existing Telegram entry point.

The browser controller renders DOM text nodes only and loads the six API
sections independently with `Promise.allSettled`, so one unavailable feed no
longer hides the other sections. The static-shell regression test covers the
tab structure, bottom navigation, controller entry points and the existing
endpoint and token-safety assertions.

The earlier remote verification covered the original five-tab shell before
the Status section was added. The current six-tab shell, filters, instrument
details, recommendation history, Sandbox analytics, charts and source
freshness are covered locally by the static test, JavaScript syntax check,
`git diff --check` and the Colima-backed app test. The current shell was
deployed with the Stage 7 release verification. No production or sandbox order
was submitted.

Stage 6 is complete. The Mini App now filters portfolio positions by account,
instrument, class and status, exposes a detail card for each position,
expands recommendation version history, and provides dedicated Sandbox
analytics with value, P&L and execution charts. The Status panel includes an
explicit source-freshness view. The responsive bottom navigation remains
available on mobile, and the static shell continues to use text nodes only.

Stage 7 is complete. `docker-compose.release.yml` is a tracked deploy contract
that requires an immutable `INVEST_IMAGE`, keeps the config mount read-only,
and defaults all OmniRoute routes off with an explicit daily AI limit. CI now
runs the boot-jar migration/readiness smoke and validates the release Compose
contract. `scripts/release-smoke.sh` checks health, readiness and the Mini App
shell, while `scripts/verify-postgres-backup.sh` validates a PostgreSQL
custom-format archive. The operator path is documented in
`docs/release-checklist.md`. The release artifacts were deployed to the VM and
externally verified. The broker remains read-only.

## Web App entry redirect and remote verification

The Mini App entry controller now redirects `/` and `/web/` to
`/web/index.html` when `invest.web.enabled=true`. This keeps the entry point
working behind either the current reverse proxy or a direct application port.
`WebAppEntryControllerTest` covers the redirect contract. The full offline
Gradle build passed after the change.

On the remote VM the application was rebuilt and restarted through the existing
deploy Compose override. The container stayed healthy, `/` and `/web/` now
redirect to the static shell, and `/web/index.html` returns HTTP 200 through
`https://invest.enzolu.ru`. The Telegram Bot API menu button was checked and
points directly at `/web/index.html`. No production order or sandbox order was
created during this verification.

The sandbox Mini App slice was deployed to the same VM after the entry-route
fix. The application image was rebuilt from the packaged boot JAR and the
container reported a healthy status. External checks returned the static shell
for `/`, `/web/` and `/web/index.html`, `UP` for `/actuator/health`, and `401`
for `/api/web/shadow` without Telegram init data. The deployed HTML visibly
contains the four report sections and the Sandbox navigation entry. CI for the
deployment commit completed successfully in both the JVM verification and
container publication jobs. No order was submitted by the UI verification.

## Stage 3 fifth slice: sandbox Mini App section

The Mini App now includes a sandbox section behind the same signed Telegram
init-data header. `GET /api/web/shadow` returns only the opt-in flag, automatic
executor flag, active sandbox-account count and aggregate order statuses for a
bounded 30-day window. `POST /api/web/shadow/import` and
`POST /api/web/shadow/reconcile` expose explicit owner actions for importing
accessible sandbox accounts and reconciling existing sandbox orders. Both
actions are unavailable when the sandbox service is not enabled and neither
route exposes identifiers or a production broker method. Manual order
submission is intentionally left out of the browser UI.

The static shell renders the section with DOM text nodes, shows whether the
automatic scheduler is enabled, and provides explicit import and reconciliation
buttons. Controller, Spring wiring and static contract tests cover the new
surface. The focused tests and Colima-backed application context tests passed.

## Stage 3 sixth slice: bounded research view

The Mini App now includes `GET /api/web/research`, protected by the same signed
Telegram init data and bounded to at most 50 official MOEX headlines per read.
The response contains only a partial-feed flag, headline title and publication
timestamp. It does not expose publication bodies, provider responses, broker
identifiers or write operations. The shell renders the list through DOM text
nodes and keeps the Telegram bot research commands as the fallback surface.

The packaged boot JAR was deployed to the remote VM through the existing
Compose override. The application container reported `running` and `healthy`.
External checks returned HTTP 302 for `/` as it redirects to the static shell,
HTTP 200 for `/web/index.html` and `/actuator/health`, HTTP 401 for
`/api/web/research` without signed init data, and the deployed static assets
contained the research navigation and API path.
The real Telegram Mini App was reopened in AyuGram with signed owner init data.
It displayed the `Новости` navigation entry and a populated `Новости MOEX`
section with an official headline and publication timestamp. No write route,
production account operation or sandbox order was used. CI for commit `83214b1`
completed successfully. The follow-up local audit also ran all three opt-in
`BootJarSmokeTest` cases with `RUN_BOOT_JAR_SMOKE=true`, and they passed.

## Sandbox order lifecycle smoke

The opt-in sandbox adapter was exercised against the live T-Invest sandbox with
one limit order. The smoke selected an available instrument, ensured disposable
sandbox cash, submitted one lot, replayed the same idempotency key and accepted
only the matching order identity, then read the order state. Requested and
executed lot counts stayed within the request bounds. No production channel or
real account was used.

The packaged application was then started with a temporary Compose override that
enabled only the sandbox channel. A real owner-chat `/shadow status` reply showed
the empty local order ledger and explicit executor flag. `/shadow reconcile`
returned the expected safe message that no active sandbox account is imported in
the local database. The read-only `/shadow import` lifecycle slice is now
implemented and covered. The override was removed and the ordinary Compose app
was restarted healthy with sandbox disabled by default. Command-driven sandbox
submission remains opt-in and is still separate from the production account.

## Automatic sandbox recommendation experiment

`TINVEST_SANDBOX_AUTOMATIC_ENABLED` now enables a separate one-worker scheduler
inside the already opt-in sandbox configuration. It runs once at startup and
then every minute. Each run reconciles locally planned orders and submits only
recommendations that are already in an official `SENT` digest, were delivered
on the current Moscow date, remain valid, and pass `ShadowOrderPlanner`. The
recommendation's original production-account binding is mirrored into the one
imported sandbox account. Stable idempotency keys prevent duplicate orders.
The scheduler never uses the production channel and is disabled by default.

The experiment requires both `TINVEST_SANDBOX_ENABLED=true` and
`TINVEST_SANDBOX_AUTOMATIC_ENABLED=true`. Daily AI recommendations still
require `DIGEST_AUTOMATIC_ENABLED=true` and a valid enabled decision provider
when model-generated trades are expected. Recommendations are stored only
after the validated decision path, so the automatic job does not trade when
the model is disabled or its response is rejected. `/shadow status`,
`/shadow reconcile`, `/portfolio` and `/evaluation` remain the observation
surface. Focused service, scheduler and Spring wiring tests pass.

## Stage 1 follow-up: explicit historical quote gaps

Financial income rows now distinguish a missing historical quote from a quote
whose latest available market session is outside the seven-day recovery window.
`ResultGap.QUOTE_MISSING` and `ResultGap.QUOTE_STALE` preserve the existing
fail-closed valuation behaviour while giving the Russian income report a useful
diagnostic. Regression coverage uses a checked holding with a stale bar and the
same holding without any bar. Analytics and digest test suites passed.

This was a source-only improvement. No broker write, sandbox order, deployment,
or configuration change was made at that time. The next functional slice was
then bounded historical identity and price recovery, followed by sandbox
lifecycle work. Later entries record those subsequent changes.

## Stage 3 first slice: Telegram Mini App foundation

The next roadmap stage has started after the verified sandbox and evaluation
slice. `TelegramWebAppAuth` validates Telegram Mini App `initData` with the
Telegram HMAC-SHA256 algorithm, a ten-minute freshness window, a small future
clock skew, duplicate-field rejection and the configured owner user ID. It
never logs the bot token or raw init data. Unit coverage includes valid,
tampered, stale, future, malformed, duplicate and wrong-owner payloads.

The disabled-by-default `invest.web` configuration now provides a read-only
`GET /api/web/portfolio` controller. It accepts only the signed
`X-Telegram-Init-Data` header, reads local stored snapshots without calling the
broker, and returns sanitized account, money and position DTOs without account
IDs, instrument UIDs, operations or provider payloads. Internal read failures
return an empty-detail 500 response and log only the exception class. The
first controller slice has direct unit coverage for unauthorized and accepted
requests. The Colima-backed offline full build passed with 52 actionable
tasks, including the application wiring and Web App tests.

A temporary Compose override enabled the web flag with a synthetic Telegram
token and checked the real HTTP boundary without printing response bodies.
Missing or invalid init data returned HTTP 401, a valid owner-signed payload
returned HTTP 200, and `/actuator/health` remained HTTP 200. The override was
removed afterwards. The ordinary Compose app then returned HTTP 404 for the
same route and HTTP 200 for health. A real AyuGram owner-chat `/help` check
also received the expected Russian command list after the app was restored.

The static shell now lives at `app/src/main/resources/static/web/` and uses the
Telegram Web App SDK, the signed init-data header and DOM text nodes only. It
renders the sanitized stored portfolio contract without broker refreshes or
client-side HTML injection. A resource-contract test covers the shell wiring.

The rebuilt image was checked through the container's local HTTP listener with
a synthetic owner payload. The shell returned HTTP 200, missing init data
returned HTTP 401, the valid signed payload returned HTTP 200, and health
returned HTTP 200. After removing the temporary override, the default API
returned HTTP 404 and health returned HTTP 200. No web API is enabled in the
running Compose app by default.

After the final image restore, AyuGram received a real owner-chat `/help`
response with the expected Russian command list. The Telegram regression check
did not enable Web App or sandbox flags and did not submit any order.

The stage plan at that time was `docs/superpowers/plans/2026-12-20-stage-3-web-app.md`.
The authentication, read-only portfolio API and first static Mini App shell
slice were complete. The next slice was bounded read-only income and evaluation
coverage. Real bot checks remained part of each user-visible slice. No `.env`,
production token, deployment or push was changed.

## Stage 3 second slice: read-only reports

The Web App now exposes `GET /api/web/income` with an optional ISO date range
and `GET /api/web/evaluation?days=N`. Both routes require the same signed
Telegram init data as the portfolio route, reject malformed ranges and remain
read-only. Income responses expose only account names, dates, currency
subtotals and completeness markers. Evaluation responses expose aggregate
quality counts and sandbox shadow execution aggregates. They do not expose
broker account identifiers, instrument UIDs, operations or provider payloads.

The static shell renders the two report sections with DOM text nodes. The
enabled synthetic Docker check returned shell 200, unauthorized 401, valid
income 200, valid evaluation 200 and health 200. After removing the temporary
override, the ordinary application returned health 200 and both report routes
404. The full Colima-backed offline build passed with 52 actionable tasks.

## Stage 3 third slice: Mini App launch path

Telegram startup now accepts an optional `WebAppMenuButton` and calls the Bot
API `setChatMenuButton` for the owner chat before polling. The menu is created
only when `INVEST_WEB_ENABLED=true` and `INVEST_WEB_URL` is a trimmed HTTPS URL.
The default Compose configuration remains unchanged because the flag is false
and the URL is empty. HTTP, blank and disabled values produce no menu button.

`RestTelegramApiTest` covers the native `web_app` JSON payload and
`TelegramPollerTest` covers registration ordering and fail-open polling.
`InvestPropertiesTest` covers the configuration gate. The Telegram module test
suite passed after this change.

The current Docker image was rebuilt and the ordinary Compose app was replaced.
Inside the running container, the static shell returned HTTP 200, health
returned HTTP 200, and the disabled `/api/web/income` and
`/api/web/evaluation` routes returned HTTP 404. No Web App URL was enabled in
the running bot because no deployment HTTPS URL is configured yet.

The full build path excluding the Testcontainers-backed application and storage
test tasks passed. The application context smoke passed with Colima. A separate
`TelegramWiringTest` retry was blocked by the local Testcontainers 2.0.5 Ryuk
container trying to bind the macOS Colima Unix socket. This is an environment
failure before the Spring context starts, not a menu assertion failure.

At that time the next slice was richer read-only navigation and then
configuring a real HTTPS deployment URL before enabling the Telegram menu in
the running stack. Later entries record that launch-path work.

## Stage 3 fourth slice: Mini App navigation

The static Mini App now has a compact section navigation with anchors for the
portfolio, income and evaluation sections plus a refresh button. The refresh
button reloads all three existing read-only endpoints using the same signed
Telegram init data and disables itself while requests are in flight. Rendering
still uses DOM text nodes only and no write or broker-refresh path was added.

`WebAppStaticShellTest` covers the navigation links, refresh control, signed
header, stale and incomplete states and the absence of `innerHTML`. The image
was rebuilt and the running Compose app returned health HTTP 200, shell HTTP
200 with the navigation markup and HTTP 404 for the disabled income endpoint.
The real AyuGram owner-chat `/help` check passed after the image update.

No deployment HTTPS URL was configured at that time, so the native Telegram
menu remained disabled in the running stack. The next step was to choose or
provision the actual HTTPS hosting URL, then enable and verify the Mini App
launch button. Later entries record that verification.

## Stage 2 verification refresh: sandbox Telegram wiring

When production and sandbox gRPC channels are present together, all production
channel consumers now use an explicit `tinvestChannel` qualifier. The sandbox
adapter uses its explicit `tinvestSandboxChannel` qualifier. This fixes the
Spring context ambiguity that appeared when Telegram and sandbox were enabled
at the same time.

`SandboxTelegramWiringTest` starts the application with Telegram and sandbox
enabled and verifies that `/shadow status` is owner-private, that group and
non-private routes reject it, and that `/help` lists the command. The ordinary
application context still omits sandbox services when the flag is disabled.

Verification completed with the Colima-backed offline full build (`52
actionable tasks`). The local Compose app was rebuilt and reported
`{"groups":["liveness","readiness"],"status":"UP"}`. A real AyuGram
owner-chat check received `/help`. A temporary compose override enabled the
sandbox flag and the same chat received `/shadow status` with zero planned or
filled orders. The override was removed and the ordinary app then returned
`Неизвестная команда` for `/shadow status`.

The explicit sandbox order smoke also passed. It submitted one virtual limit
order, replayed the same idempotency key, and checked the resulting state with
`GetOrderState`. With the sandbox flag enabled, a real Telegram
`/shadow reconcile` request returned `Нет активного sandbox-счёта.` because the
local application database has no imported sandbox account. The flag was then
removed and the Compose health endpoint returned `UP` again.

No sandbox order was submitted through Telegram. The sandbox executor remains
explicitly opt-in. No `.env`, production token, remote deployment or push was
changed.

## Stage 2 verification wiring

`app/build.gradle.kts` now forwards the explicit `RUN_BOOT_JAR_SMOKE=true`
opt-in to the Gradle test worker while keeping the default disabled. The
boot-jar smoke passed with a disposable PostgreSQL container, loopback HTTP
connector and Liquibase schema verification. No broker or Telegram write was
performed.

The sandbox token now has a separate opt-in configuration. `TINVEST_TOKEN`
continues to serve the production read-only channel. `TINVEST_SANDBOX_TOKEN`
and `TINVEST_SANDBOX_ENABLED` configure a separate sandbox channel, disabled
by default. The opt-in live smoke opened or reused a sandbox account, added
virtual RUB only when the account could not cover one lot, submitted one limit
order through the sandbox RPC, rejected a repeated idempotency key as a
duplicate, and reconciled the resulting order through `GetOrderState`. No
account data or broker response was printed.

After switching the adapter to `SandboxService`, the Colima-backed offline
build passed again (`52 actionable tasks`). The ordinary build without the
Colima socket failed only at Testcontainers startup and was rerun with the
documented Docker environment.

The owner-private `/shadow` command is now wired only when
`TINVEST_SANDBOX_ENABLED=true`. It supports status, reconciliation of planned
orders, and one explicit `submit TICKER` action. Submission requires exactly
one active `SANDBOX_SHADOW` account, one unsettled recommendation, matching
recommendation account id, and a non-duplicate idempotency key. The command
does not expose broker or account identifiers. The default application keeps
the command and sandbox executor absent.

Verification after the command wiring passed with the full Colima-backed
offline build (`52 actionable tasks`). The local Compose app was rebuilt and
reported `UP` from `/actuator/health`. AyuGram was available for a manual
owner-chat check, but the currently selected chat could not be identified as
the bot safely, so no message was sent there. The sandbox write path remains
disabled in the running Compose configuration. The explicit opt-in Spring
context test confirms that enabling the flag exposes both sandbox services.

## Stage 2 continuation: sandbox account import

`SandboxAccountReader` provides a read-only account discovery port. The
T-Invest adapter uses `SandboxService.GetSandboxAccounts` and filters out
accounts without access. `ShadowOrderService` now supports the owner-private
`/shadow import` command when sandbox trading is explicitly enabled. It
upserts accessible remote accounts as `SANDBOX_SHADOW` records and deactivates
local sandbox records that are no longer returned. The response contains only
the imported count and never account identifiers. Import and reconciliation do
not submit orders.

On 2026-12-20 the rebuilt sandbox-enabled Compose app passed the health check.
The real owner bot returned `Импортировано sandbox-счетов: 1.` for
`/shadow import`, followed by `Сверка sandbox завершена. Обновлено заявок: 0.`
for `/shadow reconcile`. The app was restored to the ordinary Compose
configuration and returned `UP`; sandbox services remain disabled by default.

## Functional completion audit before Mini App work

The full offline Gradle build passed with Colima-backed Testcontainers and the
application context, storage, broker, Telegram and sandbox suites. The only
runtime test noise was the existing sanitized Telegram long-poll
`ResourceAccessException`; no test failed because of it.

The restored local Compose app was checked through the real owner bot. `/help`
returned the command list, `/market` returned the stored market and macro
overview, `/portfolio` returned the stored portfolio report with incomplete
history clearly marked, `/income 01.12.2026 15.12.2026` returned the bounded
financial report, and `/evaluation` returned the empty recommendation-quality
state. These checks were read-only and did not trigger a broker refresh or order.
At that time Mini App activation remained intentionally deferred until the
remaining functional backlog was explicitly closed. Later entries record its
activation and verification.

## Stage 2 continuation: sandbox order reconciliation

`SandboxTradingPort.state` now provides a read-only order-state lookup behind
the same `SANDBOX_SHADOW` account guard as submission. `TinvestSandboxTrading`
maps `GetOrderState` through the existing bounded gRPC retry and deadline
boundary. `ShadowOrderExecutor.reconcile` reads persisted `PLANNED` rows for a
selected account and date range, requests each state by its idempotency key,
checks the planned lot count, classifies the receipt and persists the terminal
execution result. It never submits a new order.

Migration `058-shadow-order-bond.sql` persists the intent price type. Bond
intents now reach the adapter as `POINT` orders and retain that type through
reconciliation and execution-quality reporting.

Focused analytics and broker fake-gRPC tests passed. The full offline Gradle
build passed with Colima Testcontainers settings. The write boundary remains
disabled by default and has no Spring route or command. The explicit live smoke
used only the sandbox channel. No `.env`, remote deployment or push changed.

The focused executor and storage migration tests cover the bond price type.

## Stage 2 continuation: shadow-order persistence and execution report

Shadow orders now have a durable persistence boundary. Migration
`057-shadow-order.sql` creates the idempotent `shadow_order` table with the
recommendation run, sandbox account, instrument, requested quantity, limit and
reference prices, broker receipt fields, fill status and date index.

`ShadowOrderExecutor` inserts a `PLANNED` row before the sandbox adapter call,
classifies the receipt, then records `FILLED`, `PARTIAL`, `REJECTED` or
`UNKNOWN`. Duplicate idempotency keys and receipt quantity mismatches remain
blocked. The executor still requires explicit enablement, a persisted
`SANDBOX_SHADOW` account and a configured repository. No Spring route or
Telegram command wires this write boundary.

`RecommendationEvaluationReport` now reads persisted shadow orders and adds
execution aggregates to `/evaluation`: receipt count, pending planned orders,
fill status counts, average fill ratio and average adverse slippage. Missing
receipts stay visible as pending. The report remains useful with no shadow
orders and keeps the deterministic recommendation evaluation independent.

Verification completed with Colima. `:storage:test` passed all 88 tests,
including Liquibase rollback coverage and shadow-order idempotency. The focused
digest evaluation report tests passed with synthetic receipts. The Stage 1
follow-up list remains in
`docs/superpowers/plans/2026-12-20-stage-1-followups.md` and is intentionally
separate from Stage 2 scope.

## Final verification refresh

## Stage 2 started: evaluation and shadow-order planning

Stage 2 now has a pure recommendation evaluation engine in
`analytics/src/main/kotlin/ru/enzolu/invest/analytics/evaluation/RecommendationEvaluation.kt`.
It calculates signed BUY/SELL returns, benchmark-relative excess, horizon
endpoints, trigger-without-fill results and explicit pending states. The digest
layer joins persisted official recommendation terms with instrument and MOEX
bars in `RecommendationEvaluationReport`; Telegram exposes the private
`/evaluation` command. Missing identity and missing synchronized bars remained visible in the report.
At that time execution quality was intentionally deferred until shadow fills
existed.

`ShadowOrderPlanner` creates stable sandbox-only intents and rejects real
accounts, blocked recommendations, unreached conditions, missing persisted
accounts and duplicate idempotency keys. It does not submit orders.

Stage 2 now also has a separate `SandboxTradingPort`, a T-Invest `PostOrder`
adapter and `ShadowOrderExecutor`. The executor is disabled by default, checks
the `SANDBOX_SHADOW` account kind and verifies broker lot counts. A separate
Spring bean can expose the sandbox adapter only when `TINVEST_SANDBOX_ENABLED`
is explicitly true. No active route or Telegram command invokes it.

`ShadowExecutionEvaluator` then turned a sandbox receipt into filled, partial,
rejected or unknown status, fill ratio and adverse slippage against the stored
recommendation reference. Missing execution price remained unknown. At that
time persisting receipts and exposing execution-quality aggregates remained a
later Stage 2 step. Later entries record their completion.

The focused analytics, digest and Telegram suites pass. The local Stage 1
follow-up backlog is tracked in
`docs/superpowers/plans/2026-12-20-stage-1-followups.md`. Stage 2 design and
verification gates are in
`docs/superpowers/plans/2026-12-20-stage-2-shadow-and-evaluation.md`.

Verification refresh completed on 2026-12-20. The offline full Gradle build
passed with Colima Testcontainers settings, and the rebuilt Compose app became
healthy at `/actuator/health`. A live AyuGram request sent `/evaluation` to the
owner bot chat and received `Качество рекомендаций` with the explicit result
`Нет доставленных BUY/SELL рекомендаций за 21.12.2025–20.12.2026.`. No broker
write, sandbox order submission, `.env` change, remote deployment or push was
performed.

## Fixed holiday labels in the weekly calendar

`WeeklyCalendar` now names the fixed Russian public holidays shown when a
weekly CPI slot falls on a holiday. It covers Defender of the Fatherland Day,
International Women's Day, Spring and Labour Day, Victory Day, Russia Day,
National Unity Day and the January New Year holidays. The calendar remains
indicative and still does not infer a Rosstat publication date or move an OFZ
auction automatically. `WeeklyCalendarTest` includes regressions for National
Unity Day and the January holidays.

The focused digest test run passed all 19 tests. The full offline Gradle build
passed with the Colima Testcontainers socket settings. The local Compose app
was rebuilt and recreated, and `invest-app-1` remained healthy with
`/actuator/health` reporting `{"groups":["liveness","readiness"],"status":"UP"}`.
A real AyuGram check sent `/news macro` after the rebuild and received a fresh
macro-calendar response with the CBR rate and currency section. The current
week did not contain a fixed holiday, so the new `праздник:` wording was
validated by unit tests rather than that live response. No `.env` change,
broker write, remote deployment or push was performed.

## Portfolio-yield dialogue verification

The portfolio-yield regression now keeps `Какая доходность портфеля?` on the
stored `Topic.PORTFOLIO` path instead of treating it as an underspecified bond
question. The focused assistant suite passed with 11 tests. The local Compose
app was rebuilt and restarted, and `/actuator/health` returned
`{"groups":["liveness","readiness"],"status":"UP"}`. A real AyuGram check
sent the question to the owner chat. The bot returned the saved portfolio
snapshot under `Сохранённые снимки` and did not ask for a ticker or return HELP.
No `.env` change, broker write, deployment or push was performed.

## Dividend dialogue verification

Free-text dividend questions now reuse the stored corporate event calendar.
`дивиденд` and `выплат` route to `Topic.EVENTS` without adding broker or provider
calls. The focused assistant suite passed with 10 tests, including the new
regression. The local Compose app was rebuilt and restarted, and
`/actuator/health` returned `{"groups":["liveness","readiness"],"status":"UP"}`.
A real AyuGram check sent `Какие дивиденды впереди?` to the owner chat. The bot
returned the saved event window with TATN record dates and an explicit incomplete
coverage warning instead of HELP. No `.env` change, broker write, deployment or
push was performed.

## Portfolio policy dialogue verification

The assistant now routes policy-limit questions such as `Какие лимиты нарушены?`
to the stored portfolio analysis. The focused assistant suite passed with 10 tests.
The local Compose app was rebuilt and restarted, and `/actuator/health` returned
`{"groups":["liveness","readiness"],"status":"UP"}`. A real AyuGram check
sent `Какие лимиты нарушены?` to the owner chat. The bot replied with the stored
portfolio snapshot and did not return HELP. This read path performed no broker
write and no deployment or push was performed.

## Candidate dividend-yield evidence

Share screening rows now retain the optional broker `dividendYield` value through
the weekly `ShareScreen` JSON persistence. Candidate fingerprints include it, so
a changed yield is visible as a screening-evidence change without inventing a
legacy lifecycle category. `ShareIdeas.candidateBuyContexts` emits a scoped
`DIVIDEND_YIELD` fact when the value is present and non-negative, while keeping
the existing PE and close binding IDs stable for older model decisions. The new
app regression verifies the fact value and local trade-evidence registration.

`ShareScreenerTest`, `ShareIdeasTest` and the storage `ShareScreensTest` passed
with the Colima Testcontainers socket settings. No `.env` change, broker write,
live Telegram request, remote deployment or push was performed.

## Candidate lifecycle diff verification

The candidate lifecycle now records richer weekly changes. `ResearchCandidate`
keeps separate canonical fingerprints for instrument identity, screening reasons
and policy constraints. When a candidate remains under the same UID but one of
those areas changes, the official lifecycle reason stores a comma-separated
category list such as `identity,reasons,policy`; ranking details expose the same
local categories. Existing lifecycle rows with the legacy opaque fingerprint
remain readable and fail closed without inferred categories. The new behavior is
covered by `ShareIdeasTest` and keeps duplicate-safe weekly persistence.

`./gradlew build --offline` passed after the change. The explicit Colima
`:app:test` command with Testcontainers socket properties also passed from the
verified build output. No `.env` change, broker write, live Telegram request,
remote deployment or push was performed.

## Candidate lifecycle dialogue

The read-only assistant now recognizes questions about the weekly candidate
screening and exposes a `CANDIDATES` topic. `StoredTools` reads a bounded local
view from `ShareIdeas.candidateLifecycleLines`, including NEW/CHANGED status and
the Russian labels for identity, reasons and policy changes. Empty coverage is
explicit. The path performs no broker, web, Telegram or provider request and
keeps the existing private assistant boundary.

## Candidate fund BUY verification

The fund candidate BUY path is now implemented. `FundScreener` exposes exact
catalogue, `SecurityInfo` and TQBR close lookups. `ShareIdeas.candidateBuyContexts`
binds a watched fund to the exact UID, ticker, ISIN, TQBR/RUB quote and lot,
rejects stale or conflicting MOEX data, rechecks IIS and qualified-investor
restrictions, liquidity and factor hard limits, builds an ETF profile, and
preflights one lot through `ProForma`. The candidate contributes a scoped
MOEX `CLOSE_TO` fact with local valuation evidence. `CandidateBuyAdmission`
requires that exact positive RUB close for ETF BUY ideas. Focused digest and
app tests cover metadata lookup, missing close evidence and accepted fund
candidate binding. `./gradlew build --offline` passed after the final ETF
valuation fix, and the full digest/app suites passed with Colima Testcontainers.
The local Compose app was rebuilt and recreated. `invest-app-1` is healthy and
`/actuator/health` returns `{"groups":["liveness","readiness"],"status":"UP"}`.

## Candidate bond BUY verification

On 2026-12-20 commit `4d807e9` completed the screened bond candidate BUY path.
`./gradlew build --offline` passed with Colima Testcontainers system properties,
the focused bond admission tests passed, and the app test suite passed. The
local app image was rebuilt and recreated. `invest-app-1` is healthy and
`/actuator/health` returns `{"groups":["liveness","readiness"],"status":"UP"}`.
The first app-test attempt without the Docker system properties failed only
because Testcontainers looked for `/var/run/docker.sock`; the rerun resolved
`unix:///Users/enzolu/.colima/default/docker.sock` and passed. No `.env` change,
broker write, live Telegram request, push or remote deployment was performed.

## Latest continuation: candidate BUY binding

Screened share candidates with status `WATCHED` can now enter the same local
recommendation path as held instruments. `ShareIdeas.candidateBuyContexts`
selects the largest eligible account, keeps exact candidate UID, broker account,
instrument reference, quote, PE fact and profile, and preflights one lot through
`ProForma`. `DigestInput.modelRequest` adds these bounded candidate facts to the
provider request. `DigestTrades` validates the model BUY against
`CandidatePromotion`, resolves an outside-portfolio quote/profile locally, runs
joint `TradePlan` sizing and stores an official `RecommendationDraft` only when
the result is accepted. Non-BUY candidate responses stay out of recommendation
rows. Candidate identity, account scope, evidence IDs, valuation and pro-forma
guards fail closed.

Coverage added for accepted outside-portfolio BUY, identity/evidence rejection,
typed binding and local pro-forma admission. Candidate BUY contexts for corporate
and government bonds are now admitted only after exact catalogue identity,
board/ISIN/maturity/lot matching, RUB nominal and face currency checks, a
same-session MOEX close, accrued interest and dirty RUB price reconstruction.
Corporate bonds require a fresh confirmed agency rating. All bonds require known
features, liquidity, qualification and pro-forma checks. Bond candidate facts
include scoped `BOND_YIELD`, `CURVE_YIELD` and dirty `CLOSE_TO` observations.
`DigestTrades` uses RGBITR fallback for bonds and rejects bond BUY ideas that omit
either yield fact. Candidate fact IDs use a shared ten-ID stride across share and
bond contexts to avoid collisions within one decision request. Fund candidate BUY
contexts now use the same local identity and pro-forma boundary, with exact TQBR
close evidence and fund-specific restrictions.

The continuation was rechecked after the thesis publication and provider-budget
changes. `/cost` now reconciles provider spend with known local ledger cost.
`./gradlew build --offline` passed with 1,353 JVM test cases, zero failures,
zero errors and one expected skipped test. The app JAR was rebuilt and
`npm --offline --prefix ratings-browser test` passed all 23 browser tests.
the local Compose `app` container was recreated through Colima. The container is
healthy, `/actuator/health` returns `{"groups":["liveness","readiness"],"status":"UP"}`,
and the latest Liquibase changeSet is `056-thesis:invest`.

Host and container `app.jar` SHA-256 both equal
`c9224da7e232a2b79447f0757d3aea48764907c6ec8379adc5507ff415b33ccc`.
No `.env` change, broker write, live Telegram request, remote deployment, push
or merge was performed. The known sanitized Telegram polling
`ResourceAccessException` remains limited to tests that exercise unavailable
external polling.

## Latest continuation: candidate lifecycle and provider budget alerts

Implemented local candidate-state and cost-management foundations. Liquibase
migrations `055-watchlist-candidate-state` and `056-thesis` extend the legacy
manual watchlist without changing manual semantics, add typed screening statuses
(`CANDIDATE`, `WATCHED`, `REJECTED`, `HELD`), score breakdowns, research
timestamps and cooldowns, and add versioned active/retired thesis storage.
Weekly share, bond and fund screens now persist `SCREEN` candidates. After a
complete local exchange research round, verified watch outcomes become
`WATCHED`, explicit exclusions become `REJECTED` with cooldown, and incomplete
or failed research leaves candidates outside the manual watchlist. Preview runs
do not publish candidate digest lines or mutate official lifecycle rows.

Official recommendation theses now publish into `thesis` only when the final
Telegram part reaches `SENT`; previews, failed deliveries and partial runs do
not create active thesis rows. New official versions retire the prior active
version atomically.

Added a typed candidate BUY guard requiring research, valuation, verified
support, complete profile and accepted pro-forma evidence. Current screening
integration only promotes safe WATCH outcomes. No candidate can become BUY from
score or incomplete evidence.

Added optional OmniRoute management budget reads. When
`invest.digest.omniroute.management-enabled=false` (default), no management
request is made. When enabled with `apiKeyId` and `managementApiKey`, `/cost`
shows provider rejections and a warning at the returned threshold. The
management key is never logged or persisted.

Verification for this continuation:

- `./gradlew build --offline` passed.
- Opt-in `BootJarSmokeTest` passed all 3 cases.
- Docker app rebuilt and healthy. `/actuator/health` returned `UP`.
- Liquibase tip is `056-thesis`; host/container `app.jar` SHA-256 both equal
  `72ebb603e1403b66539f82e3cad6987617ba9eed591bc449500b08a14f4792d9`.
- Known sanitized Telegram polling `ResourceAccessException` remains. No live
  Telegram request, broker write, `.env` change, remote deployment or push was
  performed.

## Verification refresh

On 2026-12-20 the complete local verification was rerun with Colima:

- `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock ./gradlew --offline test --rerun-tasks` passed with 1,345 JVM tests, 0 failures, 0 errors and 1 expected skipped test.
- `RUN_BOOT_JAR_SMOKE=true ./gradlew --offline build test --rerun` passed, including all 3 opt-in `BootJarSmokeTest` cases.
- `npm --offline --prefix ratings-browser test` passed all 23 browser tests.
- The local Compose app was rebuilt and recreated. `/actuator/health` returned `{"groups":["liveness","readiness"],"status":"UP"}` and Liquibase reported 54 previously applied changesets.
- Host and container `app.jar` SHA-256 both equal `3336ccc51b46af4cd583b5aa6bff624e96594dd03540b4c20489b360a4810347`.

The only known test noise remains sanitized Telegram long-poll `ResourceAccessException` messages from unavailable external polling. No `.env` change, broker write, Telegram live request, remote deployment or push was performed. The mandatory Stage 1 contract remains complete. Remaining coverage-map rows are explicit evidence boundaries or deferred later-stage work.

## Latest continuation

Added a bounded read-only T-Invest consensus adapter. `TinvestConsensus` pages
`GetConsensusForecasts` with a fixed limit, validates timestamps, currency,
target ranges and recommendation counts, keeps the newest unambiguous row per
instrument and exposes typed analyst estimates through `ConsensusSource`.
The provider bean is wired into the due fundamentals refresh. Invalid rows are
discarded and consensus remains estimate-only evidence.

Completed the consensus path through storage and digest projection. `FundamentalsMonitor`
requests consensus only for successfully loaded due fundamentals, rejects identity and
currency mismatches, preserves valid fundamentals when the optional provider fails and
restores the interrupt flag on interruption. Migration `054-fundamentals-consensus`
stores typed consensus JSONB in `fundamentals`; PostgreSQL round-trip and Liquibase
rollback tests cover it. `StoredFactSheet` emits target price, target range,
recommendation counts and recommendation code as scoped T-Invest estimate facts. Future
or invalid forecast dates are omitted, and the trading-evidence whitelist remains
unchanged. Added monitor, fact projection and renderer regression tests. No Telegram
digest request, broker write, remote deployment or environment-file change was made.
Full `./gradlew build --offline` passed with 1259 JVM tests and zero failures. The
opt-in BootJar smoke suite passed all three cases. Docker app was rebuilt and recreated,
`/actuator/health` is `UP`, host and container JAR SHA-256 are both
`cd88cbe5471f2ef05a82a0a2646451cd7a24ebdb9f88f53fe4e004f658573181`, and Liquibase is
at `054-fundamentals-consensus`.

Added local commodity macro triggers for stored Brent, Gold and Natural Gas futures.
The repository now exposes bounded history. A trigger requires exact adjacent expected
trading dates, the same security code and the same contract date, with a strict move over
4 percent for Brent and 2 percent for Gold or Natural Gas. A front-month roll suppresses the event instead of comparing different
contracts. Commodity headlines match locally under a dedicated `COMMODITY` topic and do
not request unsupported external price verification. Added digest and PostgreSQL
regression coverage. No Telegram digest request, broker write, remote deployment or
environment-file change was made.

Extended macro move detection and local headline verification to EUR/RUB. Stored CBR
EUR fixings use official R01239 series, require adjacent fixing dates and a strict
two-percent move, and remain independent from USD/RUB and CNY/RUB. Public research
verification accepts only the fixed CBR EUR endpoint and validates both dates, identity,
nominal and values. Added digest and market-data regression coverage.

Aligned the Brent trigger with §8.3. Brent now requires a strict move over 4 percent;
Gold and Natural Gas keep the 2 percent extension threshold. Added a boundary regression
for a 3 percent Brent move.

## Stage 1 completion audit

The approved Stage 1 path is implemented and locally verified. Deterministic collection,
portfolio analytics, market and macro evidence, event research, policy checks, candidate
screens, constrained commentary, Telegram routing, delivery recovery, archive persistence,
and read-only assistant paths are covered by executable tests. Candidate promotion,
provider-management alerts, broad open-web extraction, intraday alerts, and trading remain
explicit boundaries from the coverage map or later stages, not unfinished changes to the
approved Stage 1 contract.

Latest verification after the EUR and Brent updates:

- 1,264 JVM tests passed with 0 failures and 0 errors.
- 3 opt-in `BootJarSmokeTest` cases passed on disposable PostgreSQL.
- 23 `ratings-browser` tests passed.
- Docker app rebuilt and healthy. `/actuator/health` returned `UP`.
- Host and container JAR SHA-256 matched at
  `3336ccc51b46af4cd583b5aa6bff624e96594dd03540b4c20489b360a4810347`.
- PostgreSQL remains at Liquibase `054-fundamentals-consensus`.

No `.env` change, broker write, Telegram live request, remote deployment, push or merge
was performed in this continuation.

Added read-only FORTS front-month commodity observations for Brent (`BR`), Gold
(`GOLD`) and Natural Gas (`NG`). The adapter validates the public security
catalogue, selects the nearest unexpired contract by `LASTTRADEDATE`, reads its
latest close and keeps the previous close for a local change. Sync persists one
latest observation per commodity and `/market` renders close, change and
contract expiry. Liquibase migration `053-market-commodity-futures` adds the
table. Full `./gradlew build --offline` passed, all three opt-in
`BootJarSmokeTest` cases passed, Docker health is `UP`, host and container JAR
SHA-256 are both
`7cd7f6784f811b95ca4f283841fe69dbc91c70f097292b438d723389ca0b49e7`, and
Liquibase is at `053-market-commodity-futures`. No Telegram digest request,
broker write, remote deployment or environment-file change was made.

Added read-only market breadth for TQBR. The MOEX ISS adapter validates board,
date, ticker, cursor and pagination, counts valid close pairs as advancers,
decliners and unchanged rows, and sums traded value only when every valid row
contains `VALUE`. `MarketDataSync` persists one observation per date through
Liquibase migration `052-market-breadth`; `/market` renders the stored breadth
and turnover without broker or write access. Added domain, adapter, digest and
PostgreSQL regression coverage. Full `./gradlew build --offline` passed, all
three opt-in `BootJarSmokeTest` cases passed, Docker health is `UP`, host and
container JAR SHA-256 are both
`94eaca9f108dcec908ea2d61717aa4bcd071ad00b0c09d9d41bfe801204c1bfa`, and
Liquibase is at `052-market-breadth`. No Telegram digest request, broker write,
remote deployment or environment-file change was made.

Extended the CNY block to MOEX `CNYRUB_TOM` on `CETS`. The read-only market sync
stores this currency series, `/market` exposes its close and daily change beside
the CBR rates, and the snapshot keeps it separate from index rows. Added sync,
overview and renderer regression coverage. Full `./gradlew build --offline` passed.
The Docker app was rebuilt and recreated, `/actuator/health` is `UP`, host/container
JAR hashes match at
`fe19897c3b0875a0e80e29c577ac7bdbdc042aa086bc23cacc0a2ac8101e527e`, and Liquibase
remains at `051-fundamentals-dividend-yield`.

Added CNY/RUB as a first-class macro exchange event. Stored CBR fixings now support
strict two-date CNY windows through `R01375`, public research validates the same
official XML identity and values, and event rendering, headline matching, research
ranking and digest fact verification label CNY separately from USD. Added regression
coverage for the CNY parser and event path. Full `./gradlew build --offline` passed.
No Telegram digest request, broker write, remote deployment or environment-file
change was made.

Ordinary digest previews now persist bounded research replay metadata in the existing
archive JSON. After a process restart, the latest fully delivered preview can reuse its
local research lines and verified/withheld fact IDs when the current snapshot, policy and
instrument map match a SHA-256 fingerprint. The replay ignores capture-time drift, never
reads a preview that is not `SENT`, and is bypassed by `fresh`, test previews and official
runs. No raw page payload, provider request or response is persisted. Added digest unit,
JSON round-trip and PostgreSQL delivery-boundary coverage. Archive schema version 3 is
used only when replay metadata is present; older archives remain readable.

The same archive JSON now preserves the complete structured local run state when present.
That section includes reviewed UIDs, the run-local UID map, validated recommendation
drafts and local trade close, trigger and review rows. Lifecycle rows remain excluded from
provider requests and are still published to their normalized PostgreSQL tables in the
same render transaction. Schema version 4 is used only for this structured state.

Verified share valuation is now wired into the digest. A positive current-week
T-Invest fundamentals sample creates scoped `FactMetric.PE_RATIO` and/or
`FactMetric.DIVIDEND_YIELD` facts for a held share. Both facts keep the portfolio
snapshot time as `observedAt` and the broker fundamentals check time as `fetchedAt`.
Samples outside the current Moscow week, non-positive valuation values, bonds and
other instrument types create no share valuation fact. Rendering shows P/E as a
multiple such as `8,50` and dividend yield as `6,25 %`. Share BUY accepts either
fresh local valuation fact as evidence. Bond BUY keeps separate `BOND_YIELD`
evidence. Migration 051 adds the optional dividend-yield column while preserving
older fundamentals rows.

Added regression coverage for scoped projection, weekly freshness, P/E rendering,
share BUY valuation evidence and the bond boundary. The app integration test's
manual digest-runner call now supplies `FundamentalsHistory`.

Continuation verification on 2026-12-20 passed `./gradlew build --offline`, the
focused broker, digest and PostgreSQL tests, and all three opt-in
`BootJarSmokeTest` cases. The local Docker app was rebuilt and is healthy with
`/actuator/health` `UP`; Liquibase is at `051-fundamentals-dividend-yield`, and
host/container JAR hashes match. No new Telegram digest request was sent because
the known long-poll `DELIVERY_UNKNOWN` condition remains unchanged.

Closed Plan 7's remaining delivery and verification steps. The core binding of validated
held-instrument decisions to the official digest is complete for supported evidence: local
portfolio facts, instrument-specific bond valuation, compatible price units, benchmark
snapshots, recent operations, joint sizing, review transitions, trigger/expiry replay and
`/why` all flow through the same immutable digest run. The synthetic Spring/PostgreSQL
integration path verifies an official SENT run, persisted recommendation, owner-private
Telegram reads and duplicate suppression. Preview runs remain isolated and do not publish
trade rows. New Telegram `/digest` traffic was not generated because the known long-poll
network condition still produces ambiguous delivery outcomes.

Share BUY proposals without a verified valuation fact remain blocked. Positive
current-week T-Invest P/E and dividend yield are supported valuation sources.
Broader share valuation sources remain an explicit later boundary and are not
inferred from price movement or a daily close.

Connected local `POLICY_BREACH` and `DRAWDOWN` signals to the shared digest
research ranking. `AccountAnalysis.policyResearchSignals` derives them from
already calculated policy deviations and drawdown alerts. `ResearchCommand`
adds the signals only while assembling the local digest ranking. Headline
matching skips these account-level signals, and they never consume the weekly
candidate budget, become recommendations or enter provider input. Added
mapping, ordering and digest integration tests. Updated the stage 1 coverage
map.

Extended CandidateLifecycle with a canonical local fingerprint. Weekly ranking now
detects ticker, ISIN, screening-reason and category-specific evidence changes even
when score stays equal. Share, bond and fund fingerprints include the fields that
drive their local screens. Migration 050 stores the fingerprint with the existing
duplicate-safe weekly transition. Legacy rows with an empty fingerprint retain
score-only compatibility. The fingerprint never enters provider requests or bot
output. Added app, digest and PostgreSQL round-trip coverage.

Added a deterministic shared research ranking for official digest output. Holding
events rank before locally persisted weekly share, bond and fund candidates. Candidate
rows are read without selection or research work, filtered against current holdings,
watches, current policy exclusions and persisted exclusions, and deduplicated by UID. Output is capped separately
from the weekly candidate budget, escaped for Telegram HTML, and never becomes a
recommendation or provider input. Added digest and app tests for ordering, tie-breaks,
duplicate identities, HTML escaping, blocked/excluded rows and preview isolation.
Migration 049 adds a duplicate-safe CandidateLifecycle history for visible weekly
candidate transitions. Official digest rendering records NEW, UNCHANGED or CHANGED
rows only after rendering succeeds. Preview rendering never writes lifecycle rows.
Verified locally with `./gradlew build --offline`, then all three
`BootJarSmokeTest` cases with `RUN_BOOT_JAR_SMOKE=true`. Docker app is healthy, its
JAR SHA-256 matches `app/build/libs/app.jar`, and Liquibase is at 050. AyuGram shows
the existing test previews, but Telegram still reports DELIVERY_UNKNOWN for new
`/digest test` attempts because long polling remains affected by the known network
condition. No additional ambiguous preview was sent during this continuation.

The coverage map now marks shared ranking and durable lifecycle state as implemented.
Candidate rows remain research context only. Candidate notices show transition labels
in the existing official research ranking. Excluded and held rows are filtered before
lifecycle persistence. Identity, reason and category-specific evidence diffs are
included in the local fingerprint.

Final verification on 2026-12-20 used Colima with sequential Gradle workers:
`./gradlew build --offline` passed, the three opt-in `BootJarSmokeTest` cases passed,
and the full `:app:test` suite passed. The rebuilt Docker app is `healthy`, its
`/actuator/health` response is `UP`, and host/container `app.jar` SHA-256 is
`b1b2457e36789dc7a4ea3945d7caefff1d1b65347cbe1d5666e683920f4d31f7`. Telegram
polling still logs the known sanitized `ResourceAccessException`; no new digest
delivery was attempted.

Current verification for this continuation: `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock
TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock ./gradlew build --offline`
passed. The three `BootJarSmokeTest` cases passed with the same Colima settings.
Docker app health is `UP`, host and `/app/app.jar` SHA-256 are both
`95dc997643791afe18acd5e1dd9fe1bb51612400860bd84f3278132ec4d05e70`, and the local
database is at `050-candidate-lifecycle-state`.

## Resume here

Continuation completed on 2026-12-19. Trade review rendering now keeps prior
terms local and visible for MODIFIED and CANCELLED reviews. Modified rows label
the replacement terms explicitly in the official digest. Observation history
loads the linked prior recommendation for `/why`, together with the review kind
and local reason, so `/why` renders both current and prior terms without adding
anything to the provider projection. Added renderer and PostgreSQL integration
coverage. `./gradlew build --offline` passed with 1301 JVM tests and no test
failures. The opt-in BootJarSmokeTest was then run explicitly with
`RUN_BOOT_JAR_SMOKE=true` and all three smoke cases passed. Docker app is
healthy with a matching packaged JAR and migrations through 049. Telegram Web
accepted `/digest test`, but this run did not receive a reply because the
container's Telegram long poll continued to hit the known ResourceAccessException
network condition. No environment file, broker write, or server deployment was
changed.

See [coverage](docs/superpowers/plans/2026-12-19-stage-1-coverage.md).
Assistant, StoredTools and OmniRouteAssistant cover private free text and /deep.
Only supported topics are recognized. Deterministic commands keep precedence.
Local snapshot queries do not call the broker. Research uses a fixed MOEX feed
and verifies the last matching headline. Migration 047 expands the shared
ledger. Migration 048 keeps ten normalized question and answer pairs for
the single private owner. Local reads always repeat. Only anonymous successful
explanations are reused for up to ten minutes, separated by tier and focus.
Use ASSISTANT_OMNIROUTE_ENABLED independently from ideas or digest. Keep it
off by default. Never send text, symbols, values or tool arguments to that route.
The provider receives qualitative flags for general explanations only.
Verified on 2026-12-19 with 1299 JVM tests and 23 ratings-browser tests,
no skips. Disposable JAR startup passed. Docker UP, matching JAR and
047–048 applied. Temporary Compose opt-in with cx/gpt-6.2-sol and high
effort on /deep. Telegram Web showed two market explanations, one cached
follow-up and both groups in /cost. Read-only counts confirmed three turns,
one successful ASSISTANT and one successful DEEP with usage and price.
These are reported costs, not proof of provider debits.

See [Plan 7](docs/superpowers/plans/2026-12-19-plan-7-recommendations.md).
Digest-decisions-v7 accepts up to three proposals for existing RUB holdings.
PriceLevels are response-only and require TQBR for range or invalidation.
The local reference remains the issuing snapshot. Budget at the adverse bound.
Recheck buys without conditional sales before validating the complete plan.
DigestTrades scopes evidence to the same account and instrument, runs TradePlan
per account and requires current prices, operation sync and a benchmark.
Sales require LIMIT_EXCESS. Fixed bond purchases require BOND_YIELD checked
against local fixed metrics and a same-day curve citation. The model cannot
supply broker ids, lot sizes, snapshot prices, accepted overrides or operation data.
The provider remains opt-in. Keep the policy draft until owner approval.

Private /why uses 1–3 for WatchEntry from 039 and 4–6 for accepted trades.
The journal from 040–042 stages official terms and closes alongside message
parts. Only SENT publishes. Match after finished_at even if a sale removed
the instrument. Read /why from the original issue after expiry or execution.
Never infer bond execution money from points. Keep previews isolated and
/digest fresh independent of delivery recovery. Check StoredFactSheetTest,
JdbcDigestRunStoreTest, DailyDigestIntegrationTest and OmniRouteDecisionAdapterTest.

Migrations 043–045 add main-session extrema, terminal reasons and delivered
trigger confirmations. Replay requires complete matching sessions. MarketDataSync
repairs up to three missing days per unsettled conditional instrument per sync.
Use the 19:00 Moscow cutoff as confirmation time. Keep trigger price unknown.
A same-session stop wins over a range hit. Never infer intraday execution order.
Verification of v6 on 2026-12-19: 1283 JVM + 23 ratings-browser passed,
zero skips. Boot JAR smoke used disposable PostgreSQL. Local Docker app UP,
matching JAR, 043–045 applied. Owner /digest test returned PREVIEW SENT
and the Telegram Web footer after the update. Polling still had intermittent
network failures. A temporary end-to-end TLS relay used host IPv6.
Earlier DELIVERY_UNKNOWN preview was not resent. Range and /why 4 were
tested on synthetic holdings with DailyDigestIntegrationTest only.
DividendSignals maps same-UID broker dividend revisions to CUT, RAISED
and CANCELLED at check completion. A failed check blocks event replay.
Migration 046 stores linked reviews without changing the model input.
Do not reset delivery time on UNCHANGED or stage MODIFIED if sizing failed.
Compare subsequent BUY rationale without fact numbering and require newer facts.
Only local checks can bind a proposal to prior terms. The model cannot see
those terms. Review behavior is tested with synthetic proposals. See the map.
Verified v7 on 2026-12-19 with 1286 JVM tests and 23 ratings-browser tests,
zero skips, including Boot JAR startup on disposable PostgreSQL. Local Docker
app UP with matching JAR and migration 046. Owner /digest test reached
PREVIEW SENT. Confirmed header and footer in Telegram Web. Research still
reported a warning and intermittent polling errors persisted. No live trades
or generated review evidence inferred from the preview.

Start with the [Stage 1 coverage map](docs/superpowers/plans/2026-12-19-stage-1-coverage.md)
before picking a design item. Check the named tests and any newer changes. Per-report
research caps, event ranking, daily OmniRoute accounting and holding rotation exist.
The weekly agency budget already exists in migration 021. Keep the candidate count
separate. EventQueryPlan now covers fixed sources in /news, /news events and private
digests. Keep the two-query allowance for the two highest ranked displayed events only.
/news web checks the Interfax business index and up to two articles without a provider.
/news web search adds one metered OmniRoute search if enabled. Only canonical article
IDs enter discovery. The first article can use the third page for KEY_DECISION. Compare
only the reported action and final rate to the official release on the same Moscow date.
/news web index reserves that slot for an IMOEX close pair. Default news and digests can
check the same main-session statement if the rate is absent or the digest already tried
the exact pair. Keep point and percentage outcomes independent.
/news web fx checks official USD, EUR and CNY targets from the newest currency article.
Default news and private digests also check them if that article comes first.
Reuse a previous CBR table attempt within the same digest, even after failure.
See .claude/rules/market-data.md for date, quote and unit constraints.
Private digest research adds at most one Interfax article after event and market checks,
subject to the remaining budget and capturedAt. No provider search or model input changes.
KeyRateReport now checks the next CBR meeting and Moscow publication time in the
same release. /news macro, /news keyrate and private digest research share these
rules. DigestMarketChecks caches failed attempts too. See .claude/rules/market-data.md.
WeeklyCalendar adds indicative CPI and OFZ slots to /news macro and private digest
research. Check the two fixed public channel pages last, subject to the same budget.
See .claude/rules/market-data.md. Weekly CPI supports cross-month periods.
OfzResults separates Minfin publication dates from the next indicative auction.
It reads the same page and recognizes a subset of PD, PK, additional placement
and failed indexed issue notices. OfzAnnouncements verifies one or two MOEX issues
against ISS placement tables on the slot date and preceding day. Display collection
windows only for a complete set, sorted by start time. A matching Minfin
cancellation wins. The direct command can read the latest 50 items, while the
button and private digest reuse the report feed. No pagination or provider calls.
Migration 038 stores normalized public CPI observations, auction announcements
and cancellations. /news macro history reads only this archive. Macro reviews
and official digest rendering populate it from existing responses. No preview
writes. Fixed holidays and non-session warnings do not predict replacement dates.
Use invest.market.cpi-moves and auction-moves for explicit one-off exceptions.
See the coverage map before adding publishers or extending profile budgets.

Migration 037 adds digest_headline_review. Rotation uses free slots in the same five-event
plan, with no new feed requests in the digest. The history starts empty. A completed
two-feed title scan counts even without a match. Only displayed holdings in SENT official
runs advance the ten-session clock. /news events, /news buttons and previews cannot advance it.
See .claude/rules/market-data.md for the matching and delivery boundaries.

Migration 036 adds llm_call. /cost reports today's local reservations in Moscow time.
All configured routes use CallMeter, including /search. A missing result still counts.
See README for optional per-model prices and .claude/rules/secrets.md for the persistence
boundary. Optional provider management reads now show rejection and threshold warnings,
and reconcile provider spend with known local ledger cost without changing admission.

Read `AGENTS.md` and `CLAUDE.md`. Check `git status --short --branch` and `git log -3 --oneline` before starting. The integration target is local `main`. Preserve unrelated working tree changes; do not stage `.superpowers/`, `.idea/`, personal config or secrets. A Git checkout does not include local credentials, runtime overrides or the owner's database.

The owner approved combining the period financial report with stage 6.1.5 daily reconstruction. The report is implemented and deployed locally. The owner authorized local testing in the bot chat. Review remaining coverage gaps below before making further changes. A manual check for the owner: `/income 01.12.2026 15.12.2026`, then «По бумагам» and a numbered ticker. Use only the authorized owner bot chat for live command checks. Do not request a new broker sync just to test.

## Live Telegram verification

Migrations 041–042 applied locally. App UP and JAR matched. Full build including
boot JAR smoke passed 1279 JVM and 23 ratings-browser tests without skips.
The first overlapping focused app run lost RunReply$ManualCap during a jar
rebuild. The sequential suite passed. Telegram Web /why 1 showed archived
evidence. /why 4 correctly reported no proposal in the latest delivered issue.
The first /digest test hit TLS before the network interceptor after one reconnect.
Leave DELIVERY_UNKNOWN unchanged. Polling experienced intermittent failures.
No live portfolio facts were sent to a model for this check.

On 2026-12-19 Telegram Web /digest test returned a fresh labelled preview through
the footer with model disabled. The new bond section was absent in this live issue.
BondWatchTest and JdbcDigestRunStoreTest cover eligible events and archive semantics
on synthetic data. Full build passed 1275 JVM and 23 ratings-browser tests without
skips. Docker app UP, packaged JAR matched, migration 040 applied. Next connect
verified valuation evidence, execution inputs and combined sizing to issued decisions.

On 2026-12-19 Telegram Web /why 1 returned a prior official observation with
arguments, uncertainty and evidence. /digest fresh respected a prior unknown
delivery and did not resend. Fresh research and preview reuse were checked
with synthetic sources. Local app UP, JAR matched, 1259 JVM tests and 23
ratings-browser tests passed without skips. No new provider route was enabled.

On 2026-12-19 Telegram Web /news macro and /news macro history passed after
polling recovered from TLS failures. The new archive started empty. Telegram
and PostgreSQL showed six weekly CPI posts and both dates in Minfin 9641.
The November 7 post retained the October 27 to November 2 period. Local app UP,
JAR matched, migration 038 applied once. All 1253 JVM and 23 ratings-browser
tests passed without skips. Dated moves and preview isolation used synthetic
data. Rosstat site returned 403 and Minfin 503. No automatic date substitutions.

On 2026-12-19 Telegram Web /news macro and /digest test showed the December 23
cancellation without bid windows, plus weekly CPI and the December 9 results.
Two previews hit pre-POST TLS failures and stayed DELIVERY_UNKNOWN. The next
fresh preview reached the chat with both parts SENT. No stored part was retried.
A loopback replay through the built JAR and ResearchCommand.macro used recorded
ISS listings and articles 104876, 105076, 106566 and 106814. All seven windows
matched the corresponding issue, with one list and one detail read per notice.
Local app UP with matching JAR. All 1248 JVM and 23 ratings-browser tests passed
without skips.

On 2026-12-19 after the MOEX announcement update, Telegram Web /news macro and
/digest test showed the December 23 cancellation, December 9 placement results
and weekly CPI. Polling recovered after connection failures. The first ordinary
reply failed, so only /news macro was repeated. Both parts of the single test
preview were SENT. No current positive notice was available. Saved ISS notices
106566 and 106814 covered the tables, and a synthetic feed covered the digest.
Local app UP with matching JAR. All 1245 JVM and 23 ratings-browser tests passed
without skips.

On 2026-12-19 Telegram Web /news macro and /digest test both showed Minfin post
9642 with the two floating issues, exact face amounts and weighted prices, plus
the December 23 cancellation and weekly CPI. Read-only inspection confirmed
both preview parts SENT. Local app UP with matching JAR. All 1240 JVM and 23
ratings-browser tests passed without skips. Cross-month CPI and additional
placements were checked on recorded notices, year rollover on synthetic data.

On 2026-12-19 Telegram Web /news macro showed Rosstat post 4161 (weekly CPI
100.25% for December 8 to 14), the indicative December 23 slot and cancellation
of that day's OFZ auctions per Minfin post 9641. Direct agency homepages returned
403 and 503. The saved /digest part included both items, but delivery was UNKNOWN.
A later request returned that status without another send. Do not retry that part.

The ignored local Compose override enables /digest test with DIGEST_TEST_ENABLED
and sets DIGEST_MANUAL_CAP to zero. A first fresh preview failed during TLS before
the network interceptor. The older failure had no transport diagnostic and remains
unexplained. After adding a single pre-POST reconnect, a new /digest test reached
Telegram Web with the test label, weekly CPI, OFZ cancellation and final portfolio
link. The log confirmed the reconnect ran. Read-only inspection showed one SENT
part and both previous DELIVERY_UNKNOWN runs unchanged. Polling also experienced
intermittent failures and recovered through its existing backoff. Check the latest
command before sending another. Local app UP, running JAR matched the build.
All 1235 JVM and 23 ratings-browser tests passed without skips, including the
boot JAR smoke test, private command routing and one-POST transport checks.

On 2026-12-19 Telegram Web /news macro and /digest both showed the next CBR meeting
on 2027-02-12 with planned decision publication at 13:30 Moscow time. The digest
arrived in full with research enabled and digest OmniRoute disabled. Pending states
and /news keyrate extraction isolation used synthetic tests. All 1222 JVM tests and
23 ratings-browser tests passed without skips. The local app returned UP and its
JAR matched the build.

On 2026-12-19 Telegram Web /news web fx and /digest both matched Interfax 1137595
against the 2026-12-19 CBR daily table (USD 83.4458 and EUR 89.3788). The live
yuan quote was excluded. The full digest arrived with the local manual cap set to
zero. Conflicts and official CNY used synthetic fixtures. All 1218 JVM tests including
packaged startup and 23 ratings-browser tests passed without skips. The local app
returned UP and its JAR matched the build.

On 2026-12-19 Telegram Web /news web index flagged the 2026-12-18 discrepancy
between Interfax 1137593 (2176.36) and SNDX/IMOEX (2176.04). The ISS change
of -0.91% matched the reported -1% after rounding. /news web retained the rate
comparison. /digest hit the daily manual cap. The integration test covered delivery,
and MacroNewsTest covered pair reuse with the rate decision. All 1212 JVM and
23 browser tests passed without skips. The local app returned UP and its JAR matched.

On 2026-12-19 Telegram Web /news web and /digest both showed the Interfax market
article and the matching CBR decision dated 2026-12-18 to retain 14.00%. Research
was enabled and digest OmniRoute disabled. The local app returned UP and its JAR
matched the build. All 1208 JVM tests including packaged startup and 23 browser tests
passed without skips. Conflicting rates and actions used synthetic fixtures.

On 2026-12-19 Telegram Web /news web returned two timestamped Interfax articles
(1137593 and 1137498) with quotes and the single-source notice. The optional
/news web search route used a synthetic HTTP server and a fake ledger in tests.
No live provider request was made for this check. All 1204 JVM tests including
packaged startup and 23 ratings-browser tests passed without skips. The local
app returned UP and the running JAR matched the build.

On 2026-12-19 Telegram Web /news events returned the event section with rotation,
incomplete data and no matching titles after the query planner update. Priority under
a tight page cap, two-source checks and skipped matches used synthetic tests. All
1198 JVM tests including packaged startup and 23 ratings-browser tests passed without
skips. The local app returned UP and the running JAR matched the build.

On 2026-12-19 Telegram Web /news events showed the new planned headline check
after migration 037. It flagged incomplete event data without a feed outage notice.
Official history, recovery, partial feeds and ten-session timing were tested with
synthetic data. All 1192 JVM tests and 23 ratings-browser tests passed without skips.
The local app returned UP and its JAR matched the build.

On 2026-12-19 the owner bot answered /cost in Telegram Web with 0 of 80 calls
and an empty-day notice after migration 036. No paid request was made for this
check. Loopback HTTP tests cover provider usage and prices. Disposable PostgreSQL
granted exactly three reservations across ten concurrent attempts at a cap of three.
All 1188 JVM tests including packaged startup and 23 ratings-browser tests passed.
Local app health was UP and the running JAR matched the build.

On 2026-12-19 Telegram Web /news events returned the event section after the TTM
update. It flagged incomplete comparisons and no matching headlines. A positive
TTM match was tested with synthetic data only. Local app health was UP and the
running JAR matched the build. All 1181 JVM tests including packaged startup
and 23 ratings-browser tests passed without skips.

On 2026-12-19 Telegram Web /digest showed the new check section and a matching
2026-12-18 key rate. The saved USD, EUR and CNY rates from 2026-12-18 lacked
confirmation. /news macro showed both current tables dated 2026-12-19 with three
matching rates. The local Compose app was healthy with research on, automatic
delivery and digest OmniRoute off. The v4 model payload was checked with synthetic
facts and loopback HTTP only. All 1177 JVM tests including the disposable boot smoke
and all 23 ratings-browser tests passed.

On 2026-12-19 the local Compose override enabled DIGEST_RESEARCH_ENABLED for the private
bot. Automatic scheduling and digest OmniRoute remained disabled. The rebuilt app was
healthy and its JAR matched the local artifact. Telegram Web /digest returned a preview
with the event section, incomplete coverage, an unavailable comparison and no matching
headlines. The positive article, mirror conflict, market theme and retry cases used
synthetic data. All 1171 JVM tests including the disposable boot smoke and all 23
ratings-browser tests passed. No scheduled send was triggered.

On 2026-12-19 the local Compose app passed health after the research budget update.
Telegram Web /news macro and the new button on a fresh /news report both returned
the CBR decision dated 2026-12-18 and matching USD, EUR and CNY tables. Test fixtures
verified no provider calls, reuse on repeated clicks, partial outages and limit enforcement.
All 1167 JVM tests including the disposable PostgreSQL boot smoke and 23 browser tests passed.

On 2026-12-19 (Samara), Telegram Web returned /market before the update. After rebuilding only
the local app with the existing Compose override, health was UP. /news showed both publishers
and one market-themed title. The event button and /news events both reported incomplete coverage,
missing comparable IMOEX, RGBI, USD/RUB and key-rate data and one unavailable issuer comparison.
Neither path had matching event headlines. Priority, shared article limits and failure reuse were
verified with synthetic fixtures. The full Gradle run passed all 1162 tests including the boot jar
smoke test. The ratings browser passed all 23 tests.

On 2026-12-18 the owner chat was checked through AyuGram against the local Docker app. `/market` returned the market summary and `/news` returned the stored price-move and publication sections. The first `/income 01.12.2026 15.12.2026` attempt correctly showed that the command was unavailable while the default `CORPORATE_EVENTS_ENABLED=false` was active. A temporary Compose override enabled that feature, disabled all collection, corporate-event, financial and rating cron jobs, and disabled market sync on startup. With that local-only override, `/income 01.12.2026 15.12.2026` rendered the report, «По бумагам» opened a three-page list, and `1. TATN` opened the instrument detail page. The override was removed afterward, the app was recreated with the normal Compose configuration, and the container returned healthy. No remote deployment or broker write was performed.

During the first UI attempt, AyuGram's slash-command autocomplete submitted `/portfolio` before the command was re-sent using paste. That triggered one read-only broker sync. No trade or other broker write occurred. Future live checks should paste slash commands instead of confirming the autocomplete suggestion.

After the catalogue-fallback change, the rebuilt local app passed a fresh AyuGram `/market` smoke check. The response contained the stored indices, CBR rates and G-curve. The check used a pasted command and did not request a broker refresh.

## What changed

- On 2026-12-18 the MOEX history client now rejects a page whose row count is smaller than the ISS cursor promises. Without this check pagination could advance past omitted rows and leave a silent price-history gap. A regression test covers the malformed page. Full local verification passed with 1159 JVM tests (0 failures, 0 errors, 1 opt-in boot-smoke skip) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. AyuGram AX inspection timed out twice after restart, so no new Telegram command was sent in this run. No push, remote deployment or broker write was performed.
- On 2026-12-18 CBR official FX responses now fail closed when they contain mixed or future dates or duplicate currency rows. CBR key-rate responses now reject dates outside the requested range and duplicate dates before persistence. Regression tests cover duplicate FX and key-rate rows. Full local verification passed with 1158 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. The packaged app JAR SHA-256 is `a176175a37069aabd86a135a61bde92be6350c5fbdfbf63c4bf7c09fe26322d4`. A fresh AyuGram AX inspection timed out after restart, so no new command was sent in this run; the previous `/market` smoke remained successful. No push, remote deployment or broker write was performed.
- On 2026-12-18 `MarketDataSync` now rejects duplicate valid MOEX history rows for one security, board and trading date before persistence. The whole response becomes a warning, so an arbitrary row cannot overwrite another close. A regression test covers the normal sync path and the same validation is used by bounded gap repair. Full local verification passed with 1155 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. AyuGram `/market` returned the stored market overview after the restart. No push, remote deployment or broker write was performed.
- On 2026-12-18 `PortfolioSync` now treats unexpected instrument-catalogue adapter exceptions as unresolved catalogue coverage instead of aborting the account sync. The stored snapshot and operations remain available for the read-only portfolio fallback, and the next sync can retry the lookup. A regression test covers a malformed non-broker exception. Full local verification passed with 1154 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. No push, remote deployment or broker write was performed.
- On 2026-12-18 G-curve collection now persists only points dated to the requested MOEX session, both in regular refresh and gap repair. A mismatched publication date is discarded instead of contaminating another session. A focused regression test covers the response. Full local verification passed with 1153 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. No push, remote deployment or broker write was performed.
- On 2026-12-18 `MarketDataSync` now rejects MOEX security-info and bond-schedule responses whose `secid` differs from the request. The collector records a warning and leaves storage unchanged for that response. A focused regression test covers both reference-data paths. Full local verification passed with 1152 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. No push, remote deployment or broker write was performed.
- On 2026-12-18 `MarketDataSync.syncBars` now validates every MOEX history row before persistence. It keeps only rows matching the requested `secid`, board, quote unit and inclusive request dates, so an unrelated or out-of-range response cannot contaminate the market-bar series. A focused regression test covers mismatched identity, unit and dates. Full local verification passed with 1151 JVM tests (0 failures, 0 errors, 0 skipped) and 23 ratings-browser tests. The app image was rebuilt and restarted locally; `/actuator/health` returned `UP`. No push, remote deployment or broker write was performed.
- Last committed foundations: `4bd7442` (account FIFO, verified unit changes, split-aware returns) and `651cd76` (historical dividend ownership). Design references: `docs/superpowers/specs/2026-12-14-plan-6-1-3-instrument-history-design.md` and `docs/superpowers/specs/2026-12-14-plan-6-1-4-dividend-ownership-design.md`. They predate the current report changes. Stage 1 scope: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.
- `/dividends`: compact monthly estimates, year-to-date cash, rolling 90 Moscow dates, recent credits, history and details. A reference close or creation time alone is not a payout revision. An early booked credit can suppress a duplicate forecast without proving ownership or a link. Legacy estimates stay separate from expected cash and the digest. Only the main dividend action may refresh the portfolio, reusing eligible snapshots under 15 minutes old and backing off for a minute after errors or partial refreshes.
- `/income`: reads saved data only. YTD by default, both dates inclusive in Moscow, custom `/income DD.MM.YYYY DD.MM.YYYY`, month/year presets, 30/90 days and all stored history. Includes account and currency summaries, payouts, expenses, taxes, fees, daily/monthly results, winners/losers and security details. `Период` reloads local data; other buttons page through the same bounded in-memory report using opaque callbacks. Buttons expire after 30 minutes or earlier on eviction/restart. `/portfolio` explicitly refreshes the portfolio.
- The seven stage 6.1.5 source and test files are `FinancialHistory.kt` and `SecurityHistory.kt` under `analytics/src/main/kotlin/ru/enzolu/invest/analytics/portfolio/`, `FinancialHistoryTest.kt` in the matching test package, `IncomeAnalysis.kt` under `digest/src/main/kotlin/ru/enzolu/invest/digest/analysis/`, `IncomePage.kt` and `IncomeReport.kt` in the sibling `render/` package, and `IncomeReportTest.kt` in its test package. Tracked wiring and tests include `CorporateEventsConfig.kt`, `CorporateCalendarIntegrationTest.kt`, `CorporateCommand.kt`, `CommandRouter.kt`, `Navigation.kt` and `CommandRouterTest.kt`. Read the user-facing financial report section in `README.md` for current semantics.

## Accounting decisions and open coverage gaps

1. Net cash is signed executed dividends and coupons plus signed tax, tax corrections/refunds, broker fees, margin and service charges. It is not total investment profit or a tax declaration. No estimated second tax deduction. Never count dividend transfers twice. Account costs without reliable attribution stay outside individual security rankings.
2. Trading contribution = closing dirty value minus opening dirty value plus signed trade and principal cash. Separate the FIFO realized delta from the change in unrealized profit. Add net cash once. Exclude deposits and withdrawals. Percentage per instrument uses opening value plus purchases, not annualized return. Do not mix currencies. Use `Money`, `BigDecimal`, `Ratio` and Moscow dates.
3. Prefer checked snapshot boundaries without subsequent same-day activity. Legacy observations require a corroborated path; no flag backfill. Historical fallback uses stored same-board MOEX closes, with explicit limitations on unit changes, bond nominal and accrued interest. Never infer transfers from matching tickers or ISINs. Keep reconstructed values out of the existing TWR, digest archive and model inputs.
4. Local read-only verification exercised five periods. Daily and December-to-date results matched the independent change in account value minus signed external transfers. The December opening mark was recovered, not an observed exchange close. Annual cash reconciled, but annual total profit remained **incomplete** due to missing historical quotes, catalogue or movement evidence. The 30-day window lacked marks for an unsupported venue and an amortizing bond. Missing is not zero. Do not publish partial aggregates as complete or substitute a different venue's history.
5. Local follow-up after 57cb545 reduced annual gaps from 18 to 6. Three opening marks are missing, one unsupported venue has a movement discrepancy and two historical UIDs are missing from the catalogue. Alternative identifiers resolve to different UIDs. Combined quantities reconcile at synced checkpoints but cannot establish a conversion date. Require dated evidence before joining histories. See .claude/rules/tinvest.md and .claude/rules/domain-types.md.
6. Full market sync rotates historical quote requests including sold series and repairs missing sessions before the first stored bar. Portfolio sync retries missing historical catalogue entries and rejects broker catalogue responses whose UID differs from the requested current or historical UID. Both have separate three-request repair budgets. Report reads remain local. Financial replay now covers unchanged amortizing holdings between checked marks and narrowly bounded intraday shorts.
7. Next candidates, subject to owner priorities: investigate missing price and instrument history, review legacy and bond boundaries, and verify Telegram usability. 6.1.6 financial issuer breakdown verified via /portfolio in Telegram. The banks policy key still covers the financial sector by default. See .claude/rules/policy.md for the separate issuer mapping. 6.1.7 main sessions and RUB bond T+1 deployed locally. The static 2025-2027 schedule matched all 495 IMOEX sessions through 2026-12-14. See .claude/rules/market-data.md before extending coverage. 6.2 compact /portfolio and stored details verified via Telegram. Fund distributions are a subset of broker dividends in /income. Prompt digest-watch-v3 uses unchanged schema and evidence scope. Local synthetic tests passed, live commentary quality remains unverified. News, dialogue and ideas are in progress. At that earlier point, sandbox and live trading were later stages, and no trading was authorized.

## Research and dialogue increment

- Owner-private `/news` matches first-page MOEX and CBR event RSS titles against saved instruments and manual watches locally. IssuerMentions ranks possible name matches for ten MOEX issuer IDs from stored holdings. CBR results link directly to the original, with no excerpt buttons. No portfolio sync or model. Numbered buttons retrieve only offered articles and compare ID, title and publication timestamp with ISS before quoting. PublicationEvents extracts explicit start dates from four MOEX quote prefixes (trading restriction, risk parameters, index launch, scheduled start of secondary trading). Keep publication age separate. Show the listing decision date independently of the scheduled start. Extract a single explicit positive reference-price limit for main-session restrictions. Only restrictions carry a security code, resolved locally and only if unique. No general claim extraction or price attribution. See README for limits.
- `/news` also scans stored holdings on demand via PortfolioAnalysis.priceMoves. See .claude/rules/market-data.md for strict PRICE_MOVE thresholds and evidence. The first three moves are displayed. Both feeds prioritize same-date matches across all qualifying moves. No push notifications or automated attribution.
- `/position TICKER [BOARD]` and narrowly matched Russian questions about positions, dividends, calendar and income read stored data. Only explicit dividend actions may refresh. News questions use the same public feeds and buttons as `/news`. Guided checks take precedence before any reads. No general agent or chat history yet.
- `/watch`, `/unwatch` and `/ideas` use migration 027 and the single owner's UID-based list. Only explicit additions mutate this list via T-Invest lookup.
- /ideas also shows a separate weekly share shortlist (migration 030). /ideas screen and
  FinancialReviewJob request the same background screen. ShareIdeas checks stored snapshots,
  current policy and watchlist before scheduling and again on display. The first successful
  screen per Moscow week is immutable, including an empty selection. Failed runs back off
  for an hour in memory. ShareScreener ranks the prior trading day's MOEXBMI constituents
  with current broker data and checks up to 12 in depth. See docs/policy.md for the scoring.
  A packaged read-only probe on 2026-12-17 used 100 constituents from 2026-12-16, 78 broker
  rows with positive net income and P/E, 12 detailed reviews and five results under synthetic
  constraints. No personal holdings or watchlist data entered the probe.
  Migration 031 adds an independent immutable bond_screen. ShareIdeas coordinates the shared
  cap, counting saved candidates even if subsequently filtered out. BondIdeas checks the
  allocation, stored RUB maturities within 60 days and current policy. BondScreener uses
  T-Invest Bonds(BASE), previous-session TQOB/TQCB closes and the same-date MOEX curve.
  Only fixed known coupons through maturity are covered. Two-stage public ranking, up to 15
  detailed checks per board and up to 10 TQCB rating checks via IssueRatingSync. Ratings off
  skips TQCB. Earlier share-only weeks are preserved. No new model inputs or manual watches.
  A packaged public probe using 2026-12-16 data reviewed 30 listings, matched 27 descriptions
  and reached 10 simulated rating checks. With no rating proof, five OFZ and no corporate
  issues passed synthetic constraints. This did not test live agency confirmation.
  Migration 032 adds fund_screen. FundScreener ranks buyable RUB TQBR Etfs(BASE) against
  the FUNDS allocation with the share liquidity threshold and relative fixed_commission.
  Check up to 100 histories and 15 descriptions. FundIdeas rechecks policy, factor exposure,
  qualification, IIS and exclusions. ShareIdeas divides remaining slots across needed classes
  in share, bond, fund order. Existing weeks keep their saved slots. See docs/policy.md.
  CandidateResearch (migration 033) checks saved weekly candidates on trading days even when
  no slots remain. /ideas screen and FinancialReviewJob share the same background run.
  /ideas reads stored facts only. MoexCandidateBoard loads at most two fixed public pages
  with a 10 s read timeout and a 2 MB cap per page. Match locally, keep the selective
  retry independent of screen failures and apply active exclusions by UID or ISIN.
  See docs/policy.md for rejection reasons. No new model inputs or trade recommendations.
  CandidateInsights and migration 034 persist two public feeds independently of candidate
  and holding identities. The same background worker fills missing daily MOEX headlines and
  weekly T-Invest TTM figures with separate one-hour failure backoffs. Never reuse this data
  as a held listing observation. The packaged 2026-12-17 probe returned 245 listings including
  five public examples and 50 headlines. See .claude/rules/tinvest.md and market-data.md.
  Migration 035 stores immutable daily excerpts for two public articles, keyed by ID and endpoint.
  CandidateArticles ranks the feed without private inputs. CandidateInsights validates ISS first
  and retries only missing evidence after one hour. ClaimVerifier compares main-session limits,
  market risk rates and Y0/Y1Dt REPO boundaries across both endpoints and selected publications.
  CandidateFacts exposes structured findings and reference IDs. Tentative issuer mentions stay
  in the rendered report. No model invocation, recommendations or automatic exclusions on these
  facts. CandidateInsights also reads the current week's FinancialObservations for exact
  TQBR matches to the six issuer reports. It displays the issuer's published prior year
  alongside the current reporting period, regardless of broker TTM availability. Reuse
  the scheduled monitor and /news changes. Never infer a common reporting period from
  retrieval dates.
- CandidateDecisions adds offline Watch, Defer and Excluded outcomes to the start of /ideas.
  ShareIdeas reuses the same CandidateFacts for reasons and details, and rechecks the
  current horizon. These results are transient. Only existing exchange exclusions
  carry cooldowns. No new migration, calls, recommendation records or manual watch edits.
  See docs/policy.md for the criteria. Cross-publisher checks of identical metrics,
  broader research, trade decisions, pro-forma validation for recommendations, thesis
  promotion and digest integration are pending.
- Private /ideas ai runs only on explicit request with IDEAS_OMNIROUTE_ENABLED=true,
  independently of digest activation. Reuse the configured model and one-attempt transport.
  CandidateDecisions.forAdvisor projects only eligible Watch cases. OmniRouteIdeas sends
  ordinal references and categorical signals using ideas_v1. IdeaTheses validates the
  full response, renders local templates and caches one batch keyed by Moscow day,
  identity and signals. Failed calls back off for an hour. Neither scheduler nor normal
  /ideas calls the model. No trade advice or persisted changes to watch entries.
- Stage 6.3 evidence checks: ClaimVerifier implements quote and numeric evidence checks, source tiers, publisher grouping, contested metrics and Moscow freshness. /news rates and its inline button compare CBR and Finmarket daily USD, EUR and CNY tables on demand. MOEX details compare the ISS excerpt with the same publisher's public article. See .claude/rules/market-data.md. Claims are transient and outside the digest and trading paths.
- `digest/analysis/EvidenceCollector.kt` handles fetched HTML with jsoup and structured publication metadata. MOEX article details use its separate plain-text path for ISS and website excerpts. The numeric comparison requires a recognized metric, matching subject, effective date and unit. Generic percentages stay outside comparison groups.
- The private movement-review button reuses exact same-day MOEX matches from the latest news report, following the local move ranking. It checks up to two distinct articles and their mirrors on demand, with no model or new feed requests. The rendered result lasts until the next report or restart. The button does not establish price causality.
- Private `/news events` checks saved price moves, bond offers, amortization and maturities. With the corporate calendar enabled it also checks nearby report dates and dividend revisions. MarketEvents checks IMOEX, RGBI, official USD/RUB and key rate changes. RatingEvents compares stored registry actions for held and watched issues. It does not collect watchlist ratings. Brent has no stored series. Topic weights prioritize held withdrawals and downgrades. The command skips public requests without triggers. Otherwise it searches one MOEX page and one CBR event feed locally. It checks up to two MOEX articles and links up to three CBR titles. HeadlinePlan prioritizes event matches in both feeds of /news and labels recent macro themes locally. EventQueryPlan reserves up to two distinct MOEX articles across both review buttons before either runs. Failed checks consume slots. Manual numbered reads are independent. The «По событиям» button uses only the offered titles from both feeds and the original snapshot, sharing MOEX article checks with the movement button. No model calls, broker refresh, alerts or claims of causality. See .claude/rules/market-data.md for the windows and evidence rules.
- For the first two displayed macro events, /news events and the lazy event button compare both stored levels with exact dated observations from SNDX or the CBR. Failures count toward this separate two-request limit. A missing feed does not prevent checks. The CBR key rate page has a rolling window. A packaged adapter probe on 2026-12-17 returned no pair for December 7-8 and verified December 14-15. Both indices and the Saturday-to-Tuesday USD pair also passed public probes. The report never writes corrections to storage.
- With the share calendar enabled, /news events displays the dividend record date separately from the detection date. For active X5, PHOR and LKOH ordinary cash dividends it compares saved RUB/share to a unique issuer row. Each eligible issuer gets one fixed page read per review, including failures. No issuer request on cancellation. See .claude/rules/market-data.md. On 2026-12-17 the packaged adapter returned four X5 rows and 47 PHOR rows. The latest PHOR record was historical. Use synthetic data for positive bot checks.
- With the share calendar enabled, /news events and the event button read fixed X5 and PHOR financial statement indexes on demand. A listing needs the same past or current date, reporting year and period end month as a stored event. Show its cumulative period independently of the scheduled quarter. No PDF fetch or figures. Public probes on 2026-12-17 found 14 X5 and 10 PHOR listings and verified the December LKOH dividend. See .claude/rules/market-data.md.
- FinancialMonitor and migration 028 store public weekly observations for all six supported issuers.
  The Telegram configuration schedules FinancialReviewJob on a dedicated worker at 10:15 Moscow
  daily to fill gaps in the current week. INVEST_FINANCIALS_CRON=- disables scheduling. /news changes
  and its button share the synchronized refresh and one-hour in-memory failure backoff. Event reviews
  use stored new-period or revision signals only. See .claude/rules/market-data.md for thresholds.
  Keep this public command independent of broker data.
- FundamentalsMonitor and migration 029 add separate weekly broker snapshots for held and watched
  TQBR listings. FinancialReviewJob runs both monitors independently on the same worker. The private
  /news fundamentals command and button fill missing samples with one hour of in-memory backoff.
  TinvestFundamentals filters BASE shares by exact UID, board, RUB and common/preferred subtype.
  Shares and batches of up to 100 asset UIDs share a 15 second deadline. See .claude/rules/tinvest.md.
  Compare rolling revenue, net income, EBITDA and FCF to the previous available observation only
  with the same listing, asset and currency. Require at least 20% of the absolute prior amount.
  Price-sensitive P/E is context only. A partial nonempty snapshot counts for the week. Both event
  reviews read saved changes only. FundamentalsMonitor.events now routes material TTM changes
  into the same ranked feed checks as the private digest. The separate issuer report summary
  remains independent. The share screen never writes to the TTM history.
  A packaged read-only probe on 2026-12-17 matched six fixed public examples with P/E and four
  complete sets of TTM amounts. No inference of reporting dates or market-wide coverage.
- The six private financials buttons on `/news` read public issuer data on demand after callback acknowledgement. The individual reports remain independent of the weekly cache. No broker, portfolio, calendar or model calls for these actions. Use the fixed HTTPS indexes and construct only canonical report URLs. Do not follow arbitrary page links. Unsupported or incomplete data yields a source link, never silent substitution of an older period. See .claude/rules/market-data.md.
- `/news financials PHOR` uses the latest completed interactive annual report from 2025 onward. Require the exact three-year table and validate the unadjusted annual multiple against debt and EBITDA. A matching annual event suggests the latest report separately. `/news financials MGNT` reads five consecutive completed years from the rolling table and validates annual revenue growth.
- `/news financials YDEX [YYYYQn]` uses the default or requested year index from 2025 onward. Offer published quarters only, rechecking membership on each action. Preserve explicit year/quarter callbacks. Check the reporting period, publication date in Moscow, summary scope, adjusted debt components and the issuer's four-quarter leverage. For Q4, check the multiple against annual adjusted EBITDA. Accept a 0.1 billion RUB debt difference only with the explicit annual rounding note and disclose it.
- `/news financials PLZL` uses three completed years from Polyus investor charts. `/news financials GMKN` and `/news financials HYDR` explicitly use the 2025 annual reports. Do not claim latest coverage for the latter two. Each new action fetches one fixed public HTML page. The packaged adapter matched all 31 public figures on 2026-12-17. Live checks of the three new Telegram buttons verified source links, selected values and the Polyus production decline, lower Nornickel leverage and RusHydro turnaround. See .claude/rules/market-data.md.
- IssuerFinancials compares like periods only. The latest comparable period groups risks, improvements and unchanged figures above the numbers. Keep opposing signals visible. See .claude/rules/market-data.md for the classification rules. No extra reads or model calls. Use net debt / EBITDA for leverage, distinguish margins from profit, and keep production separate from sales. Show changes in amounts as percentages for positive bases, margins in percentage points and leverage as a difference of multiples. Use prior amounts for zero or negative bases. A malformed prior group suppresses the comparison for that period only. No prior debt comparison for Yandex.
- /news macro reads key-rate and FX evidence without provider calls. Its private button
  shares the report's ResearchBudget with deferred event and move checks. See
  .claude/rules/market-data.md for accounting and the candidate feed scope.
- /news keyrate uses a single fixed public OmniRoute search to discover the CBR table and one structured extraction of the decision sentence from a separate fixed release page. Only on explicit owner request with the configured digest route enabled. See README and .claude/rules/secrets.md.
- DIGEST_RESEARCH_ENABLED enables public evidence for new private digests using the captured
  account snapshots. See .claude/rules/market-data.md. Market themes use the same two public
  feeds even on quiet days. Priority event checks run once before commentary.
  digest-watch-v4 marks exact primary matches on existing facts with rechecked=true.
  See secrets.md for omissions and model scope. No storage migration or extra model
  invocation. /news events remains on demand.
- Remaining spec work includes broader open-web extraction, remaining §8.3 triggers, additional query templates and shared profile limits, additional evidence beyond market observations, and further read-only dialogue intents. Keep diagnostic requests synthetic.

## Last verification and local environment

On 2026-12-18 the full run passed: 1154 JVM tests and 23 browser tests, zero skips.
An earlier full run rolled back 029 before 033. The disposable schema now gives migrations
the same timestamp to order by execution sequence. See .claude/rules/liquibase.md.
An older intermittent snapshot cutoff failure remains unexplained. Integration and packaged startup tests use disposable PostgreSQL. With Colima running on this Mac, dependencies cached and browser dependencies installed:

```sh
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
git diff --check && ./gradlew --offline :app:bootJar --console=plain && \
  RUN_BOOT_JAR_SMOKE=true ./gradlew --offline build test --rerun --console=plain && \
  npm --offline --prefix ratings-browser test
```

Run sequentially. Never rebuild module jars concurrently with `:app:test`. The final packaged libraries matched the verified module jars. On 2026-12-18 the local `app` image was rebuilt and the app container restarted; PostgreSQL and `ratings-browser` stayed running. Health returned `UP`. JAR SHA-256 is `a3448ac1ac356a297e2c377e8285e31b080c3efafdf679832959a0327467ebfc`. Recheck before relying on this snapshot.

On 2026-12-18 market history synchronization now rejects a response containing duplicate
rows for one instrument, board and date instead of persisting an arbitrary row. G-curve
synchronization applies the same fail-closed rule to duplicate tenors for one date. The
regression tests cover both paths. The complete verification passed with 1156 JVM tests and
23 browser tests, with zero skips. The local app image was rebuilt and restarted after the
change. `/actuator/health` returned `UP`; PostgreSQL and ratings-browser remained healthy.
The packaged app JAR SHA-256 is `a14205b33b9362893422be1d952295b5014a0c52d26e9d081b513e6ad1305356`.
After the restart, the owner chat `/market` smoke check returned the market report,
including the OFZ G-curve section. No broker write, push or remote deployment was performed.

On 2026-12-18 CBR response validation was added for official FX and key-rate persistence.
The full run passed with 1158 JVM tests and 23 browser tests, with zero skips. The local
app image was rebuilt and restarted; `/actuator/health` returned `UP`. The packaged app
JAR SHA-256 is `a176175a37069aabd86a135a61bde92be6350c5fbdfbf63c4bf7c09fe26322d4`.
A new AyuGram command was not sent because AX inspection timed out after restart. No broker
write, push or remote deployment was performed.

On 2026-12-18 the source-only bond replay hardening passed the full build and test
run. A repayment without an explicit quantity now stays incomplete instead of being
treated as full closure. The packaged source build hash was `d8784208d328cfd42ad3d8bbf96007a7ef393c926ba19e4f3795e503b55c711c`.
The running Docker app was not rebuilt or restarted for this change.

On 2026-12-18 the market history repair now retries sessions before the first stored
instrument bar, covering incomplete initial responses and missing opening marks while
keeping the existing three-request budget. Full verification passed with 1149 JVM
tests and 23 browser tests. The new packaged source build hash is
`171474e4b88ec23957f7d3dffb7b8ee3dc87296f893c8482ad77f756edcb054f`. The running
Docker app was not rebuilt or restarted for this change.

On 2026-12-18 current portfolio catalogue resolution now ignores a broker response
whose UID differs from the requested UID, matching historical catalogue repair and
preventing an unrelated instrument from being persisted. The regression test first
failed against the old resolver, then passed after the fix. Full verification passed
with 1150 JVM tests and 23 browser tests. The packaged app JAR hash is
`713b5838077f294458b6d6193d66633222f264e5a4084eb0b86f4808f4666e1e`. The running
Docker app was rebuilt and restarted locally. `/actuator/health` returned `UP`; the
PostgreSQL and ratings-browser containers remained healthy.

On 2026-12-17 the ideas_v1 adapter passed loopback tests including strict output
and rejected actions. The packaged synthetic five-case probe passed with the
owner-selected route, including `reasoning_effort=high`; no provider fallback,
live candidate data or remote deployment was used. The local owner chat had
`IDEAS_OMNIROUTE_ENABLED=true`: `/ideas ai` first returned the pending draft and,
after the bounded wait, returned validated WATCH/DEFER theses with local evidence
and no trade actions. `/ideas` remained offline and returned all five local outcomes.

On 2026-12-17 the owner chat returned all five candidate outcomes with reasons,
news and the manual list for a single /ideas command after intermittent polling TLS
failures. Bond, fund, conflict and exclusion cases used synthetic data.

On 2026-12-17 a packaged probe read all six issuer reports and rendered 24 prior-year
comparisons with source links using synthetic candidate UIDs and public TQBR identities.
The candidate report uses no additional requests or database migrations.
After intermittent Telegram TLS errors and a failed reply, the owner chat /ideas
returned an issuer match with a reporting period and prior-year comparisons.
No network settings changed.

On 2026-12-17 migration 035 applied locally. The owner chat /ideas screen started
research at the weekly cap. Two ISS and two website excerpts were stored. The subsequent
/ideas returned three headline-only matches without retry warnings. The packaged public
probe matched market risk rates on 107250 and 107248 using synthetic instrument identities.
Conflict handling and positive candidate rendering used fixtures. No scheduled tick observed.

On 2026-12-17 migration 034 applied locally. After intermittent Telegram TLS failures,
the private /ideas screen started research with no free slots. The subsequent /ideas
included five financial rows and the MOEX news section with no missing feed warnings.
No live scheduled tick observed. Matches and negative cases tested with synthetic data.

On 2026-12-17 the packaged adapter read 499 public TQBR rows and 2613 bond rows after filters.
SBER, GOLD and SU26212RMFS9 matched the previous session. No broker or personal inputs.
Migration 033 applied locally. Telegram polling recovered from intermittent TLS failures.
The owner chat confirmed /ideas screen started verification at the weekly cap. An early
/ideas returned pending rows. A later /ideas showed five quotes, lots and listing levels,
no missing rows and the same cap. No live scheduled tick or live exclusion observed.

On 2026-12-17 after migration 032 both /ideas screen and /ideas showed funds, shares,
bonds, the weekly cap, draft label and manual list in Telegram. No weekly slots reset.
The final packaged probe used the 2026-12-16 close with synthetic eligibility. Of 41
TQBR funds, 15 reached description checks and five passed the probe limit. Only one
of those five had a positive fixed commission. No live scheduled run observed.

On 2026-12-17 after migration 031 both /ideas screen and /ideas returned the new bond
section, disabled ratings notice, weekly cap, draft label, shares and manual list in Telegram.
The prior share screen had filled the cap. No live bond selection was forced. Polling recovered
after transient Telegram HTTPS failures without a settings change.

Earlier on 2026-12-17 /ideas screen started a background review in the updated local Telegram bot.
The next /ideas returned a draft label, candidate score, sector median, average turnover and
the manual list. Scheduling was configured but the scheduled run was not observed.

On 2026-12-17 the updated local Telegram bot returned the initial weekly TTM snapshot with
coverage and P/E via /news fundamentals and the new button on /news. /news events produced
no spurious broker changes. The default cron was configured. No live scheduled run was observed.
Week rollover and positive signals used synthetic data.

On 2026-12-17 the packaged weekly monitor obtained all six public reports. The updated Docker app
returned all six baseline observations and issuer links through /news changes and again via the
new button on /news. /news events did not promote baseline observations to events. The default cron
was configured. Weekly rollover, revisions, source failures and new reports used synthetic data.

The packaged CBR adapter read 100 titles on 2026-12-17. Simulated macro triggers on publication dates produced one matching title and link. In the updated local Telegram bot /news showed both feeds and three CBR links. Both /news events and the event button reported no qualifying events, incomplete coverage and a disabled share calendar. Positive mixed-feed and failure cases were tested with synthetic data.

The packaged renderer passed live public checks for all six reports on 2026-12-17. All six /news financials commands returned the expected sections and issuer links in Telegram after the local update. Checked rising debt alongside lower leverage for GMKN, unchanged leverage for PHOR, separate YDEX quarter and cumulative results, production and unit costs for PLZL, negative net margin for MGNT and the HYDR turnaround. Shrinking losses, break-even and missing comparisons used synthetic fixtures.

Public adapter checks on 2026-12-17 matched 126 values across separate runs. PHOR 2023–2025 (15), MGNT 2021–2025 (25), Yandex 2025 Q1–Q4 and 2026 Q1–Q3 including comparisons (86). Intermittent network timeouts and non-success responses occurred on repeat attempts. Date rollover and malformed sources used synthetic fixtures. Live Telegram checks passed for all three new /news buttons, default Yandex Q3 2026, explicit Q4 2025 and switching to Q3 2025. The first Q4 check exposed a missing rounding disclosure in the renderer. After adding a regression test and fixing the renderer, the final Docker build returned the Q4 total, multiple, rounding note and source link in Telegram.

On 2026-12-17 the running app used only docker-compose.yml before and after the update. Telegram enabled. Corporate events, ratings, automatic digest and OmniRoute used their disabled defaults. The separate ratings-browser container stayed running. Corporate features were tested with disposable fixtures. After a Telegram connectivity outage, an unauthenticated HTTPS request to api.telegram.org returned 302 inside the app. Telegram Web and polling had intermittent connection failures. Live checks subsequently passed for `/news events`, «Какие новости?» with both feeds, and «По событиям». Both event paths reported no qualifying events, incomplete coverage and a disabled share calendar. After the financial statement update both Telegram paths passed again with the same limitations. After the annual metrics update, live Telegram checks of `/news financials PHOR` and the PHOR button on a new `/news` reply returned all 15 values and the issuer link. Live YDEX checks matched 21 values and all three source links via the default command, Q2 and Q1 buttons, then Q3 from a fresh /news keyboard. Positive comparisons and conflicts used synthetic events. Positive macro and rating matches, article budgets and historical rating reads were verified with synthetic data.

Earlier checks used different feature settings. Preserve actual runtime overrides and the read-only config mount. Do not dump Compose config, container environment or raw logs. The local research update adds migration 027. Live Telegram checks passed for /news with three CBR links, MOEX article links and source-checked dates for a restriction and an index launch, /ideas and a position question. The latest /news reply showed price scan coverage and status, both feeds and article buttons. Same-day promotion was verified with synthetic data. Verified the reference-price limit in Telegram for MOEX 107105 and the two dates locally against ISS 107098. Live Telegram checks confirmed three matching exchange rates and the ISS/public MOEX excerpt match. Conflicts were tested with synthetic data. Live /news keyrate verified the model extraction and the direct CBR table fallback. Synthetic Telegram checks now show explicit rate conflicts, while out-of-range extracted rates stay unconfirmed. Search discovery in the running bot missed the table. Watch changes were tested only on synthetic data. No remote deployment is part of this handoff.

## 2026-12-22 post-deploy verification

Commits `e1b66fb` and `ecc1253` were pushed separately to `main`. CI run
`51012964294` passed JVM verification, release-contract verification and container
publication. The published image was `ghcr.io/enzolu1337/t-invest-bot:sha-ecc1253`
with digest `sha256:9f4ad302715891625bf22d3362250ac7c9568993db1e2e879a177f6a9bd7ee93`.
The VM was updated from the immutable image. Readiness returned `UP` and the public
Mini App shell returned HTTP 200.

The deploy exposed an operational permission issue in the ignored read-only config
mount. `/opt/invest/config/instrument-actions.yaml` was `0600 root:root` while the
application runs as uid 10001. The deploy fixed the mode to `0644`, after which the
startup market sync stored 31 bars with zero warnings. A live owner-chat
`/portfolio full` then reported four applied transformations and no missing
transformation data. The remaining historical reconciliation warning concerns
`TRUR@` and one unnamed instrument and requires separate source-history work.

The Mini App fixes are covered by focused tests. Assistant purchase questions no
longer match the generic price intent, calendar coverage labels no longer expose
raw `CorporateKey` values, mobile navigation keeps one horizontal bottom bar, and
long warning/calendar values wrap inside cards. Calendar support remains limited to
ordinary and preferred TQBR shares in RUB. The unsupported-instrument warning now
states that scope explicitly. The deployed AyuGram shell should be reopened after
cache invalidation before judging the new CSS visually.

## 2026-12-22 runtime configuration and VM cleanup

Commit `527d106` moves runtime values out of tracked Compose files. The ignored
operator `.env` now owns database URL and timezone, immutable image reference,
VM port and public URL, collection schedules, ratings and model switches, and
`JAVA_TOOL_OPTIONS`. `docker-compose.deploy.yml` is tracked and contains only
variable references plus the fixed VM network attachment. The release stack is
`docker-compose.release.yml` with the optional `docker-compose.ratings.yml` and
VM overlay. The local base Compose remains for development.

CI run `51018041331` passed all jobs and published
`ghcr.io/enzolu1337/t-invest-bot:sha-527d106` with digest
`sha256:b0c10de32f77e6b4177b4fc58b27471b30a14359cc45908f320ca459064ad2da`.
The VM was switched to the release stack and this digest. PostgreSQL kept the
`invest_pgdata` volume, app readiness returned `UP`, the Mini App shell returned
HTTP 200 and unauthenticated web API access returned HTTP 401. The app config
mount remains readable at mode `0644`.

The source checkout was removed from `/opt/invest` after owner confirmation.
Only `.env`, the three Compose files plus the local base file, `config/` and
`ratings-browser/` remain. The removed project tree was archived before cleanup
at `/root/invest-backups/invest-project-precleanup-20261222T091010Z.tar.gz` with
SHA-256 `e61982b1b54635a41fa36fa51e5951c97d01ce25117433f6c90abfea3386e7f4`.
The ratings-browser directory was restored from that archive after it was
mistakenly included in the initial deletion list.

## 2026-12-23 HTTP diagnostics rollout

Commit `5b744d3` was pushed to `main`. CI run `51383846462` passed JVM verification,
release-contract verification and container publication. The published image was
`ghcr.io/enzolu1337/t-invest-bot:sha-5b744d3` with digest
`sha256:d9f48144922dc6785738fa3bc08e9ae2ae79ffb8ec67ce18ab01fae152fba369`.

The VM was updated to this immutable digest using the release stack. Before the
rollout, PostgreSQL backup `/root/invest-backups/invest-20261223T164256Z.dump`
was created successfully, with 382977 bytes and 205 pg_restore list entries.
The operator `.env` was backed up separately before changing only `INVEST_IMAGE`.
The app container is running and healthy on the new digest. Public health,
readiness and Mini App shell smoke passed.

OmniRoute non-success responses now retain only a safe HTTP status diagnostic.
Owner-only `/digest debug` can therefore show `HTTP status 429`, `HTTP status 5xx`
or the specific non-success status without exposing provider response bodies.
The ordinary digest fallback points the owner to `/digest debug`.

## 2026-12-23 digest schema hotfix rollout

Commit `3031329` fixes the `digest_decisions_v8` JSON Schema by adding the root
`review` property to `required`. This is required by the provider strict-schema
validator because every declared property must be required. The focused LLM test
failed before the schema change and passed after it. The offline full build then
passed with 52 actionable tasks.

CI run `51389613362` passed JVM verification, release-contract verification and
container publication. The VM was updated to
`ghcr.io/enzolu1337/t-invest-bot@sha256:7a064f7095b086aa5d3516f09281981af1e8053f2d9681f3528bccb3ebaeed97`.
Before rollout PostgreSQL backup
`/root/invest-backups/invest-20261223T170923Z.dump` was created and verified,
with 395025 bytes and 205 pg_restore list entries. The operator `.env` was backed
up before changing only `INVEST_IMAGE`. The app is healthy and public release
smoke passed.

## 2026-12-23 digest UX and recommendation status rollout

Commit `81a0537` clarifies model metric names in Telegram text. The renderer maps
`VALUE_CHANGE`, `NET_EXTERNAL_FLOW` and `FLOW_ADJUSTED_CHANGE` to Russian
explanations, while the prompt forbids exposing those internal names. When no
validated recommendation or review exists, the digest now renders an explicit
`Рекомендации` section and points to `/review news candidates` instead of silently
omitting the section.

CI run `51403306808` passed JVM verification, release-contract verification and
container publication. The VM was updated to
`ghcr.io/enzolu1337/t-invest-bot@sha256:1f8eedd64a61171a8914beac576f0d3aa1b0ace3acea52fffa26949bdece5df8`.
Before rollout PostgreSQL backup
`/root/invest-backups/invest-20261223T181543Z.dump` was created and verified,
with 420702 bytes and 205 pg_restore list entries. The operator `.env` was backed
up before changing only `INVEST_IMAGE`. The app is healthy and public release
smoke passed.
