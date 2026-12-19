--liquibase formatted sql
--changeset invest:037-digest-headline-review
create table digest_headline_review (
    run_id bigint not null references digest_run(id) on delete cascade,
    instrument_uid text not null,
    primary key (instrument_uid, run_id)
);

--rollback drop table digest_headline_review;
