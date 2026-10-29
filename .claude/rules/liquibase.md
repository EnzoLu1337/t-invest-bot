---
paths:
  - "storage/src/main/resources/db/**"
---

# Liquibase conventions

- Master changelog: `db/changelog/db.changelog-master.yaml`, only `include` entries, in order.
- Each changeset is a formatted SQL file `db/changelog/changes/NNN-<name>.sql` starting with `--liquibase formatted sql`,
  one table (or one change to a table) per file, `--changeset invest:NNN-<name>`, and a `--rollback`.
- Never edit an applied changeset; add a new one.
- Money columns `numeric(24, 9)` with a separate `<name>_currency text` column; times `timestamptz`; dates `date`.
- Enums are `text` with a `check (... in (...))` constraint that lists every Kotlin enum value.
