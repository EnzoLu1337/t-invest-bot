--liquibase formatted sql
--changeset invest:040-digest-recommendation
create table digest_recommendation (
    run_id bigint not null references digest_run(id) on delete cascade,
    instrument_uid text not null,
    code text not null,
    action text not null check (action in ('WATCH','HOLD','AVOID','CANCEL')),
    stance text not null check (stance in ('POSITIVE','NEUTRAL','NEGATIVE')),
    business_view text not null,
    valuation_view text,
    horizon_days integer not null check (horizon_days > 0),
    valid_until date not null,
    evidence jsonb not null check (jsonb_array_length(evidence) > 0),
    reason text not null,
    counter_argument text not null,
    uncertainty text not null,
    blocks jsonb not null check (jsonb_typeof(blocks) = 'array'),
    primary key (instrument_uid, run_id)
);

--rollback drop table digest_recommendation;
