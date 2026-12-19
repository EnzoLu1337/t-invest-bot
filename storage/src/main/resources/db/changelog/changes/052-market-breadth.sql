--liquibase formatted sql

--changeset invest:052-market-breadth
create table market_breadth (
    trading_date date primary key,
    advancers integer not null check (advancers >= 0),
    decliners integer not null check (decliners >= 0),
    unchanged integer not null check (unchanged >= 0),
    traded_value numeric
);

alter table market_breadth add constraint market_breadth_nonempty
    check (advancers + decliners + unchanged > 0);

alter table market_breadth add constraint market_breadth_turnover_nonnegative
    check (traded_value is null or traded_value >= 0);

--rollback drop table market_breadth;
