# Corporate Calendar and Dividend Context Implementation Plan

> Historical implementation record. The original checklist is preserved for traceability and is not an active task list. Use `2026-12-21-current-roadmap.md` and `HANDOFF.md` for current status.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the owner a stored-only timeline and separate quoted dividends, conditional share returns, estimated account amounts and booked income.

**Architecture:** An opt-in single worker polls two instrument RPCs into append-only, versioned PostgreSQL checks. Pure calculations join these observations with existing stored snapshots, bars and operations, never mutating portfolio metrics. Commands and the digest share the view; only the local archive sees corporate evidence.

**Tech Stack:** Kotlin 2.3.21, contract 1.51, grpc-java, Spring Boot 4.1.2, JdbcClient, Liquibase, PostgreSQL 17, kotlinx.serialization, JUnit Jupiter, Kotest and Testcontainers. No new runtime dependencies.

**Spec:** `docs/superpowers/specs/2026-12-13-plan-6-corporate-calendar-design.md` (binding, especially §§2–5).

## Global Constraints

- Work locally on `feat/corporate-calendar`, not `main`. Keep `.superpowers/` and unrelated files untouched. Local checkpoints below are diff checks, not authorization to commit, merge, publish, deploy or access live services or owner data.
- `CORPORATE_EVENTS_ENABLED=false` by default. Read-only UID requests, active real non-DFA accounts, TQBR RUB long shares. No News, research, trading, policy, `/check`, `/portfolio`, `DailyCollectionJob` or model changes.
- One `asOf` per read. Preserve UTC provider labels, Moscow ledger dates, protobuf absence and original source timestamps. Normalize database instants to microseconds. No binary floating point. Escape Russian HTML per line; maximum 4096 UTF-16 units per part.
- 19:09 Moscow daily plus readiness; one worker, 60 starts, one per second, 5 s per RPC, 180 s total. Never keep a transaction open for an RPC. Existing digest scheduler, admission, delivery and `digest-watch-v2` remain independent.
- Each task below: use synthetic inputs, write the failing assertion first, run it and verify the reason, then implement and rerun. For new classes, introduce only the minimal typed seam needed to observe the behavioral failure after writing the test. Do not count a compiler error as a red test. Run `git diff --check` and inspect `git status --short` at each checkpoint. No `git add -A`.

---

## File map and verification setup

Paths below expand `M:package/File.kt` to `M/src/main/kotlin/ru/enzolu/invest/package/File.kt`, `M:test:package/File.kt` to `M/src/test/kotlin/ru/enzolu/invest/package/File.kt`. Non-Kotlin paths are literal. Use the existing `domain.money`, `domain.market`, `domain.portfolio`, `domain.operation`, `domain.instrument` and `domain.time` types; no library or application dependencies in `domain` or `analytics`.

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./gradlew --offline build
```

Before running integration tests verify that the Docker socket works. Use only disposable containers. No production Compose commands. If unavailable, run module tests without containers and report the verification gap.

### Task 1: Typed observations and calendar windows (§2)

**Files:** Create `domain:domain/market/CorporateEvents.kt`, `domain:domain/port/CorporateEvents.kt`, `domain:test:domain/market/CorporateEventsTest.kt`.

**Interfaces:** Inputs `InstrumentUid`, `Money`, `Instant`, `LocalDate`, `Duration`. Outputs below are shared by Tasks 2–7. `rows == null` means failure; an empty non-null list means a successful empty window. Use separate type-safe source methods, one common persistence envelope.

- [ ] **1. Red:** set `day = LocalDate.parse("2026-08-10")`, `uid = InstrumentUid("share-a")`. Run `./gradlew --offline :domain:test --tests '*CorporateEventsTest'` against the minimal window seam; require the intended off-by-one failure.

```kotlin
val d = EventWindow.of(day, CorporateKind.DIVIDEND)
d.from shouldBe day.minusDays(90)
d.through shouldBe day.plusDays(90)
(d.from in d) shouldBe true
(d.through.plusDays(1) in d) shouldBe false
EventWindow.of(day, CorporateKind.REPORT).from shouldBe day.minusDays(14)
EventWindow.of(day, CorporateKind.DIVIDEND, day.minusDays(500)).from shouldBe day.minusDays(365)
```

- [ ] **2. Green:** implement the following declarations. Store the key timestamp only once. Preserve exact type strings; `createdAt` is metadata. Reject inverted windows, crossed kinds, failure plus rows, and negative elapsed time. Copy caller-owned collections at publication.

```kotlin
enum class CorporateKind { DIVIDEND, REPORT }
data class CorporateKey(val uid: InstrumentUid, val kind: CorporateKind)
data class EventWindow(val from: LocalDate, val through: LocalDate) {
    init { require(from <= through) }
    operator fun contains(date: LocalDate) = date in from..through
    companion object {
        fun of(day: LocalDate, kind: CorporateKind, pending: LocalDate? = null): EventWindow {
            val start = if (kind == CorporateKind.REPORT) day.minusDays(14)
                else minOf(day.minusDays(90), pending ?: day).coerceAtLeast(day.minusDays(365))
            return EventWindow(start, day.plusDays(90))
        }
    }
}
sealed interface CorporateRow {
    val at: Instant
    val createdAt: Instant?
    val day: LocalDate get() = at.atZone(ZoneOffset.UTC).toLocalDate()
}
data class DividendRow(override val at: Instant, val amount: Money?, val lastBuy: Instant? = null,
    val payment: Instant? = null, val declared: Instant? = null, val type: String = "",
    val close: Money? = null, override val createdAt: Instant? = null) : CorporateRow
