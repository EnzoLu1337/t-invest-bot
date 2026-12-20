--liquibase formatted sql

--changeset invest:055-watchlist-candidate-state
alter table watchlist
    add column origin text not null default 'USER',
    add column bucket text not null default 'manual',
    add column need text not null default 'manual',
    add column score integer not null default 0,
    add column score_breakdown jsonb not null default '{}'::jsonb,
    add column status text not null default 'WATCHED',
    add column reason text,
    add column last_screened_at timestamptz,
    add column last_researched_at timestamptz,
    add column cooldown_until date,
    add constraint watchlist_origin_check check (origin in ('SCREEN', 'USER')),
    add constraint watchlist_status_check check (status in ('CANDIDATE', 'WATCHED', 'REJECTED', 'HELD')),
    add constraint watchlist_score_breakdown_check check (jsonb_typeof(score_breakdown) = 'object'),
    add constraint watchlist_cooldown_check check (cooldown_until is null or status = 'REJECTED');

--rollback alter table watchlist drop constraint watchlist_cooldown_check, drop constraint watchlist_score_breakdown_check, drop constraint watchlist_status_check, drop constraint watchlist_origin_check, drop column cooldown_until, drop column last_researched_at, drop column last_screened_at, drop column reason, drop column status, drop column score_breakdown, drop column score, drop column need, drop column bucket, drop column origin;
