--liquibase formatted sql
--changeset invest:039-digest-observation
create table digest_observation (
    run_id bigint not null references digest_run(id) on delete cascade,
    ordinal integer not null check (ordinal between 1 and 3),
    instrument_uid text not null,
    primary key (run_id, ordinal),
    unique (instrument_uid, run_id)
);

--rollback drop table digest_observation;
