--liquibase formatted sql

--changeset invest:003-portfolio-snapshot
create table portfolio_snapshot (
    id                   bigserial primary key,
    account_id           bigint         not null references account (id),
    trading_date         date           not null,
    taken_at             timestamptz    not null,
    total_value          numeric(24, 9) not null,
    total_value_currency text           not null,
    cash                 numeric(24, 9) not null,
    cash_currency        text           not null,
    positions            jsonb          not null,
    unique (account_id, trading_date)
);
--rollback drop table portfolio_snapshot;
