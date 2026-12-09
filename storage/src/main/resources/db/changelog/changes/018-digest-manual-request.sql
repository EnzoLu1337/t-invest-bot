--liquibase formatted sql

--changeset invest:018-digest-manual-request
create table digest_manual_request (
    request_key text primary key check (request_key ~ '^[0-9a-f]{64}$'),
    run_date date not null
);
--rollback drop table digest_manual_request;
