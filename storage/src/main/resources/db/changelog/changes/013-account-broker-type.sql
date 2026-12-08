--liquibase formatted sql

--changeset invest:013-account-broker-type
alter table account add column broker_type text not null default 'OTHER'
    check (broker_type in ('BROKERAGE', 'IIS', 'INVEST_BOX', 'DFA', 'OTHER'));
--rollback alter table account drop column broker_type;
