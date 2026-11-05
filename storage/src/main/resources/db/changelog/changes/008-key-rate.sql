--liquibase formatted sql

--changeset invest:008-key-rate
create table key_rate (
    rate_date date           primary key,
    percent   numeric(24, 9) not null check (percent > 0)
);
--rollback drop table key_rate;
