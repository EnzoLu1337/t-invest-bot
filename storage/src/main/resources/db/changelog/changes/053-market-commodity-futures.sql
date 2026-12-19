--liquibase formatted sql

--changeset invest:053-market-commodity-futures
create table market_commodity_future (
    commodity varchar(32) not null,
    secid varchar(32) not null,
    contract_date date not null,
    trading_date date not null,
    close numeric not null,
    previous_close numeric,
    primary key (commodity, trading_date),
    check (close > 0),
    check (previous_close is null or previous_close > 0),
    check (contract_date >= trading_date)
);

--rollback drop table market_commodity_future;
