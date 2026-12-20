--liquibase formatted sql

--changeset invest:056-thesis
create table thesis (
    id bigserial primary key,
    instrument_uid text not null,
    version integer not null check (version > 0),
    status text not null check (status in ('ACTIVE', 'RETIRED')),
    stance text not null check (stance in ('POSITIVE', 'NEUTRAL', 'NEGATIVE')),
    business_view text not null,
    valuation_view text,
    arguments_for jsonb not null default '[]'::jsonb,
    arguments_against jsonb not null default '[]'::jsonb,
    risks jsonb not null default '[]'::jsonb,
    horizon_days integer not null check (horizon_days > 0),
    review_by date not null,
    evidence jsonb not null default '[]'::jsonb,
    change_reason text,
    created_run_id bigint references digest_run(id),
    last_confirmed_run_id bigint references digest_run(id),
    created_at timestamptz not null default now(),
    check (jsonb_typeof(arguments_for) = 'array'),
    check (jsonb_typeof(arguments_against) = 'array'),
    check (jsonb_typeof(risks) = 'array'),
    check (jsonb_typeof(evidence) = 'array')
);

create unique index thesis_active_instrument on thesis (instrument_uid) where status = 'ACTIVE';

--rollback drop index thesis_active_instrument;
--rollback drop table thesis;
