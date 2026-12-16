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
  If corporate_batch cannot be dropped, check the actual rollback sequence in the disposable test.
  The corporate_check foreign key requires 024 to roll back before 023. An isolated rerun may pass
  after a full-suite failure. Preserve the dependency check and repeat the full suite.
- Money columns `numeric(24, 9)` with a separate `<name>_currency text` column; times `timestamptz`; dates `date`.
- Enums are `text` with a `check (... in (...))` constraint that lists every Kotlin enum value.
