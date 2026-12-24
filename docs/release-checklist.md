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
  the owner diagnostic path, and retry uses a new AI-ledger attempt over cached input.

- Confirm the intended commit is on `main` and the CI JVM verification and
  container publication jobs are green.
- Run `./gradlew build` with the repository's Colima/Testcontainers settings.
- Run `bash -n scripts/release-smoke.sh scripts/verify-postgres-backup.sh`.
- Render the tracked contract without starting services.

  ```bash
  INVEST_IMAGE=ghcr.io/OWNER/REPOSITORY:COMMIT_SHA \
  DB_USER=invest DB_PASSWORD=placeholder \
  docker compose -f docker-compose.release.yml config --quiet
  ```

- Verify a fresh PostgreSQL custom-format backup with
  `scripts/verify-postgres-backup.sh`. Keep the backup outside the repository.
- Confirm `DIGEST_OMNIROUTE_ENABLED`, `IDEAS_OMNIROUTE_ENABLED` and
  `ASSISTANT_OMNIROUTE_ENABLED` and `ASSISTANT_ROUTER_ENABLED` are intentional. Keep
  `LLM_MAX_CALLS_PER_DAY` at the approved local limit.
- Confirm the production broker remains read-only. No Stage 7 step enables
  production trading.

## Deploy and smoke

- Use `docker-compose.release.yml` with the exact image tag or digest from `.env`.
- Wait for PostgreSQL and application health checks to become healthy.
- Verify the running app's collection schedule independently of automatic delivery.
  For the standard VM setup, `docker compose -f docker-compose.release.yml -f docker-compose.ratings.yml -f docker-compose.deploy.yml exec -T app printenv INVEST_SCHEDULE_COLLECTION_CRON`
  should return `0 5 19 * * MON-FRI`. A dash disables collection even if the 19:15 MSK
  digest still runs. Verify current Moscow-date snapshots after the next collection.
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
