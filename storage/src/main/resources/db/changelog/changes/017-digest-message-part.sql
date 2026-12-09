--liquibase formatted sql

--changeset invest:017-digest-message-part
create table digest_message_part (
    run_id bigint not null references digest_run(id) on delete cascade,
    ordinal integer not null check (ordinal > 0),
    html text not null check (char_length(html) between 1 and 4096),
    status text not null check (status in ('PENDING','IN_FLIGHT','SENT','UNKNOWN','FAILED')),
    message_id bigint,
    not_before timestamptz,
    primary key (run_id, ordinal),
    check ((status = 'SENT') = (message_id is not null)),
    check (message_id is null or message_id > 0),
    check (not_before is null or status = 'PENDING')
);
create unique index digest_part_single_in_flight_idx
    on digest_message_part(run_id) where status = 'IN_FLIGHT';
--rollback drop table digest_message_part;
