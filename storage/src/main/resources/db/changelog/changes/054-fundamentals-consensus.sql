--liquibase formatted sql

--changeset invest:054-fundamentals-consensus
alter table fundamentals add column consensus jsonb;

--rollback alter table fundamentals drop column consensus;
