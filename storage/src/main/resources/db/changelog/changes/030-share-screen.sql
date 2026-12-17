--liquibase formatted sql

--changeset invest:030-share-screen
create table share_screen (
    week_start date primary key check (extract(isodow from week_start) = 1),
    as_of date not null,
    need text not null check (need in ('UNDERWEIGHT', 'EXCESS_CASH')),
    members int not null check (members between 1 and 200),
    priced int not null check (priced between 1 and members),
    checked int not null check (checked between 0 and priced),
    candidates jsonb not null check (jsonb_typeof(candidates) = 'array' and jsonb_array_length(candidates) <= checked)
);

--rollback drop table share_screen;
