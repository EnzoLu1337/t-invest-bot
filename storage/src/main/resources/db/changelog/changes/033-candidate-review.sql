--liquibase formatted sql

--changeset invest:033-candidate-review
create table candidate_review (
    instrument_uid text not null,
    checked_on date not null,
    checked_at timestamptz not null,
    board text not null check (board in ('TQBR', 'TQOB', 'TQCB')),
    ticker text not null,
    isin text not null,
    previous_date date not null check (previous_date < checked_on),
    previous_price numeric not null check (previous_price > 0),
    lot_size integer not null check (lot_size > 0),
    listing_level integer not null check (listing_level between 1 and 3),
    currency text not null,
    maturity date,
    face_unit text,
    reason text check (reason in ('NON_RUB_SETTLEMENT', 'NON_RUB_NOMINAL', 'MATURED')),
    cooldown_until date check (cooldown_until > checked_on),
    primary key (checked_on, instrument_uid),
    check (checked_on = (checked_at at time zone 'Europe/Moscow')::date),
    check ((reason is null) = (cooldown_until is null)),
    check ((board = 'TQBR') = (maturity is null) and (board = 'TQBR') = (face_unit is null))
);

--rollback drop table candidate_review;
