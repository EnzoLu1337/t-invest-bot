--liquibase formatted sql

--changeset invest:007-market-bar
create table market_bar (
    secid            text           not null,
    board            text           not null,
    trading_date     date           not null,
    close            numeric(24, 9) not null check (close > 0),
    unit             text           not null check (unit in ('CURRENCY', 'PERCENT_OF_NOMINAL', 'POINTS')),
    traded_value     numeric(24, 9),
    accrued_interest numeric(24, 9),
    yield_percent    numeric(24, 9),
    duration_days    integer,
    primary key (secid, board, trading_date)
);
--rollback drop table market_bar;
