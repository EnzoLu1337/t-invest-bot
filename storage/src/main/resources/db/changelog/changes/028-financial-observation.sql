--liquibase formatted sql

--changeset invest:028-financial-observation
create table financial_observation (
    issuer text not null check (issuer in ('MGNT', 'PHOR', 'YDEX', 'PLZL', 'GMKN', 'HYDR')),
    week_start date not null,
    checked_at timestamptz not null,
    period_end date not null,
    figures jsonb not null check (jsonb_typeof(figures) = 'object' and figures <> '{}'::jsonb),
    primary key (issuer, week_start),
    check (week_start = date_trunc('week', checked_at at time zone 'Europe/Moscow')::date),
    check (period_end < (checked_at at time zone 'Europe/Moscow')::date)
);

--rollback drop table financial_observation;
