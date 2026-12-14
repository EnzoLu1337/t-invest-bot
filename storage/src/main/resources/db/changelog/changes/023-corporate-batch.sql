--liquibase formatted sql
--changeset invest:023-corporate-batch
create table corporate_batch (
  id bigint generated always as identity primary key,
  rows_json jsonb not null check (jsonb_typeof(rows_json) = 'array')
);
--rollback drop table corporate_batch;
