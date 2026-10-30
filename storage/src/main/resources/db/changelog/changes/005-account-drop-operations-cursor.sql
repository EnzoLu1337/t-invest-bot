--liquibase formatted sql

--changeset invest:005-account-drop-operations-cursor
alter table account drop column operations_cursor;
--rollback alter table account add column operations_cursor text;
