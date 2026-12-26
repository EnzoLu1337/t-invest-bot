--liquibase formatted sql
--changeset invest:062-shadow-order-price-basis
alter table shadow_order
    add column submitted_limit numeric check (submitted_limit > 0),
    add column submitted_price_type text check (submitted_price_type in ('CURRENCY', 'POINT')),
    add column executed_currency text,
    add constraint shadow_order_typed_limit check ((submitted_limit is null) = (submitted_price_type is null));
--rollback alter table shadow_order drop constraint shadow_order_typed_limit, drop column executed_currency, drop column submitted_price_type, drop column submitted_limit;
