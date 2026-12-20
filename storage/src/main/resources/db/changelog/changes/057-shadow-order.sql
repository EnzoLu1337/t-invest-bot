--liquibase formatted sql

--changeset invest:057-shadow-order
create table shadow_order (
    id                  bigserial primary key,
    idempotency_key     text not null unique,
    recommendation_run_id bigint not null references digest_run(id),
    issued_date         date not null,
    account_id          bigint not null references account(id),
    instrument_uid      text not null,
    side                text not null check (side in ('BUY', 'SELL')),
    requested_lots      bigint not null check (requested_lots > 0),
    quantity_units      numeric not null check (quantity_units > 0),
    limit_price         numeric not null check (limit_price > 0),
    reference_price     numeric not null check (reference_price > 0),
    created_at          timestamptz not null,
    status              text not null check (status in ('PLANNED', 'FILLED', 'PARTIAL', 'REJECTED', 'UNKNOWN')),
    broker_order_id     text,
    executed_lots       bigint not null default 0 check (executed_lots >= 0 and executed_lots <= requested_lots),
    executed_price      numeric,
    received_at         timestamptz,
    check ((status = 'PLANNED') = (broker_order_id is null and received_at is null)),
    check (executed_price is null or executed_price > 0)
);

create index shadow_order_issued_date_idx on shadow_order (issued_date, instrument_uid);
--rollback drop table shadow_order;
