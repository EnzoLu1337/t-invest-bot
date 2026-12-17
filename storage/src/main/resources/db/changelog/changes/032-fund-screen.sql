--liquibase formatted sql

--changeset invest:032-fund-screen
create table fund_screen (
    week_start date primary key check (extract(isodow from week_start) = 1),
    as_of date not null,
    need text not null check (need in ('UNDERWEIGHT', 'EXCESS_CASH')),
    members int not null check (members between 1 and 100),
    checked int not null check (checked between 0 and least(15, members)),
    median_fee numeric check (median_fee > 0),
    candidates jsonb not null check (jsonb_typeof(candidates) = 'array' and jsonb_array_length(candidates) <= checked)
);

--rollback drop table fund_screen;
