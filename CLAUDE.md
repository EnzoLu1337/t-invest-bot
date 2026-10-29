# Invest Bot

Personal bot for T-Bank Invest: evening market digest with live portfolio data, Telegram Q&A,
later sandbox and real trading. Stage 1 spec: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.
Implementation plans: `docs/superpowers/plans/`.

## Language

- AI-facing docs (this file, `.claude/rules/`, specs, plans, code comments, commit messages): English.
- User-facing docs (`README.md`, `docs/policy.md`) and all bot output: Russian.

## Commands

- Build and test everything: `./gradlew build`
- One module: `./gradlew :storage:test`
- Run locally (needs PostgreSQL on localhost:5432): `./gradlew :app:bootRun`
- Docker stack: `./gradlew :app:bootJar && docker compose up -d --build`

Docker runs through Colima. Integration tests (Testcontainers) need:
`colima start`, `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock`,
`TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.

- Commit with explicit paths (`git add <paths>`), not `git add -A`: IntelliJ writes `.idea/*` files that must not be committed.
- Tests use JUnit Jupiter (version from the Boot BOM, 6.x).

## Modules

| Module | Responsibility |
|---|---|
| `domain` | Pure Kotlin value types, model, ports. No Spring. |
| `storage` | JPA adapters for repository ports, Liquibase changelogs, `PostgresTestcontainer` test fixture |
| `app` | The only Spring Boot application: wiring, configuration, Docker |

Planned modules (spec §5): `analytics`, `broker-tinvest`, `market-data`, `llm`, `digest`, `assistant`, `telegram`.

Dependency rules: `domain` → nothing; `analytics` → `domain`; adapters → `domain`;
`digest` → `domain`, `analytics`; `assistant` → `domain`, `analytics`, `digest`;
`telegram` → `domain`, `digest`, `assistant`; only `app` depends on adapters.

## Versions

Kotlin version in `gradle/libs.versions.toml` must equal the Kotlin version managed by the
Spring Boot BOM (`spring-boot-dependencies` `kotlin.version`). Spring AI 2.0.x requires Spring Boot 4.x.
Other library versions come from the Boot BOM, applied as a Gradle platform by the `kotlin-jvm` convention.

## Build conventions

Convention plugins in `buildSrc/src/main/kotlin`: `buildsrc.convention.kotlin-jvm` (pure Kotlin + tests),
`buildsrc.convention.spring-library` (Spring modules), `buildsrc.convention.spring-app` (Boot application).
Plugins whose artifacts are on the buildSrc classpath (Kotlin, Spring Boot, allopen, noarg, serialization)
are applied without a version in module build files.
