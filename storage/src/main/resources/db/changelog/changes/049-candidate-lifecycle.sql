--liquibase formatted sql

--changeset invest:049-candidate-lifecycle
create table candidate_lifecycle (
    week_start date not null check (extract(isodow from week_start) = 1),
    instrument_uid text not null,
    kind text not null check (kind in ('SHARE', 'BOND', 'FUND')),
    score integer not null check (score >= 0),
    status text not null check (status in ('NEW', 'UNCHANGED', 'CHANGED')),
    reason text not null,
    observed_at timestamptz not null,
    primary key (week_start, instrument_uid, kind)
);

--rollback drop table candidate_lifecycle;
