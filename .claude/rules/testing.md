---
paths:
  - "**/src/test/**"
  - "**/src/testFixtures/**"
---

# Testing conventions

- JUnit Jupiter (version from the Boot BOM, 6.x) with Kotest assertions (`shouldBe`, `shouldThrow`); test names in backticks describing behaviour.
- Pure logic (`domain`, `analytics`): plain unit tests, no Spring context.
- Bot text tests compare against `RuFormat`, which groups digits with a no-break space (U+00A0): their `nb()` helper
  maps `_` to a literal U+00A0. Check the byte with `xxd` (`c2a0`): a plain space there (easy to introduce by
  copy-paste or generated edits) fails only on numbers of 1000 and more.
- Persistence: `@SpringBootTest` + `@Import(PostgresTestcontainer::class)` + `@Transactional`, real PostgreSQL 17,
  Liquibase applied, `ddl-auto=validate`. No H2, no mocked repositories.
- Test recommendation history with multiple instruments in one run and matching ordinals in same-day
  OFFICIAL and REVIEW runs. Give each run different fact values so a cross-run lookup fails the test.
  Persist EXPIRED and INVALIDATED closes with both quantity and average price null on migrated PostgreSQL.
  A successful EXECUTED close does not exercise the nullable constraints.
- Other modules reuse the container through `testImplementation(testFixtures(project(":storage")))`.
- HTTP adapters (Telegram, MOEX ISS, CBR): `MockRestServiceServer` bound to the `RestClient.Builder`, with trimmed
  recorded real responses.
- gRPC adapters: in-process server with fake service implementations.
- App-level tests set `invest.tinvest.token=test-token`, `invest.telegram.enabled=false` (unless they test Telegram
  wiring), `invest.market.sync-on-startup=false` and `invest.schedule.collection-cron=-` (disables the daily
  schedule: the only guard against a test context calling live services at 19:05 MSK); tests that run collection
  replace `BrokerPort`, `MoexPort`, `CbrPort` with `@Primary` fakes. Nothing in tests calls T-Invest, Telegram,
  MOEX or CBR.
- Digest app integration tests use PostgreSQL with committed synthetic repository writes and primary test doubles for
  delivery, Telegram, trading calendar, clock and source ports. Point overridden adapters at loopback as a backstop.
  Keep the provider disabled or feed its real encoder into a loopback-only fake transport. Disable startup sync,
  collection cron and digest auto-run explicitly.
- Gradle app tests remove inherited `SPRING_APPLICATION_JSON` (it outranks environment flag overrides) and force
  `CORPORATE_EVENTS_ENABLED`, `INVEST_CORPORATE_EVENTS_ENABLED` and `INVEST_CORPORATEEVENTS_ENABLED` off. Tests that
  opt in must set `invest.corporate-events.cron=-`, use a primary fake `CorporateEventsSource` and control the
  `corporateEventsWorker` queue: finish readiness before committing fixtures, then trigger and drain refresh explicitly.
  A disabled cron does not disable readiness. For a seeded `RENDERED` digest, suppress background digest recovery
  and call the wired runner explicitly; disabled digest automation alone still permits recovery. Assert that stored
  reads, duplicate requests and recovery do not trigger corporate refresh.
- Gradle app tests set INVEST_FINANCIALS_CRON=-. When enabling the Telegram configuration in a
  context outside Gradle, disable invest.financials.cron and use a primary fake ResearchPages for
  /news changes. The worker does not fetch at startup.
- App tests force the ratings browser off in the Gradle test environment. An enabled Spring integration test must
  use a primary fake `IssueRatingSource` and `invest.ratings.cron=-`; the readiness event still runs. Test the
  separate browser adapter with `npm --prefix ratings-browser test` after `npm --prefix ratings-browser ci --ignore-scripts`.
- Digest scheduler tests inject a fake scheduler and call readiness/scheduled actions directly; do not wait on real time. The digest scheduler must not share Boot's collection scheduler.
- Do not run overlapping Gradle invocations that rebuild module jars in the same checkout during `:app:test`.
  Spring scans dependency jars while creating each JPA context. A concurrent replacement of `telegram.jar` during
  that scan produced `ZipFile invalid LOC header (bad signature)` even though the finished jar passed CRC checks.
  Rebuilding digest.jar during a command test also caused NoClassDefFoundError for RunReply$ManualCap.
  Separate checkouts may share a Kotlin compiler daemon. Concurrent cold compiles of the digest
  and app test sources exhausted the default heap. Serialize these builds on the same host.
  For a cold verification after compiler heap exhaustion, the local recovery was one Gradle
  invocation with `--no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3072m` and
  `-Pkotlin.compiler.execution.strategy=in-process`. Keep the override local to that invocation.
- The opt-in boot jar smoke (`RUN_BOOT_JAR_SMOKE=true` after `:app:bootJar`) uses a disposable PostgreSQL container,
  an empty working directory, an explicit environment allowlist and an HTTP connector bound to `127.0.0.1`.
  With Testcontainers configured and the boot jar built, `RUN_BOOT_JAR_SMOKE=true ./gradlew build test --rerun`
  re-executes all modules' tests including the opt-in smoke, keeping the full reports instead of just the filtered test.
- Write the failing test first, run it, then implement.
- Tests that guard termination of iterative numeric code use
  `@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)`: the default same-thread mode only
  interrupts the test thread, which a CPU-bound loop ignores, so the build hangs instead of failing. The abandoned
  timeout thread does not keep the Gradle test JVM alive.
- Persistence tests that read back what they wrote through JPA call `EntityManager.flush()` and `clear()` first; otherwise the read is served from the Hibernate first-level cache and never hits PostgreSQL. `JdbcClient` adapters need neither: their reads always hit PostgreSQL, and their writes join the test transaction and roll back with it. Rows written through JPA and read through `JdbcClient` still need `flush()`: `JdbcClient` reads do not trigger Hibernate auto-flush.
  In app fixtures that write a portfolio snapshot last, `PortfolioSnapshotJpaRepository.upsert`
  already flushes and clears the persistence context. Keep that ordering when depending on it.
