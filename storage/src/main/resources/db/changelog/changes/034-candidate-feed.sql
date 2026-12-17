--liquibase formatted sql

--changeset invest:034-candidate-feed
create table candidate_feed (
    kind text not null check (kind in ('MOEX_NEWS', 'TINVEST_TTM')),
    period_start date not null,
    checked_at timestamptz not null,
    payload jsonb not null check (jsonb_typeof(payload) = 'array'),
    partial boolean not null,
    primary key (kind, period_start),
    check (period_start = case when kind = 'MOEX_NEWS' then (checked_at at time zone 'Europe/Moscow')::date
        else date_trunc('week', checked_at at time zone 'Europe/Moscow')::date end),
    check (case when kind = 'MOEX_NEWS' then jsonb_array_length(payload) between 1 and 50
        else jsonb_array_length(payload) between 1 and 500 and not partial end)
);

--rollback drop table candidate_feed;
