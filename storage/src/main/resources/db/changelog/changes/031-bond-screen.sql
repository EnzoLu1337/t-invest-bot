--liquibase formatted sql

--changeset invest:031-bond-screen
create table bond_screen (
    week_start date primary key check (extract(isodow from week_start) = 1),
    as_of date not null,
    need text not null check (need in ('UNDERWEIGHT', 'EXCESS_CASH', 'REPLACEMENT')),
    checked int not null check (checked between 0 and 30),
    rating_checks int not null check (rating_checks between 0 and least(10, checked)),
    candidates jsonb not null check (jsonb_typeof(candidates) = 'array' and jsonb_array_length(candidates) <= checked)
);

--rollback drop table bond_screen;
