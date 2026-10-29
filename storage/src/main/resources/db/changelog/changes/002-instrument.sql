--liquibase formatted sql

--changeset invest:002-instrument
create table instrument (
    uid              text primary key,
    figi             text          not null,
    ticker           text          not null,
    class_code       text          not null,
    isin             text,
    type             text          not null check (type in ('SHARE', 'BOND', 'ETF', 'CURRENCY')),
    name             text          not null,
    sector           text,
    lot              integer       not null check (lot > 0),
    currency         text          not null,
    nominal          numeric(24, 9),
    nominal_currency text,
    flags            jsonb         not null default '[]'::jsonb,
    emitter_id       text,
    updated_at       timestamptz   not null,
    check ((nominal is null) = (nominal_currency is null))
);
create index instrument_ticker_idx on instrument (ticker);
--rollback drop table instrument;
