--liquibase formatted sql
--changeset invest:046-digest-trade-review
create table digest_trade_review (
    run_id bigint not null references digest_run(id) on delete cascade,
    issued_run_id bigint not null,
    instrument_uid text not null,
    kind text not null check (kind in ('UNCHANGED', 'MODIFIED', 'CANCELLED')),
    reason text not null check (length(reason) > 0),
    evidence jsonb not null check (jsonb_array_length(evidence) > 0),
    primary key (issued_run_id, instrument_uid, run_id),
    foreign key (instrument_uid, issued_run_id) references digest_recommendation(instrument_uid, run_id)
);

--rollback drop table digest_trade_review;
