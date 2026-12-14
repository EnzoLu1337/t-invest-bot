--liquibase formatted sql

--changeset invest:025-instrument-share-type
alter table instrument add column share_type text
    check (share_type in ('COMMON', 'PREFERRED', 'ADR', 'GDR', 'MLP', 'NY_REG_SHRS', 'CLOSED_END_FUND', 'REIT'));
--rollback alter table instrument drop column share_type;
