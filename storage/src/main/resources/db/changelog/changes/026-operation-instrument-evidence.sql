--liquibase formatted sql

--changeset invest:026-operation-instrument-evidence
alter table operation
    add column position_uid text,
    add column asset_uid text,
    add column figi text,
    add column instrument_kind text;

--rollback alter table operation drop column instrument_kind, drop column figi, drop column asset_uid, drop column position_uid;
