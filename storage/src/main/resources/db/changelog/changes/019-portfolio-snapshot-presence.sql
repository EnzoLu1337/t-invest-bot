--liquibase formatted sql

--changeset invest:019-portfolio-snapshot-presence
alter table portfolio_snapshot
    add column total_value_observed boolean not null default false,
    add column cash_observed boolean not null default false;
--rollback alter table portfolio_snapshot drop column total_value_observed, drop column cash_observed;
