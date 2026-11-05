--liquibase formatted sql

--changeset invest:009-official-fx-rate
create table official_fx_rate (
    rate_date    date           not null,
    currency     text           not null,
    rub_per_unit numeric(24, 9) not null check (rub_per_unit > 0),
    primary key (rate_date, currency)
);
--rollback drop table official_fx_rate;
