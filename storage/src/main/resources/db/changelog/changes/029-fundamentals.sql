--liquibase formatted sql

--changeset invest:029-fundamentals
create table fundamentals (
    instrument_uid text not null,
    asset_uid text not null check (btrim(asset_uid) <> ''),
    week_start date not null,
    checked_at timestamptz not null,
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    revenue numeric(24, 9),
    profit numeric(24, 9),
    ebitda numeric(24, 9),
    fcf numeric(24, 9),
    pe numeric,
    primary key (instrument_uid, week_start),
    check (week_start = date_trunc('week', checked_at at time zone 'Europe/Moscow')::date),
    check (num_nonnulls(revenue, profit, ebitda, fcf) > 0),
    check (revenue is null or revenue > 0),
    check (profit is distinct from 0 and ebitda is distinct from 0 and fcf is distinct from 0)
);

--rollback drop table fundamentals;
