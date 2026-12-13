--liquibase formatted sql

--changeset invest:022-snapshot-operations-synced
alter table portfolio_snapshot add column operations_synced boolean not null default false;
--rollback alter table portfolio_snapshot drop column operations_synced;