data class ReportRow(override val at: Instant, val year: Int, val number: Int, val period: String,
    override val createdAt: Instant? = null) : CorporateRow
enum class CorporateFailure { INVALID, UNAVAILABLE, AUTH, QUOTA }
data class CorporateCheck(val key: CorporateKey, val window: EventWindow, val attemptedAt: Instant,
    val completedAt: Instant, val rows: List<CorporateRow>?, val failure: CorporateFailure? = null,
    val id: Long = 0) {
    init {
        require((rows == null) == (failure != null) && completedAt >= attemptedAt)
        require(rows.orEmpty().all { (it is DividendRow) == (key.kind == CorporateKind.DIVIDEND) && it.day in window })
    }
}
```

```kotlin
class CorporateSourceException(val failure: CorporateFailure) : RuntimeException(failure.name)
interface CorporateEventsSource {
    fun dividends(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<DividendRow>
    fun reports(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<ReportRow>
}
interface CorporateEventsRepository {
    fun append(check: CorporateCheck)
    fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>>
    fun pending(asOf: Instant): Map<InstrumentUid, LocalDate>
}
```

- [ ] **3. Verify** `./gradlew --offline :domain:test`. Add negative tests with `shouldThrow<IllegalArgumentException>` for `EventWindow(day, day.minusDays(1))`, a dividend check containing `ReportRow`, and `rows = emptyList()` plus `failure = CorporateFailure.INVALID`. Checkpoint: domain and ports only.

### Task 2: Two read-only gRPC calls (§2, §6)

**Files:** Create `broker-tinvest:broker/tinvest/TinvestCorporateEvents.kt`, `broker-tinvest:test:broker/tinvest/TinvestCorporateEventsTest.kt`. Consume Task 1, `ProtoMapping.kt` and `Channel`. Produce `TinvestCorporateEvents(channel: Channel) : CorporateEventsSource`.

- [ ] **1. Red:** use `InProcessServerBuilder.generateName()`, `forName(name).directExecutor().addService(service).build().start()` and `InProcessChannelBuilder.forName(name).directExecutor().build()` with cleanup in `finally`. In `InstrumentsServiceGrpc.InstrumentsServiceImplBase` capture `GetDividendsRequest`, return `GetDividendsResponse.newBuilder().addDividends(Dividend.newBuilder().setRecordDate(at.toTimestamp())).build()` where `at = Instant.parse("2026-08-10T00:00:00Z")`. With `day = at.moscowDate()`, `window = EventWindow(day, day)`:

```kotlin
val row = TinvestCorporateEvents(channel).dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(2)).single()
request.instrumentId shouldBe "share-a"
request.from.toInstant() shouldBe at.minusSeconds(86400)
request.to.toInstant() shouldBe at.plusSeconds(86400)
row.lastBuy shouldBe null
row.amount shouldBe null
row.day shouldBe day
```

Run `./gradlew --offline :broker-tinvest:test --tests '*TinvestCorporateEventsTest'`. Confirm a missing row or wrong guard date, not a network failure.

- [ ] **2. Green:** use `InstrumentsServiceGrpc.newBlockingStub(channel).withDeadlineAfter(timeout.toNanos(), TimeUnit.NANOSECONDS)`. Validate positive timeout, timestamp seconds in `-62135596800L..253402300799L`, nanos in `0..999999999`, and money currency/nanos before using the existing converters. No application retry or cause text. Use the same bounds for both methods:

```kotlin
val from = window.from.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toTimestamp()
val to = window.through.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toTimestamp()
val request = GetDividendsRequest.newBuilder().setInstrumentId(uid.value).setFrom(from).setTo(to).build()
val result = stub.getDividends(request).dividendsList.map { x ->
    require(x.hasRecordDate())
    DividendRow(x.recordDate.toInstant(), if (x.hasDividendNet()) x.dividendNet.toMoney() else null,
        if (x.hasLastBuyDate()) x.lastBuyDate.toInstant() else null,
        if (x.hasPaymentDate()) x.paymentDate.toInstant() else null,
        if (x.hasDeclaredDate()) x.declaredDate.toInstant() else null, x.dividendType,
        if (x.hasClosePrice()) x.closePrice.toMoney() else null,
        if (x.hasCreatedAt()) x.createdAt.toInstant() else null)
}.filter { it.day in window }.distinct()
```

For `stub.getAssetReports(GetAssetReportsRequest.newBuilder().setInstrumentId(uid.value).setFrom(from).setTo(to).build()).eventsList` require `x.instrumentId == uid.value && x.hasReportDate()` and map `ReportRow(x.reportDate.toInstant(), x.periodYear, x.periodNum, x.periodType.name, if (x.hasCreatedAt()) x.createdAt.toInstant() else null)`. Filter by day, not period. Fail an entire kind on invalid data. Map `UNAUTHENTICATED`/`PERMISSION_DENIED` to `AUTH`, `RESOURCE_EXHAUSTED` to `QUOTA`, other transport errors to `UNAVAILABLE`, malformed mapping to `INVALID`. Retain neither raw descriptions nor causes.

- [ ] **3. Verify** empty and conflicting IDs, invalid time, duplicate rows, distinct dates for one period, missing optional fields, `Cancelled`, server errors and one call only. Assert `exception.cause shouldBe null`. Run `./gradlew --offline :broker-tinvest:test`. Checkpoint: no changes to `BrokerPort` or the live client configuration.

### Task 3: Atomic version history (§2)

**Files:** Create `storage/src/main/resources/db/changelog/changes/023-corporate-batch.sql`, `storage/src/main/resources/db/changelog/changes/024-corporate-check.sql`, `storage:storage/json/CorporateRowsJson.kt`, `storage:storage/market/JdbcCorporateEventsRepository.kt`, `storage:test:storage/CorporateEventsRepositoryTest.kt`. Append both include paths to `storage/src/main/resources/db/changelog/db.changelog-master.yaml` after 022. Consume `CorporateCheck`, produce Task 1 repository; ordered histories oldest first.

- [ ] **1. Red:** use `@SpringBootTest`, `@Import(PostgresTestcontainer::class)` and transactional rows. With `t = Instant.parse("2026-08-10T12:00:00Z")`, `key = CorporateKey(InstrumentUid("a"), CorporateKind.DIVIDEND)`, `window = EventWindow.of(t.moscowDate(),key.kind)`:

```kotlin
val row = DividendRow(t, Money.of("11.09", CurrencyCode.RUB), payment = t.plusSeconds(86400))
val first = CorporateCheck(key, window, t, t, listOf(row))
repo.append(first)
repo.append(first.copy(attemptedAt=t.plusSeconds(1), completedAt=t.plusSeconds(1)))
repo.append(first.copy(attemptedAt=t.plusSeconds(2), completedAt=t.plusSeconds(2), rows=null, failure=CorporateFailure.INVALID))
repo.history(setOf(key), t).getValue(key).single().rows shouldBe listOf(row)
repo.history(setOf(key), t.plusSeconds(2)).getValue(key).map { it.rows } shouldBe listOf(listOf(row), listOf(row), null)
repo.pending(t.plusSeconds(2))[key.uid] shouldBe row.day
```

Run `./gradlew --offline :storage:test --tests '*CorporateEventsRepositoryTest'`. Use a concrete bean with empty reads for the first behavioral failure.

- [ ] **2. Green:** use separate Liquibase formatted SQL headers and matching rollback for each table. No FK from historical evidence to a mutable catalog entry. Serialize exact decimal amounts as canonical strings with currency and UTC instants, optional timestamps as null. Canonicalize and deduplicate rows before sorting their encoded strings. Store JSONB arrays, not generated Java types. Test two identical successful responses share a batch.

```sql
--liquibase formatted sql
--changeset invest:023-corporate-batch
create table corporate_batch (
  id bigint generated always as identity primary key,
  rows_json jsonb not null check (jsonb_typeof(rows_json) = 'array')
);
--rollback drop table corporate_batch;
```

```sql
--liquibase formatted sql
--changeset invest:024-corporate-check
create table corporate_check (
  id bigint generated always as identity primary key,
  uid text not null, kind text not null check (kind in ('DIVIDEND','REPORT')),
  attempted_at timestamptz not null, completed_at timestamptz not null,
  from_date date not null, through_date date not null,
  batch_id bigint references corporate_batch(id),
  failure text check (failure in ('INVALID','UNAVAILABLE','AUTH','QUOTA')),
  check ((batch_id is null) <> (failure is null)),
  check (completed_at >= attempted_at and through_date >= from_date),
  unique(uid, kind, attempted_at)
);
create index corporate_check_as_of on corporate_check(uid,kind,completed_at desc,id desc);
--rollback drop table corporate_check;
```

`@Transactional append` serializes writers per key via `select pg_advisory_xact_lock(hashtextextended(:key, 6))`, checks duplicate attempted timestamp before batch insertion, compares last successful batch with `rows_json = cast(:rows as jsonb)`, reuses ID or inserts returning ID, then inserts the check. Idempotent identical replay; reject conflicting replay. Bind nullable failure and batch explicitly (`Types.VARCHAR`, `Types.BIGINT`). Use `OffsetDateTime` UTC truncated to micros for database times. For `history`, left join batches, filter `completed_at <= :asOf and uid in (:uids)`, restrict exact keys and order `completed_at, id`. Return empty on empty set. For `pending` read newest successful dividend check per UID as of the cutoff using `distinct on (uid)`, take minimum record date of non-cancelled rows with payment date on or after `asOf.moscowDate().minusDays(30)` and record within 365 days. Do not treat a failed check as a retraction.

- [ ] **3. Verify:** assert empty batch vs failed check, earlier version after changed amount, tie order, invisibility of future completion, stable nanosecond source dates, duplicate concurrent appends via separate committed connections, and rollback of a failed append. In a separate disposable schema use Liquibase rollback of the last two changesets and reapply, not the owner's database. Run `./gradlew --offline :storage:test`. Checkpoint: master still includes 022 unchanged.

### Task 4: Coverage and revisions (§2)

**Files:** Create `analytics:analytics/corporate/EventHistory.kt` and `analytics:test:analytics/corporate/EventHistoryTest.kt`. Consume Task 1. Produce `EventHistory.of(checks: List<CorporateCheck>, asOf: Instant): EventHistory` for a single key, with `latest: CorporateCheck?`, `success: CorporateCheck?`, `active: List<CorporateRow>`, `changes: List<Revision>`, `ambiguous: Set<LocalDate>`, `fresh(day: LocalDate): Boolean`. Define `Revision(day: LocalDate, detected: Instant, kind: RevisionKind, previous: CorporateRow?, current: CorporateRow?)`, `RevisionKind { NEW, CHANGED, CANCELLED, MISSING, CONFLICT }`.

- [ ] **1. Red:** construct `first` as in Task 3 locally with a synthetic row. Run `./gradlew --offline :analytics:test --tests '*EventHistoryTest'`.

```kotlin
val empty = first.copy(attemptedAt=t.plusSeconds(1), completedAt=t.plusSeconds(1), rows=emptyList())
EventHistory.of(listOf(first), t).changes shouldBe emptyList<Revision>()
val history = EventHistory.of(listOf(first, empty), empty.completedAt)
history.active shouldBe emptyList<CorporateRow>()
history.changes.single().kind shouldBe RevisionKind.MISSING
```

- [ ] **2. Green:** sort by completed time then ID, remove future checks, fold consecutive successes only. For comparison ignore `createdAt`; group by record day for dividends and `(day, year, number, period)` for reports. Never merge distinct report dates. Compare only overlapping keys. No baseline alerts. Use explicit cancellation only for a single unambiguous cancelled row. For simultaneous removed and added dividend dates mark both alternatives unresolved, retaining the original terms until an unambiguous return or explicit cancellation. Never promote a missing observation. Keep a historical success for display when the last check failed.

```kotlin
fun fresh(day: LocalDate): Boolean = latest?.let {
    it.failure == null && day in it.window && it.completedAt <= asOf &&
        it.completedAt > asOf.minus(Duration.ofHours(36))
} == true
```

Keep reference rows for display, but do not include conflicts or cancellations in eligible rows. Detect UTC/Moscow date disagreement on each relevant calendar timestamp, excluding creation time; add a diagnostic and suppress dependent computations. A valid empty window has no active rows but can be fresh.

- [ ] **3. Verify** same-day corrections, shifted date followed by unchanged fetch, restoration, cancellation, conflicting amount, metadata-only update, moving lower bound, future and failed checks, stale exactly at 36 h. Run `./gradlew --offline :analytics:test --tests '*EventHistoryTest'`. Checkpoint: no mutable market store in analytics.

### Task 5: Share comparisons, ownership and cash (§3)

**Files:** Create `analytics:analytics/corporate/DividendMath.kt`, `analytics:analytics/corporate/DividendIncome.kt`, `analytics:test:analytics/corporate/DividendMathTest.kt`, `analytics:test:analytics/corporate/DividendIncomeTest.kt`. Consume Tasks 1 and 4 and `PortfolioConsistency.check`, `OperationLedger.summarize`. Produce `DividendMath.adjusted(instrument: Instrument, history: EventHistory, start: DailyBar, end: DailyBar): Ratio?`, `DividendMath.estimate(row: DividendRow, ledger: Ownership, asOf: Instant): Estimate` and `DividendIncome.reconcile(rows: List<DividendRow>, estimates: Map<DividendRow, Estimate>, ledger: Ownership): Map<DividendRow, Match>`. One ledger per account and UID; include all account operations for detecting unresolved movements.

- [ ] **1. Red:** test the scalar measure against a minimal return-only calculation, and the public gate with synthetic TQBR share and bars. Run `./gradlew --offline :analytics:test --tests '*DividendMathTest'`.

```kotlin
DividendMath.comparison(BigDecimal("100"), BigDecimal("89"), BigDecimal("10")) shouldBe Ratio.ofPercent("-1")
```

- [ ] **2. Green:** define the common input/results and implement the gated calculation:

```kotlin
data class Ownership(val uid: InstrumentUid, val latest: PortfolioSnapshot, val prior: List<PortfolioSnapshot>,
    val known: Map<InstrumentUid, Instrument>, val operations: List<Operation>)
enum class EstimateBasis { RETAIN, HISTORICAL, MISSING_SNAPSHOT, MOVEMENT, INCOMPLETE, TERMS }
data class Estimate(val basis: EstimateBasis, val amount: Money? = null, val pieces: BigDecimal? = null,
    val observedAt: Instant? = null)
enum class Match { LIKELY, UNRESOLVED, NO_LINK }
internal fun comparison(start: BigDecimal, end: BigDecimal, dividend: BigDecimal) =
    Ratio((end + dividend - start).divide(start, BigMath.MC))
```

Only accept `SHARE`, `TQBR`, RUB, exact series, `QuoteUnit.CURRENCY`, matching UID and exactly one candidate with `lastBuy` on `start.date`. Both prices positive, `end.date == start.date.plusDays(1)`, `row.day >= end.date`, row fresh and unambiguous, type blank or `Regular Cash`, uncrossed calendar fields, amount positive RUB, optional close equal to the RUB start close. No split adjustment or price inference from the provider. Call only for `sessionPair(expected)` in Task 8. Reject observed conflicting terms and known split markers.

- [ ] **3. Red then green for ownership:** use a synthetic 5-piece historical `Position`, `Money.of("10", CurrencyCode.RUB)` per share, last buy Monday, historical snapshot 19:00 MSK that day, latest empty Tuesday after a sale. Initial assertion `DividendMath.estimate(row, ledger, asOf).amount shouldBe Money.of("50", CurrencyCode.RUB)`. Replace sale by a same-day buy and assert `amount shouldBe null`. Before or on last buy use only a reliable same-day current snapshot and basis `RETAIN`; after last buy require exact dated snapshot plus a later synced snapshot, both observed, not future, coherent Moscow timestamps and no known consistency problems. Historical snapshot at least 19:00, both synced, no executed potentially position-changing operation for UID or unresolved movement that entire Moscow day. Do not exclude unrelated instruments' buys. Treat unknown `OTHER` conservatively except known cash transfers. Require `singleOrNull` positive whole quantity (`stripTrailingZeros().scale() <= 0`). Missing terms never produce a numeric zero. Use `amount * quantity`, never lot size. Pass only fresh non-conflicting terms; for other rows use `Estimate(EstimateBasis.TERMS)`.

- [ ] **4. Red then green for matching:** synthetic `EXECUTED DIVIDEND` for the same account, UID and RUB within the inclusive window. Assert `DividendIncome.reconcile(listOf(row), mapOf(row to estimate), ledger)[row] shouldBe Match.LIKELY`. Add another overlapping event without an estimate: expect `UNRESOLVED`. Build all date candidates **before** testing amount. Keep unknown or uncertain competitors from enabling false matches.

```kotlin
val first = maxOf(recordDay, paymentDay.minusDays(7))
val last = paymentDay.plusDays(30)
val inWindow = credit.ts.moscowDate() in first..last
```

Require a unique one-to-one positive credit, exact currency and amount match and synced snapshot. No durable links; multiple or ambiguous credits, stale ledger or different amount give `UNRESOLVED`. Keep unknown-UID credits in booked cash, never assign them. `DividendIncome.booked(snapshot: PortfolioSnapshot, operations: List<Operation>, asOf: Instant): List<Operation>` filters same account, `EXECUTED`, `DIVIDEND`/`COUPON`, Moscow Jan 1 to `minOf(snapshot.takenAt, asOf)` inclusive. Preserve signed amounts, use `OperationLedger.summarize` per currency. Exclude tax, `DIVIDEND_TRANSFER`, principal and future rows. Do not require calendar coverage for booked totals.

- [ ] **5. Verify** `./gradlew --offline :analytics:test`. Include missing historical coverage, later repurchase, same-day round trip, fractional holding, Sunday record date, mismatched close, wrong class, stale batch, date boundary, no cash on missing payment date, split/missing-UID credits, YTD cutoff and foreign currency. Checkpoint: no changes to portfolio performance or external flows.

### Task 6: Candidate selection and bounded refresh (§2)

**Files:** Create `digest:digest/corporate/CorporateUniverse.kt`, `digest:digest/collect/CorporateEventsSync.kt`, `digest:test:digest/collect/CorporateEventsSyncTest.kt`. Consume Task 1 ports, `PortfolioSync.storedAccounts`, repositories for snapshots, operations and instruments. Produce `CorporateUniverse.load(stored: List<StoredAccount>, asOf: Instant): List<CalendarAccount>` with `CalendarAccount(ref: String, current: AccountSync?, history: List<PortfolioSnapshot>, operations: List<Operation>, known: Map<InstrumentUid, Instrument>)`; `CorporateEventsSync.refresh(): Unit`. Do not query account history for an absent account ID. When a newest snapshot is future-dated, ignore it and resolve the latest eligible stored predecessor as of the cutoff. If none exists show missing coverage, not an empty account.

- [ ] **1. Red:** with a mutable fake clock, fake repository and recording source, feed two eligible accounts sharing UID A, a sold-only UID B and a DFA account C. Record keys and start times. Run `./gradlew --offline :digest:test --tests '*CorporateEventsSyncTest'`.

```kotlin
sync.refresh()
starts.map { it.first }.toSet() shouldBe setOf(CorporateKey(a, CorporateKind.DIVIDEND),
    CorporateKey(a, CorporateKind.REPORT), CorporateKey(b, CorporateKind.DIVIDEND))
starts.zipWithNext().all { (x,y) -> Duration.between(x.second, y.second) >= Duration.ofSeconds(1) } shouldBe true
```

- [ ] **2. Green:** filter active REAL, assign account refs in existing persisted ID order **before** dropping DFA. Keep non-future latest snapshot and history through `asOf` including up to 365 days, or a longer lookback if needed to verify pending last-buy data. For collection use 90 days of holdings and executed trades plus pending keys tied to that account's earlier ownership. Read operations from the earlier of year start and start of the historical search, not just the latest sync overlap. Resolve the union of UIDs including previously held and income-only instruments via `findByUids`. Do not call `syncAll`. Suppress unsupported, unresolved and short shares from RPCs while retaining coverage notes.

```kotlin
val began = clock.instant()
val stopAt = began.plusSeconds(180)
var next = began
for (key in queue.take(60)) {
    val wait = Duration.between(clock.instant(), next)
    if (!wait.isNegative && !wait.isZero) pause(wait)
    val start = clock.instant()
    if (start >= stopAt) break
    next = start.plusSeconds(1)
    val timeout = minOf(Duration.ofSeconds(5), Duration.between(start, stopAt))
    val failure = fetchAndPublish(key, start, timeout)
    if (failure == CorporateFailure.AUTH || failure == CorporateFailure.QUOTA) break
}
```

Inject `pause: (Duration) -> Unit` so tests advance time; production uses `Thread.sleep(duration)`. Recheck deadline after waiting, stop on interruption, do not let an interrupt become invalid data. `fetchAndPublish(key: CorporateKey, start: Instant, timeout: Duration): CorporateFailure?` calls the right method with the selected window and appends success or classified failure with `clock.instant()` after the RPC. Handle storage failures without manufacturing empty batches. Deduplicate, skip covering successes younger than 6 h and failures within 30 min, sort by never checked, oldest attempt, holding dividends then reports then sold-only, UID, kind. No transaction around refresh.

- [ ] **3. Verify** fake clock exact 6 h, 30 min boundaries and rolled bounds, 60 keys max, time exhaustion/short last deadline, per-key failures, quota abort, unknown share, sold and pending selection, no DFA reads. Run `./gradlew --offline :digest:test --tests '*CorporateEventsSyncTest'`. Checkpoint: no new scheduler yet.

### Task 7: Shared read view, timeline and commands (§4)

**Files:** Create `digest:digest/corporate/CorporateCalendar.kt`, `digest:digest/render/CorporateRenderer.kt`, `telegram:telegram/CorporateCommand.kt`, `digest:test:digest/corporate/CorporateCalendarTest.kt`, `digest:test:digest/render/CorporateRendererTest.kt`. Modify `telegram:telegram/CommandRouter.kt:4-29`, `telegram:test:telegram/CommandRouterTest.kt:44-156`, `telegram:test:telegram/TelegramPollerTest.kt:74-97`. Consume Tasks 3–6, `UpcomingEvents.of`, `BondScheduleRepository`. Produce `CorporateCalendar.read(stored: List<StoredAccount>, asOf: Instant): CalendarView`, `CorporateRenderer.render(page: CalendarPage, view: CalendarView): String`, `CorporateCommand(runPage: (CalendarPage) -> String)`.

- [ ] **1. Red:** add a nullable final `corporate: CorporateCommand? = null` constructor parameter. With `router` wired to `CorporateCommand { it.name }` and the same stubs as `CommandRouterTest`:

```kotlin
router.handle("/calendar@investbot") shouldBe "CALENDAR"
router.handle("/income") shouldBe "INCOME"
router.handle("/dividends") shouldBe "DIVIDENDS"
router.handle("/income 2024") shouldBe "Команда /income не принимает аргументы."
router.handle("/help").contains("/calendar") shouldBe true
```

Run `./gradlew --offline :telegram:test --tests '*CommandRouterTest'`. Check disabled exact help and unknown command remain unchanged.

- [ ] **2. Green:** define view types in `digest.corporate` with one row per date role; `subject` uses UID internally, never render it. Keep account and currency on amounts.

```kotlin
enum class CalendarPage { CALENDAR, DIVIDENDS, INCOME }
enum class DateRole { LAST_BUY, RECORD, PAYMENT, REPORT, COUPON, AMORTIZATION, MATURITY, OFFER }
data class TimelineRow(val date: LocalDate, val role: DateRole, val uid: InstrumentUid,
    val label: String, val amount: Money?, val perShare: Money? = null)
data class DividendDetail(val uid: InstrumentUid, val label: String, val row: DividendRow,
    val estimate: Estimate, val match: Match, val history: EventHistory)
data class AccountCalendar(val account: CalendarAccount, val timeline: List<TimelineRow>,
    val dividends: List<DividendDetail>, val booked: List<Operation>, val warnings: List<String>,
    val histories: Map<CorporateKey, EventHistory>)
data class CalendarView(val asOf: Instant, val accounts: List<AccountCalendar>)
```

Filter sold-only events by a positive holding on last buy, earlier holding without intervening movements, or same-UID credit in the date window. Not proof of ownership. For `/calendar` show today separately through D+30; for bonds call `UpcomingEvents.of(positions, schedules, today.minusDays(1), 31)` with non-future fresh schedules, keeping offers and unknown amounts. Sort date, role, UID; deduplicate report display across accounts only. For `/dividends` show D±90 plus pending, revisions in `[D-13,D]`, stale labels, check time, missing data and cancelled rows. Suppress personal projected cash for unknown dates, ambiguous credits or matched payments. Render unknown amounts as unknown. For `/income`, read the ledger even on calendar read failure, group by account and currency, show signed totals and five latest operations per account, include cutoff and partial warning. Distinguish missing snapshot, successful empty check and stale/failed/unchecked coverage.

- [ ] **3. Route** the three tokens and append help lines only when wired. Keep text-only commands behind existing poller whitelist. Reject args before calling the reader. Use bounded, single-line dynamic text with `escapeHtml`, `RuFormat.money`, `RuFormat.date` and existing line-aware splitting. Do not use the digest sender for commands.

```kotlin
fun run(command: String, args: String): String {
    if (args.isNotBlank()) return "Команда $command не принимает аргументы."
    return runPage(CalendarPage.valueOf(command.removePrefix("/").uppercase()))
}
```

- [ ] **4. Verify** `./gradlew --offline :digest:test :telegram:test` including D, D+14, D+30, D+31, escaped and long labels, no stale totals, grouping of reports, sold rows, same ticker different UIDs, failed source, no owner bypass and no external calls. Checkpoint: no configuration beans enabled yet.

### Task 8: Digest-only local evidence and archive (§4)

**Files:** Create `domain:domain/digest/CorporateEvidence.kt`, `digest:digest/facts/CorporateFacts.kt`, `storage:storage/json/CorporateEvidenceJson.kt`. Modify `domain:domain/digest/FactSheet.kt:103-112`, `digest:digest/facts/StoredFactSheet.kt:52-67,216-232`, `digest:digest/render/DailyDigestRenderer.kt:166-196`, `storage:storage/json/DigestArchiveJson.kt:21-45`. Test `digest:test:digest/facts/StoredFactSheetTest.kt`, `digest:test:digest/render/DailyDigestRendererTest.kt`, `llm:test:llm/OmniRouteDecisionAdapterTest.kt`, `app:test:DailyDigestIntegrationTest.kt`. Consume Tasks 5–7. Produce an optional `FactSheet.corporate: List<CorporateEvidence>? = null` outside provider-visible facts. The existing `DigestArchive(input.sheet, ...)` already carries the sheet.

- [ ] **1. Red:** add the optional sheet field and build identical inputs with and without local observations. Check `DailyDigestRenderer` contains a conditional share comparison after the corresponding ranked move. In the existing `llm` serialization test use identical request construction as its byte-budget case. Verify `DecisionJson.encode` output bytes, not only schema validity. `llm` cannot depend on `digest`; assert equality of projected requests in `digest` and compare actual serialized bodies via a fake transport in app integration, not by adding module edges.

```kotlin
val without = input.copy(sheet = input.sheet.copy(corporate = null))
input.modelRequest() shouldBe without.modelRequest()
input.sheet.facts shouldBe without.sheet.facts
input.sheet.instruments shouldBe without.sheet.instruments
```

Run `./gradlew --offline :digest:test --tests '*StoredFactSheetTest' --tests '*DailyDigestRendererTest'`.

- [ ] **2. Green:** capture the existing sorted `storedAccounts` list and `now` in `StoredFactSheet.build`; add an optional `CorporateCalendar? = null` to both constructors. Derive evidence after base facts, without allocating any new F/I IDs. `CorporateFacts.build(view: CalendarView, input: DigestInput): List<CorporateEvidence>` uses `input.analyses[ref]`, `sessionPair(expected)`, the per-account `highlights()` and `DividendMath.adjusted`. Tie close observations through the raw `CLOSE_CHANGE` input IDs. Use a separate local subject for a sold position. Do not read the clock twice. On corporate failure add one warning per affected account and preserve the base input.

```kotlin
data class CorporateEvidence(val accountRef: String, val subject: String?, val label: String,
    val role: String, val date: LocalDate?, val checkId: Long?, val checkedAt: Instant?,
    val values: Map<String, String> = emptyMap(), val formula: String? = null,
    val inputs: List<String> = emptyList())
```

Keep `values` to a defined local dictionary of check status, last-buy, record, payment, report period, per-share amount, currency, Q and snapshot timestamp, basis, P0, P1, adjusted ratio, estimated amount and warning code. Encode decimals with `toPlainString` and include check IDs and dates even on stale warnings. Emit after raw changes only when their IDs are highlighted. Preserve existing bond rows and append only `(D,D+14]` share events, five per account, then remaining count and `/calendar`. Use one combined coverage note per account. Keep corporate failures isolated from base eligibility and from `EventKind.valueOf`. Encode `schemaVersion=2` only when the local section exists; preserve schema 1 otherwise. Do not rebuild persisted HTML on retries.

- [ ] **3. Verify** `./gradlew --offline :digest:test :storage:test :llm:test`. Assert local input chains, zero new provider keys or bytes, raw and adjusted returns separate, TWR unchanged, multi-account scope, dated failure warnings, exact limits, no corporate lines when disabled and recovery with no calendar read. Checkpoint: no production `llm` change.

### Task 9: Opt-in wiring, docs and complete regression (§§4–6)

**Files:** Create `app:config/CorporateEventsConfig.kt`, `app:schedule/CorporateEventsJob.kt`, `app:test:CorporateCalendarIntegrationTest.kt`, `app:test:schedule/CorporateEventsJobTest.kt`. Modify `app:config/TelegramConfig.kt:41-56`, `app:config/DailyDigestConfig.kt:72-95`, `app/src/main/resources/application.yml`, `app/build.gradle.kts:19-23`, `app:test:InvestApplicationTest.kt:54-57`, `app:test:BootJarSmokeTest.kt:42-82`, `app:test:DailyDigestIntegrationTest.kt`, `.env.example`, `README.md`, `.claude/rules/testing.md`. Consume `ManagedChannel`, `Clock`, Task 3 repository, tasks 6–8 and existing `ObjectProvider` wiring. Produce `CorporateEventsJob.ready()`, `scheduled()`, `destroy()` with fakeable worker and no coupling to daily collection.

- [ ] **1. Red:** force `CORPORATE_EVENTS_ENABLED`, `INVEST_CORPORATE_EVENTS_ENABLED` and `INVEST_CORPORATEEVENTS_ENABLED` to `false` in Gradle tests; keep boot-jar subprocess env cleared and explicitly off. Add an enabled Spring test with `invest.corporate-events.enabled=true`, `invest.corporate-events.cron=-`, `invest.schedule.collection-cron=-`, `invest.market.sync-on-startup=false`, `invest.digest.automatic-enabled=false`, fake `@Primary` corporate source, fixed clock, no-call primary broker and market ports, synthetic PostgreSQL writes and fake delivery. Never use a network adapter in these tests. Assert the enabled bean is present and disabled context has none. Run `./gradlew --offline :app:test --tests '*CorporateCalendarIntegrationTest'`.

- [ ] **2. Green:** bind `invest.corporate-events.enabled: ${CORPORATE_EVENTS_ENABLED:false}` under `invest` and document opt-in in `.env.example`. Use `@ConditionalOnProperty(name=["invest.corporate-events.enabled"], havingValue="true")`. Inject nullable corporate reader into `DailyDigestConfig` and optional `CorporateCommand` via `ObjectProvider` in `TelegramConfig`. Reuse `TinvestCorporateEvents(channel)`. Construct the command with `clock.instant()` once and `sync.storedAccounts()` only. Annotate `ready` with `@EventListener(ApplicationReadyEvent::class)` and `scheduled` with `@Scheduled(cron="\${invest.corporate-events.cron:0 9 19 * * *}", zone="Europe/Moscow")`. Dispatch both via one owned single-thread daemon executor with an injectable `ExecutorService` and `AtomicBoolean` gate:

```kotlin
private fun enqueue() {
    if (!busy.compareAndSet(false, true)) return
    try {
        worker.execute {
            try { refresh() }
            catch (e: InterruptedException) { Thread.currentThread().interrupt() }
            catch (e: Exception) { log.warning("Corporate refresh: ${e.javaClass.simpleName}") }
            finally { busy.set(false) }
        }
    } catch (e: RejectedExecutionException) { busy.set(false) }
}
```

Use `DisposableBean.destroy()` with `worker.shutdownNow()`. Unit-test readiness plus scheduled call coalescing by controlling the worker queue; assert gate resets on failure and shutdown. No sleeps. Update testing guidance to keep live RPCs disabled. Document Russian command semantics, conditional estimates, limited coverage, opt-in setting, stored-only reads and unchanged provider scope in `README.md`.

- [ ] **3. Verify integration:** synthetic held and sold shares, bond, cash-only and excluded accounts; run refresh explicitly after synthetic setup, then freeze fake call counts. Invoke commands, render a preview, verify stored schema and HTML, repeat same message ID, compare counts and provider body. Test a failed corporate read preserves base delivery. Run `./gradlew --offline :app:test` then `./gradlew --offline :app:bootJar && RUN_BOOT_JAR_SMOKE=true ./gradlew --offline build test --rerun`. Check result XML, `git diff --check`, `git status --short`, inspect every new file. Report gaps with exact failures. No live smoke, deployment, automatic scheduling activation or git commit without separate owner authorization.

## Coverage check

§1 scope and exclusions: 1, 6, 9. §2 contracts and collection: 1–3, 6, 9. §2 revisions and freshness: 3–4. §3 calculations and ledger: 5. §4 surfaces, evidence and delivery: 7–9. §5 isolation and tests: all tasks. §6 rollout remains a separate approval gate. End state: locally tested, opt-in off, working stack untouched.
