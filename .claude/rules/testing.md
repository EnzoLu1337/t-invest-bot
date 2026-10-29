---
paths:
  - "**/src/test/**"
  - "**/src/testFixtures/**"
---

# Testing conventions

- JUnit Jupiter (version from the Boot BOM, 6.x) with Kotest assertions (`shouldBe`, `shouldThrow`); test names in backticks describing behaviour.
- Pure logic (`domain`, `analytics`): plain unit tests, no Spring context.
- Persistence: `@SpringBootTest` + `@Import(PostgresTestcontainer::class)` + `@Transactional`, real PostgreSQL 17,
  Liquibase applied, `ddl-auto=validate`. No H2, no mocked repositories.
- Other modules reuse the container through `testImplementation(testFixtures(project(":storage")))`.
- HTTP adapters (later plans): WireMock with recorded real responses.
- Write the failing test first, run it, then implement.
- Persistence tests that read back what they wrote call `EntityManager.flush()` and `clear()` first; otherwise the read is served from the Hibernate first-level cache and never hits PostgreSQL.
