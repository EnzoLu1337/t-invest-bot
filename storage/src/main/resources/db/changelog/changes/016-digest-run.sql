--liquibase formatted sql

--changeset invest:016-digest-run
create table digest_run (
    id bigint generated always as identity primary key,
    run_date date not null,
    kind text not null check (kind in ('MANUAL','SCHEDULED','STARTUP')),
    role text not null check (role in ('OFFICIAL','PREVIEW')),
    status text not null check (status in ('RUNNING','RENDERED','SENT','FAILED','DELIVERY_UNKNOWN','DELIVERY_FAILED')),
    started_at timestamptz not null,
    first_attempt_at timestamptz,
    finished_at timestamptz,
    destination text not null check (destination ~ '^[0-9a-f]{64}$'),
    delivery_failure text check (delivery_failure in ('REJECTED','EXPIRED','DESTINATION_CHANGED')),
    archive jsonb,
    check ((status = 'DELIVERY_FAILED') = (delivery_failure is not null)),
    check ((status in ('RUNNING','FAILED')) = (archive is null)),
    check ((status in ('SENT','FAILED','DELIVERY_UNKNOWN','DELIVERY_FAILED')) = (finished_at is not null))
);
create unique index digest_run_official_idx on digest_run(run_date)
    where role = 'OFFICIAL' and status <> 'FAILED';
create index digest_run_recovery_idx on digest_run(run_date) where status in ('RUNNING','RENDERED');
--rollback drop table digest_run;
