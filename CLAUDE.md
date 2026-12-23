# Invest Bot

Personal bot for T-Bank Invest: evening market digest with live portfolio data, Telegram Q&A,
sandbox observation and opt-in automation, with real trading deferred. Stage 1 spec: `docs/superpowers/specs/2026-10-29-invest-bot-digest-design.md`.
Implementation plans: `docs/superpowers/plans/`.

## Language

- AI-facing docs (this file, `.claude/rules/`, specs, plans, code comments, commit messages): English.
- User-facing docs (`README.md`, `docs/policy.md`) and all bot output: Russian.

## Commands

- Build and test everything: `./gradlew build`
- One module: `./gradlew :storage:test`
- The Gradle build cache is on (`gradle.properties`): after `clean`, compile tasks are restored `FROM-CACHE` and
  print no Kotlin warnings. To see compiler warnings: `./gradlew :<module>:clean :<module>:build --no-build-cache`
  (`--no-build-cache` alone leaves an up-to-date tree uncompiled).
- Run locally (needs PostgreSQL on localhost:5432): `./gradlew :app:bootRun`
- Docker stack: `./gradlew :app:bootJar && docker compose up -d --build`
- To update only the running bot, build `:app:bootJar` and `docker compose build app`, then run
  `docker compose up -d --no-deps --no-build --wait app`. For a manual-only digest rollout, pass a Compose
  override setting `DIGEST_AUTOMATIC_ENABLED` and `DIGEST_OMNIROUTE_ENABLED` to `"false"` for `app`; shell
  variables alone do not override `env_file`. Verify `/actuator/health` inside `app`. PostgreSQL stays running,
  but the bot can apply Liquibase migrations on startup. On a ratings-enabled stack include both
  `-f docker-compose.yml -f docker-compose.ratings.yml` before any manual-only override on every Compose
  update. Rebuild and update `ratings-browser` before `app` when the browser API changes.
- The app needs `TINVEST_TOKEN` (read-only), `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` in `.env`;
  `TELEGRAM_ENABLED=false` starts it without the bot. Never create or overwrite `.env`.

Docker runs through Colima. The shared Kotlin/Gradle convention automatically
configures Testcontainers 2.x to use `$HOME/.colima/default/docker.sock` when
that socket exists, so normal `./gradlew test` and `./gradlew build` commands
need no Docker environment prefix. An explicitly supplied `DOCKER_HOST`,
`-Pdocker.host` or `-Ddocker.host` keeps precedence for CI and other Docker installations. Start
Colima once with `colima start` when its socket is not available.

- Commit with explicit paths (`git add <paths>`), not `git add -A`: IntelliJ writes `.idea/*` files that must not be committed.
- Tests use JUnit Jupiter (version from the Boot BOM, 6.x).

## Modules

| Module | Responsibility |
|---|---|
| `domain` | Pure Kotlin value types, model, ports (`BrokerPort`, `MoexPort`, `CbrPort`, repositories). No Spring. |
| `analytics` | Pure deterministic calculations: consistency check, decimal math, XIRR/TWR, bond math, instrument statistics, portfolio metrics. No Spring. |
| `storage` | JPA adapters (portfolio) and `JdbcClient` adapters (market data) for repository ports, Liquibase changelogs, `PostgresTestcontainer` test fixture |
| `broker-tinvest` | Read-only `BrokerPort` over the T-Invest gRPC contract jar and grpc-java. No Spring. |
| `market-data` | Read-only `MoexPort` (MOEX ISS) and `CbrPort` (Bank of Russia) over Spring `RestClient`. No Spring context. |
| `digest` | Collect steps (`PortfolioSync`, `MarketDataSync`), analysis (`PortfolioAnalysis`, `MarketOverview`), policy loading and checks, and Telegram HTML rendering. No Spring. |
| `assistant` | Read-only questions, bounded local queries, normalized dialogue context and optional explanations |
| `telegram` | Bot API client (`RestClient`, long polling), strict one-attempt digest delivery, commands (including `/check` and `/digest`), owner-chat whitelist |
| `llm` | Optional one-attempt OmniRoute structured commentary adapter; no automatic fallback |
| `app` | The only Spring Boot application: wiring, configuration, separate digest scheduler, Docker (read-only `config/` mount) |


Dependency rules: `domain` → nothing; `analytics` → `domain`; adapters → `domain`;
`digest` → `domain`, `analytics`; `llm` → `domain`; `assistant` → `domain`, `analytics`, `digest`;
`telegram` → `domain`, `digest`; only `app` depends on adapters and `llm`.

Digest rollout uses `DIGEST_AUTOMATIC_ENABLED` and `DIGEST_OMNIROUTE_ENABLED`, both false by default.
The digest scheduler owns separate two-thread executor; leave `DailyCollectionJob` and its scheduler configuration unchanged.
Digest delivery is one-attempt and uses persisted message parts; ordinary Telegram command replies retain existing retry behavior.

## Versions

Kotlin version in `gradle/libs.versions.toml` must equal the Kotlin version managed by the
Spring Boot BOM (`spring-boot-dependencies` `kotlin.version`). Spring AI 2.0.x requires Spring Boot 4.x.
Other library versions come from the Boot BOM, applied as a Gradle platform by the `kotlin-jvm` convention.

## Build conventions

Convention plugins in `buildSrc/src/main/kotlin`: `buildsrc.convention.kotlin-jvm` (pure Kotlin + tests),
`buildsrc.convention.spring-library` (Spring modules), `buildsrc.convention.spring-app` (Boot application).
Plugins whose artifacts are on the buildSrc classpath (Kotlin, Spring Boot, allopen, noarg, serialization)
are applied without a version in module build files.
