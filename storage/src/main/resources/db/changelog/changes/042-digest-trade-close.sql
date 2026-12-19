--liquibase formatted sql
--changeset invest:042-digest-trade-close
create table digest_trade_close (
    run_id bigint not null references digest_run(id) on delete cascade,
    issued_run_id bigint not null,
    instrument_uid text not null,
    closed_at timestamptz not null,
    quantity numeric(24,9) check (quantity > 0),
    average_rub numeric(24,9) check (average_rub > 0 and quantity is not null),
    primary key (issued_run_id, instrument_uid, run_id),
    foreign key (instrument_uid, issued_run_id) references digest_recommendation(instrument_uid, run_id)
);

--rollback drop table digest_trade_close;
