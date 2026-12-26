# Release checklist

This checklist is the operator boundary for a read-only production release.
The tracked release Compose file consumes an immutable `INVEST_IMAGE` tag or
digest from the operator-managed `.env` file. It never builds an image on the
target host.

## Before release

- For the target review flow, run the focused digest, LLM, Telegram and storage tests.
  Verify `REVIEW` runs coexist with the official run, do not create official
  observations, and are included in recommendation history only after publication.
- Keep `/review` and the Mini App Review tab owner-authenticated. Confirm `PARTIAL` and
  `UNAVAILABLE` coverage remain visible, invalid model output is inspectable through
  the owner diagnostic path, and retry uses a new AI-ledger attempt over the same cached
  input on the same Moscow date. Confirm the latest review run ID, attempt and status agree
  across Telegram and the web API. Never trigger a paid retry for release diagnostics.
- Verify that issued explanation numbers match the selected sent OFFICIAL day and sparse
  slots remain absent. Check income intervals, currency, excluded operations and the separate
  account result on synthetic fixtures before rollout. Keep unknown totals absent.

- Before applying 061–064, include 062b in the migration rehearsal and test the backup
  restore separately. After 061 records EXPIRED or INVALIDATED, 042 cannot accept the
  data. Rolling back 062, 062b or 063 drops stored evidence. The 064 rollback keeps old
  REVIEW calls under a NOT VALID check, but an older reader may still reject their task.
  Prefer a compatible fallback on the upgraded schema. Do not remove or reclassify rows.
  Keep new sandbox submissions stopped on any fallback lacking the OFFICIAL and bond
  guards. Check existing orders separately, since stopping the automatic worker also
  stops its reconciliation schedule.
- Confirm the intended commit is on `main` and CI passed the JVM, JavaScript,
  release contract and container publication jobs.
- Run `node --test app/src/test/js/*.test.cjs`, `npm --prefix ratings-browser ci --ignore-scripts`
  and `npm --prefix ratings-browser test` with the Node version from CI.
- Run `./gradlew build` with the repository's Colima/Testcontainers settings.
- Run `bash -n scripts/release-smoke.sh scripts/verify-postgres-backup.sh`.
- Render the tracked contract without starting services.

  ```bash
  INVEST_IMAGE=ghcr.io/owner/repository:sha-1234567 INVEST_ENV_FILE=/dev/null \
  POSTGRES_DB=invest DB_USER=invest DB_PASSWORD=placeholder \
  docker compose --env-file /dev/null -f docker-compose.release.yml config --quiet
  ```

- Verify a fresh PostgreSQL custom-format backup with
  `scripts/verify-postgres-backup.sh`. Keep the backup outside the repository.
- Confirm `DIGEST_OMNIROUTE_ENABLED`, `IDEAS_OMNIROUTE_ENABLED` and
  `ASSISTANT_OMNIROUTE_ENABLED` and `ASSISTANT_ROUTER_ENABLED` are intentional. Keep
  `LLM_MAX_CALLS_PER_DAY` at the approved local limit.
- Confirm the production broker remains read-only. No Stage 7 step enables
  production trading.

## Deploy and smoke

- When the optional ratings protocol changes, deploy and verify the isolated `ratings-browser`
  before updating the app. Check the sandbox, TLS, a synthetic empty search and a bounded 503
  failure. After the next scheduled check verify the stage counts and check time in owner status.
  Never bypass access restrictions or interpret unavailable registry data as agency confirmation.

- Use `docker-compose.release.yml` with the target immutable image. On the ratings VM,
  include the ratings and deploy overlays in that order. Verify the final image pin,
  the container's `INVEST_IMAGE` and the running OCI revision before accepting the release.
- Wait for PostgreSQL and application health checks to become healthy.
- Verify the running app's collection schedule independently of automatic delivery.
  For the standard VM setup, `docker compose -f docker-compose.release.yml -f docker-compose.ratings.yml -f docker-compose.deploy.yml exec -T app printenv INVEST_SCHEDULE_COLLECTION_CRON`
  should return `0 5 19 * * MON-FRI`. A dash disables collection even if the 19:15 MSK
  digest still runs. Verify current Moscow-date snapshots after the next collection.
- Observe one normal weekly selection and the next scheduled collection and delivery.
  Compare expected and stored closes for all indices, inspect FX and rating categories,
  then verify model admission, local validation and archive publication separately.
  Confirm observation-only mode. Stop rollout for identity, accounting or duplicate-delivery
  regressions. Keep the prior immutable release available and never rewrite owner history.
- Run `scripts/release-smoke.sh` with `RELEASE_BASE_URL` pointing at the
  application. Set `RELEASE_WEB_API_EXPECTED=true` only when the web API is
  enabled for that release.
- Verify `/actuator/health/readiness` is `UP`, `/web/index.html` is HTTP 200,
  and the unauthenticated web API is HTTP 401 when enabled.
- Check the Mini App browser smoke and the private Telegram `/status` command.
- Verify the authenticated Mini App parity routes separately. Check `/market`,
  `/calendar`, `/dividends`, `/ideas`, `/watch`, `/position`, `/cost` and
  `/digest/latest`. Record `UNAVAILABLE` or `DISABLED` states as explicit
  results when stored data or policy does not permit the view.
- If review is enabled for an owner check, run `/review` once with news and candidates,
  inspect each evidence bundle, and follow only the read-only `/check` handoff. Do not
  treat a `BUY`, `SELL` or `REPLACE` decision as an order submission.
- Do not call `/api/web/portfolio/refresh`, `/api/web/watch` mutations,
  `/api/web/assistant` or any sandbox submission during a read-only smoke.

## After release

- Record the image tag or digest, migration result, health result and smoke
  result in the deployment log.
- Check `/cost` and the Mini App Status panel for the AI daily limit and source
  freshness.
- Keep the previous immutable image available for rollback.
- If readiness or smoke fails, stop the rollout, restore the previous image and
  reconcile the database state before retrying.

Production trading remains read-only until Stage 8 and separate owner approval.
