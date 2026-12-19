--liquibase formatted sql
--changeset invest:045-digest-trade-trigger
create table digest_trade_trigger (
    run_id bigint not null references digest_run(id) on delete cascade,
    issued_run_id bigint not null,
    instrument_uid text not null,
    confirmed_at timestamptz not null,
    primary key (issued_run_id, instrument_uid, run_id),
    foreign key (instrument_uid, issued_run_id) references digest_recommendation(instrument_uid, run_id)
);

--rollback drop table digest_trade_trigger;
