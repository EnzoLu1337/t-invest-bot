---
paths:
  - "**/src/test/**"
  - "**/src/testFixtures/**"
---

# Testing conventions

- JUnit Jupiter (version from the Boot BOM, 6.x) with Kotest assertions (`shouldBe`, `shouldThrow`); test names in backticks describing behaviour.
- Pure logic (`domain`, `analytics`): plain unit tests, no Spring context.
- Bot text tests compare against `RuFormat`, which groups digits with a no-break space (U+00A0): their `nb()` helper
  maps `_` to a literal U+00A0. Check the byte with `xxd` (`c2a0`): a plain space there, as written by the plan 3
  brief and by generated edits, fails only on numbers of 1000 and more.
- Persistence: `@SpringBootTest` + `@Import(PostgresTestcontainer::class)` + `@Transactional`, real PostgreSQL 17,
  Liquibase applied, `ddl-auto=validate`. No H2, no mocked repositories.
- Other modules reuse the container through `testImplementation(testFixtures(project(":storage")))`.
- HTTP adapters: `MockRestServiceServer` bound to the `RestClient.Builder` (Telegram); later HTTP sources
  (MOEX ISS, CBR) use WireMock with recorded real responses.
- gRPC adapters: in-process server with fake service implementations.
- App-level tests set `invest.tinvest.token=test-token` and `invest.telegram.enabled=false` unless they test
  Telegram wiring; nothing in tests calls T-Invest or Telegram.
- Write the failing test first, run it, then implement.
- Tests that guard termination of iterative numeric code use
  `@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)`: the default same-thread mode only
  interrupts the test thread, which a CPU-bound loop ignores, so the build hangs instead of failing. The abandoned
  timeout thread does not keep the Gradle test JVM alive.
- Persistence tests that read back what they wrote through JPA call `EntityManager.flush()` and `clear()` first; otherwise the read is served from the Hibernate first-level cache and never hits PostgreSQL. `JdbcClient` adapters need neither: their reads always hit PostgreSQL, and their writes join the test transaction and roll back with it. Rows written through JPA and read through `JdbcClient` still need `flush()`: `JdbcClient` reads do not trigger Hibernate auto-flush.
