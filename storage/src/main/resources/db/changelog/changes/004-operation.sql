--liquibase formatted sql

--changeset invest:004-operation
create table operation (
    id                  bigserial primary key,
    broker_op_id        text           not null unique,
    account_id          bigint         not null references account (id),
    parent_broker_op_id text,
    ts                  timestamptz    not null,
    type                text           not null check (type in ('BUY', 'SELL', 'COUPON', 'DIVIDEND', 'AMORTIZATION',
                                                                'REPAYMENT', 'BROKER_FEE', 'TAX', 'INPUT', 'OUTPUT', 'OTHER')),
    raw_type            text           not null,
    state               text           not null check (state in ('EXECUTED', 'CANCELED', 'PROGRESS')),
    instrument_uid      text,
    quantity            numeric(24, 9),
    price               numeric(24, 9),
    price_currency      text,
    amount              numeric(24, 9) not null,
    amount_currency     text           not null,
    check ((price is null) = (price_currency is null))
);
create index operation_account_ts_idx on operation (account_id, ts);
create index operation_parent_idx on operation (parent_broker_op_id);
--rollback drop table operation;
