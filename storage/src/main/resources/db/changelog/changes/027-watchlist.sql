--liquibase formatted sql

--changeset invest:027-watchlist
create table watchlist (
    uid text primary key,
    ticker text not null,
    board text not null,
    isin text,
    added_at timestamptz not null default now(),
    unique (ticker, board)
);

--rollback drop table watchlist;
