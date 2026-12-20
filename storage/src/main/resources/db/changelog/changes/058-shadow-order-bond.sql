--liquibase formatted sql

--changeset invest:058-shadow-order-bond
alter table shadow_order add column bond boolean not null default false;
--rollback alter table shadow_order drop column bond;
