--liquibase formatted sql

--changeset invest:021-profile-research-budget
create table profile_research_budget (
    week_start date primary key check (extract(isodow from week_start) = 1),
    queries integer not null check (queries between 1 and 10)
);
--rollback drop table profile_research_budget;
