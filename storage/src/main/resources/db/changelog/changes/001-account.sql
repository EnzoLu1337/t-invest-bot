--liquibase formatted sql

--changeset invest:001-account
create table account (
    id                bigserial primary key,
    broker_account_id text        not null unique,
    kind              text        not null check (kind in ('REAL', 'SANDBOX_SHADOW', 'SANDBOX_AUTO')),
    name              text        not null,
    active            boolean     not null default true,
    operations_cursor text,
    created_at        timestamptz not null default now()
);
--rollback drop table account;
