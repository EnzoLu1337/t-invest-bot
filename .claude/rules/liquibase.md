---
paths:
  - "storage/src/main/resources/db/**"
---

# Liquibase conventions

- Master changelog: `db/changelog/db.changelog-master.yaml`, only `include` entries, in order.
- Each changeset is a formatted SQL file `db/changelog/changes/NNN-<name>.sql` starting with `--liquibase formatted sql`,
  one table (or one change to a table) per file, `--changeset invest:NNN-<name>`, and a `--rollback`.
- Never edit an applied changeset; add a new one.
- `CorporateEventsRepositoryTest` rolls back from the tip of the master changelog in a disposable schema.
  When appending a changeset, cover its rollback before rolling back older groups. Insert legacy fixtures
  after the last rollback, before reapplying migrations on the shared connection.
  Liquibase 5.0.4 orders rollback history by DATEEXECUTED then ORDEREXECUTED. A full Colima
  run rolled back 029 before 033. Use a single synthetic timestamp only in the disposable
  migration test schema to exercise actual execution order. Never edit deployed history.
  Preserve the 024 corporate_check foreign key dependency on 023 corporate_batch.
- Money columns `numeric(24, 9)` with a separate `<name>_currency text` column; times `timestamptz`; dates `date`.
- Enums are `text` with a `check (... in (...))` constraint that lists every Kotlin enum value.
- Rollback of 061 is compatible only with executed closes. The old 042 average check rejects
  every non-fill. If EXPIRED or INVALIDATED has been recorded, keep the newer schema
  and use a compatible application. Never remove valid closures to force a downgrade.
