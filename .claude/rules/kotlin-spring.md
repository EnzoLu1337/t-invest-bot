---
paths:
  - "**/*.kt"
  - "**/*.gradle.kts"
---

# Kotlin and Spring conventions

- For a local release Compose check, supply placeholder values for all required
  variables, including `POSTGRES_DB`. Use both `--env-file /dev/null` for interpolation
  and `INVEST_ENV_FILE=/dev/null` for the app's service file. See the release checklist.

- On the release VM, render the release, ratings and deploy Compose files in that order.
  Check the VM deploy overlay for an explicit app image pin. It takes precedence over
  `INVEST_IMAGE` interpolation in the base file. Keep the image and its container
  setting on the same immutable digest. Compare the effective image, running container
  and OCI revision without printing resolved configuration. The ratings browser uses
  a separate build. Confirm its sandbox and TLS checks before recreating the app.

- On the release VM, check the effective `INVEST_SCHEDULE_COLLECTION_CRON` independently
  of `DIGEST_AUTOMATIC_ENABLED`. A dash disables both weekday portfolio and market collection.
  Startup sync only refreshes market data. Digest admission reads stored snapshots for the
  current Moscow date. Container health alone does not verify scheduled collection.
  The review component of `/status` reports the latest archived review. Check its
  age and blocked reason separately from the current portfolio and market states.
  The Mini App refreshes status after review and retry. Preserve the review run ID in
  the web DTO because retries share a snapshot timestamp. Admission requires the latest
  cached validation failure on the same Moscow date under the date lock. For a REVIEW run, `digest_run.status=SENT`
  means the archive was published. Pass the application clock's completion instant to
  `publishReview` and use the exclusive next Moscow midnight for as-of history. The
  captured time can predate publication, particularly on a manual retry.
  For a published review, read `reviewReport.status`, `coverage` and
  `blockedReason` for the outcome. A successful `llm_call` only confirms transport.
  A valid review may have no decisions. Compare `commentary.decision` headlines,
  changes and watch entries separately from `reviewReport.decisions`. VERIFIED
  describes the projected market evidence, not the completeness of news or screening.
  After Moscow midnight, a current close does not satisfy the same-day portfolio
  snapshot check. Use the owner refresh path before an authorized live review.

- Package `ru.enzolu.invest.<module>.<area>`; one responsibility per file, small related types may share a file.
- `domain` and (later) `analytics` must not import Spring, Jakarta Persistence or kotlinx.serialization.
- Spring beans use constructor injection; no field injection, no `lateinit` for dependencies.
- Repository adapters are named `Jpa<Port>` (JPA entities) or `Jdbc<Port>` (Spring `JdbcClient`, for plain value
  tables such as market data) and implement the port from `ru.enzolu.invest.domain.port`;
  Spring Data interfaces are named `<Entity>JpaRepository` and stay inside `storage`.
- `JdbcClient` adapters pass nullable values with an explicit SQL type (`param(name, value, Types.NUMERIC)`), pass
  `Instant` as `OffsetDateTime` in UTC, read decimals with `canonical()`, and wrap multi-row writes in `@Transactional`.
  When comparing JSON timestamps against PostgreSQL `timestamptz`, truncate both to microseconds before writing.
  Otherwise rounding the database timestamp can make a preceding JSON event appear to be in the future.
- JPA entities are mapping classes only; convert with `toDomain()` / `from(domain)`, never expose entities outside `storage`.
- jsonb columns: `String` property with `@JdbcTypeCode(SqlTypes.JSON)`; (de)serialize with kotlinx DTOs in `storage/json`.
- Snapshot and operation upserts use native `insert ... on conflict ... do update` queries with `@Modifying(clearAutomatically = true, flushAutomatically = true)`; account and instrument use JPA read-then-`save` and assume a single writer — convert them to native upserts before adding a concurrent writer.
- `spring.jpa.hibernate.ddl-auto=validate`; Hibernate never creates or alters tables.
- PostgreSQL Liquibase `databasechangelog.dateexecuted` has no zone. Liquibase 5.0.4 `Scope.generateDeploymentId()`
  uses the last 10 digits of epoch milliseconds at scope creation, not migration completion. Use only a unique
  match near the execution timestamp as a conservative lower bound for legacy snapshot flags, never the ID alone.
- Hibernate needs a JSON FormatMapper for `SqlTypes.JSON` even for `String` attributes: `storage` has `runtimeOnly("tools.jackson.core:jackson-databind")` (Jackson 3, Boot 4 default). Do not add Jackson 2 (`com.fasterxml`).
- Spring AI 2.0.3 `spring-ai-model` uses Jackson 3. The separate `spring-ai-openai` artifact pulls OpenAI Java
  SDK 4.101.0, which requires Jackson 2 core and databind. Use Spring AI core with a separate OpenAI-compatible
  transport if that boundary needs to keep Jackson 2 core/databind out. Verified against the published Maven POMs.
- Spring Data needs `kotlin-reflect` at runtime; the `kotlin-jvm` convention adds it. Tests pass without it (test deps pull it transitively), so only the boot jar fails — verify Docker startup after dependency changes.
